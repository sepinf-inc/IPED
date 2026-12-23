package iped.parsers.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.Iterator;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ParserDecorator;
import org.apache.tika.parser.microsoft.onenote.OneNoteParser;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.content.TikaManager;

/**
 * Checks, with the parser configuration distributed with IPED
 * (iped-app/resources/config/conf/ParserConfig.json), that OneNote files reach
 * OneNoteParser. IPED keeps only the base type of the detected type
 * (application/onenote), while Tika registers the parser for the types with the
 * format parameter.
 */
public class OneNoteParserConfigTest {

    private static final File PARSER_CONFIG = new File("../../iped-app/resources/config/conf/ParserConfig.json");

    /** the type IPED gives to .one and .onetoc2 files */
    private static final MediaType ONENOTE = MediaType.application("onenote");

    private static Parser config;

    @BeforeClass
    public static void loadConfig() throws Exception {
        assertTrue("not found: " + PARSER_CONFIG.getAbsolutePath(), PARSER_CONFIG.isFile());
        ObjectMapper mapper = JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();
        JsonNode json = mapper.readTree(PARSER_CONFIG);
        // the IPED parsers are not needed here, and several keep environment-dependent state in static fields
        for (String section : new String[] { "parsers", "encoding-detectors" }) {
            for (Iterator<JsonNode> it = json.get(section).iterator(); it.hasNext();) {
                if (it.next().fieldNames().next().startsWith("iped-")) {
                    it.remove();
                }
            }
        }
        config = TikaManager.loadParsers(new ByteArrayInputStream(mapper.writeValueAsBytes(json)));
    }

    @Test
    public void testBaseTypeReachesOneNoteParser() {
        Parser parser = ((CompositeParser) config).getParsers().get(ONENOTE);
        while (parser instanceof ParserDecorator) {
            parser = ((ParserDecorator) parser).getWrappedParser();
        }
        assertEquals(OneNoteParser.class, parser == null ? null : parser.getClass());
    }

    @Test
    public void testPageHistoryIsExtracted() throws Exception {
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, ONENOTE.toString());
        BodyContentHandler handler = new BodyContentHandler(-1);
        try (TikaInputStream in = TikaInputStream.get(getClass().getResourceAsStream("/test-files/test_oneNote.one"))) {
            config.parse(in, handler, metadata, new ParseContext());
        }
        String text = handler.toString();
        // text of the current version of the page
        assertTrue(text, text.contains("way too much information about poptarts to handle."));
        // text that only earlier versions of the page have, extracted with includePageHistory
        assertTrue(text, text.contains("Why would you do that"));
        // no fallback to the dump of the strings of the file
        assertNull(metadata.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
    }
}
