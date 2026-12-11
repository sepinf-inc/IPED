package iped.engine.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ParserDecorator;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import iped.content.TikaManager;
import iped.parsers.evtx.EvtxParser;
import iped.parsers.misc.MultipleParser;

public class ParsersConfigTest {

    private static final String DEFAULT_CONFIG = """
            /* comments are allowed */
            {
                "parsers": [
                    { "jsoup-parser": {} },
                    // a parser with parameters
                    { "iped-evtx-parser": { "maxEventPerItem": 100 } },
                    { "iped-multiple-parser": { "parserName": "A", "parsers": ["jpeg-parser"], "_mime-include": ["image/jpeg"] } },
                    { "iped-multiple-parser": { "parserName": "B", "parsers": ["image-parser"], "_mime-include": ["image/bmp"] } },
                    { "flac-parser": {} }
                ],
                "encoding-detectors": [
                    { "universal-encoding-detector": {} }
                ]
            }
            """;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private Path write(String dir, String name, String content) throws Exception {
        Path path = folder.getRoot().toPath().resolve(dir).resolve(name);
        Files.createDirectories(path.getParent());
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
        return path;
    }

    private static List<String> parserKeys(JsonNode config) {
        List<String> keys = new ArrayList<>();
        for (JsonNode entry : config.get("parsers")) {
            String name = entry.fieldNames().next();
            JsonNode parserName = entry.get(name).get("parserName");
            keys.add(name + (parserName != null ? ":" + parserName.asText() : ""));
        }
        return keys;
    }

    private static JsonNode params(JsonNode config, int index) {
        return config.get("parsers").get(index).elements().next();
    }

    private static Parser unwrap(Parser parser) {
        while (parser instanceof ParserDecorator) {
            parser = ((ParserDecorator) parser).getWrappedParser();
        }
        return parser;
    }

    @Test
    public void testProfileIsMergedWithDefault() throws Exception {
        ParsersConfig config = new ParsersConfig();
        assertTrue(config.getResourceLookupFilter().accept(write("default", "ParserConfig.json", DEFAULT_CONFIG)));
        config.processConfig(write("default", "ParserConfig.json", DEFAULT_CONFIG));
        config.processConfig(write("profile", "ParserConfig.json", """
                {
                    "parsers": [
                        { "iped-evtx-parser": { "maxEventPerItem": "2K" } },
                        { "iped-multiple-parser": { "parserName": "B", "parsers": ["iped-tesseract-ocr-parser"], "_mime-include": ["image/gif"] } },
                        { "flac-parser": { "_disabled": true } },
                        { "rtf-parser": {} }
                    ]
                }
                """));

        JsonNode merged = new ObjectMapper().readTree(config.getTikaConfiguration());
        assertEquals(List.of("jsoup-parser", "iped-evtx-parser", "iped-multiple-parser:A", "iped-multiple-parser:B",
                "rtf-parser"), parserKeys(merged));
        // the size suffix is converted because the parameter is numeric
        assertTrue(params(merged, 1).get("maxEventPerItem").isNumber());
        assertEquals(2048, params(merged, 1).get("maxEventPerItem").asInt());
        // only the entry with the same parser name is replaced
        assertEquals("jpeg-parser", params(merged, 2).get("parsers").get(0).asText());
        assertEquals("iped-tesseract-ocr-parser", params(merged, 3).get("parsers").get(0).asText());
        assertEquals("image/gif", params(merged, 3).get("_mime-include").get(0).asText());
        // sections not present in the profile are kept
        assertEquals(1, merged.get("encoding-detectors").size());

        // the merged configuration is loaded by Tika
        Parser parser = TikaManager.loadParsers(Files.newInputStream(config.getTmpConfigFile().toPath()));
        assertTrue(config.getTmpConfigFile().getName().endsWith(".json"));
        var parsers = ((CompositeParser) parser).getParsers();
        assertTrue(unwrap(parsers.get(MediaType.image("jpeg"))) instanceof MultipleParser);
        assertTrue(unwrap(parsers.get(MediaType.image("gif"))) instanceof MultipleParser);
        assertNull(parsers.get(MediaType.image("bmp")));
        assertNull(parsers.get(MediaType.audio("x-flac")));
        assertTrue(unwrap(parsers.get(MediaType.application("x-elf-file"))) instanceof EvtxParser);
    }

    @Test
    public void testStringParametersKeepSizeLikeValues() throws Exception {
        ParsersConfig config = new ParsersConfig();
        config.processConfig(write("default", "ParserConfig.json", """
                { "parsers": [ { "iped-evtx-parser": { "groupBy": "10M" } } ] }
                """));
        JsonNode merged = new ObjectMapper().readTree(config.getTikaConfiguration());
        assertEquals("10M", params(merged, 0).get("groupBy").asText());
    }

    @Test
    public void testLegacyXmlIsRefused() throws Exception {
        ParsersConfig config = new ParsersConfig();
        config.processConfig(write("default", "ParserConfig.json", DEFAULT_CONFIG));
        Path legacy = write("profile", "ParserConfig.xml", "<properties><parsers></parsers></properties>");
        // a customization can not be silently ignored
        assertTrue(config.getResourceLookupFilter().accept(legacy));
        try {
            config.processConfig(legacy);
            fail("ParserConfig.xml must be refused");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("ParserConfig.json"));
        }
    }

}
