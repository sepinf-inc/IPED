package iped.parsers.util;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.mime.MimeTypesFactory;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ParserDecorator;
import org.apache.tika.sax.BodyContentHandler;
import org.xml.sax.ContentHandler;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import iped.content.TikaManager;

/**
 * The parser configuration and the signatures distributed with IPED
 * (iped-app/resources/config/conf), for the tests that check which parser a
 * type reaches and what it extracts.
 */
public final class ShippedParserConfig {

    private static final File CONF_DIR = new File("../../iped-app/resources/config/conf");

    private static final ObjectMapper MAPPER = JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();

    private final Parser parsers;

    private ShippedParserConfig(Parser parsers) {
        this.parsers = parsers;
    }

    /** @return ParserConfig.json as it is distributed */
    public static JsonNode readJson() throws IOException {
        File file = new File(CONF_DIR, "ParserConfig.json");
        assertTrue("not found: " + file.getAbsolutePath(), file.isFile());
        return MAPPER.readTree(file);
    }

    /**
     * Loads the configuration with the parsers of Tika and the given parsers of
     * IPED. The others are left out: several keep environment-dependent state in
     * static fields.
     */
    public static ShippedParserConfig load(String... ipedParsers) throws Exception {
        Set<String> keep = new HashSet<>(Arrays.asList(ipedParsers));
        JsonNode json = readJson();
        for (String section : new String[] { "parsers", "encoding-detectors" }) {
            for (Iterator<JsonNode> it = json.get(section).iterator(); it.hasNext();) {
                String name = it.next().fieldNames().next();
                if (name.startsWith("iped-") && !keep.contains(name)) {
                    it.remove();
                }
            }
        }
        return new ShippedParserConfig(TikaManager.loadParsers(new ByteArrayInputStream(MAPPER.writeValueAsBytes(json))));
    }

    /** @return the types of Tika with the ones of CustomSignatures.xml */
    public static MimeTypes loadMimeTypes() throws Exception {
        File file = new File(CONF_DIR, "CustomSignatures.xml");
        assertTrue("not found: " + file.getAbsolutePath(), file.isFile());
        return MimeTypesFactory.create(MimeTypes.class.getResource("tika-mimetypes.xml"), file.toURI().toURL());
    }

    /** @return the base type of the detected type, as SignatureTask keeps it */
    public static MediaType detect(MimeTypes types, String resource) throws IOException {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, resource.substring(resource.lastIndexOf('/') + 1));
        try (TikaInputStream in = TikaInputStream.get(open(resource))) {
            return types.detect(in, metadata, new ParseContext()).getBaseType();
        }
    }

    /** @return the parser configured for exactly this type, or null */
    public Parser getParser(MediaType type) {
        Parser parser = ((CompositeParser) parsers).getParsers().get(type);
        while (parser instanceof ParserDecorator) {
            parser = ((ParserDecorator) parser).getWrappedParser();
        }
        return parser;
    }

    /** Parses a test file with the parser configured for the type. */
    public Result parse(String resource, MediaType type) throws Exception {
        Parser parser = getParser(type);
        assertNotNull("no parser for " + type, parser);
        Result result = new Result();
        result.parser = parser;
        result.metadata.set(HttpHeaders.CONTENT_TYPE, type.toString());
        result.metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, resource.substring(resource.lastIndexOf('/') + 1));
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, result);
        BodyContentHandler handler = new BodyContentHandler(-1);
        try (TikaInputStream in = TikaInputStream.get(open(resource))) {
            parser.parse(in, handler, result.metadata, context);
        }
        result.text = handler.toString();
        return result;
    }

    private static InputStream open(String resource) {
        InputStream in = ShippedParserConfig.class.getResourceAsStream(resource);
        assertNotNull("not found: " + resource, in);
        return in;
    }

    /** What a parser gave for a file, with the embedded documents it sent to the extractor. */
    public static class Result implements EmbeddedDocumentExtractor {

        public Parser parser;
        public final Metadata metadata = new Metadata();
        public String text;
        public final List<Metadata> embedded = new ArrayList<>();
        public final List<byte[]> embeddedContent = new ArrayList<>();

        public List<String> embeddedNames() {
            List<String> names = new ArrayList<>();
            for (Metadata m : embedded) {
                names.add(m.get(TikaCoreProperties.RESOURCE_NAME_KEY));
            }
            return names;
        }

        @Override
        public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
            return true;
        }

        @Override
        public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
                throws IOException {
            embedded.add(metadata);
            embeddedContent.add(stream.readAllBytes());
        }
    }
}
