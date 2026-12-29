package iped.engine.tika;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Random;

import org.apache.tika.config.loader.TikaJsonConfig;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.detect.AutoDetectReader;
import org.apache.tika.detect.Detector;
import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.BeforeClass;
import org.junit.Test;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import iped.parsers.standard.RawStringParser;
import iped.parsers.util.Util;

/**
 * The encoding detectors of the default configuration, from the content of a
 * file to its extracted text.
 */
public class EncodingDetectionTest {

    private static final String TEXT = "Uma noite destas, vindo da cidade para o Engenho Novo, encontrei no trem "
            + "da Central um rapaz aqui do bairro, que eu conheço de vista e de chapéu. Cumprimentou-me, sentou-se "
            + "ao pé de mim, falou da lua e dos ministros, e acabou recitando-me versos.\r\n";

    private static final String RUSSIAN_TEXT = "Все счастливые семьи похожи друг на друга, каждая несчастливая "
            + "семья несчастлива по-своему. Всё смешалось в доме Облонских.\r\n";

    private static final Charset WINDOWS_1252 = Charset.forName("windows-1252");
    private static final Charset WINDOWS_1251 = Charset.forName("windows-1251");

    private static Detector detector;
    private static EncodingDetector encodingDetector;
    private static Parser parser;

    /**
     * The encoding detectors of the default configuration, in their order there,
     * with the type detectors and the text parser of Tika.
     */
    @BeforeClass
    public static void loadConfiguration() throws Exception {
        ObjectMapper mapper = JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();
        JsonNode defaultConfig = mapper.readTree(Paths.get("../iped-app/resources/config/conf/ParserConfig.json").toFile());
        ObjectNode config = mapper.createObjectNode();
        config.set("encoding-detectors", defaultConfig.get("encoding-detectors"));
        config.putArray("parsers").addObject().putObject("text-and-csv-parser");

        TikaJsonConfig jsonConfig = TikaJsonConfig.load(new ByteArrayInputStream(mapper.writeValueAsBytes(config)));
        TikaLoader loader = TikaLoader.load(jsonConfig, EncodingDetectionTest.class.getClassLoader());
        detector = loader.loadDetectors();
        encodingDetector = loader.loadEncodingDetectors();
        parser = loader.loadParsers();
    }

    private static byte[] concat(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part);
        }
        return out.toByteArray();
    }

    private static MediaType detectType(byte[] bytes) throws IOException {
        try (TikaInputStream stream = TikaInputStream.get(bytes)) {
            return detector.detect(stream, new Metadata(), new ParseContext());
        }
    }

    /**
     * Extracts the text as the processing does: the type is detected from the
     * content, the text parser uses the configured encoding detectors and content
     * of unknown type goes to the strings parser.
     */
    private static String extract(byte[] bytes) throws Exception {
        ParseContext context = new ParseContext();
        context.set(EncodingDetector.class, encodingDetector);
        Metadata metadata = new Metadata();
        BodyContentHandler handler = new BodyContentHandler(-1);
        try (TikaInputStream stream = TikaInputStream.get(bytes)) {
            MediaType type = detector.detect(stream, metadata, context);
            if (MediaType.OCTET_STREAM.equals(type)) {
                new RawStringParser().parse(stream, handler, metadata, context);
            } else {
                assertEquals(MediaType.TEXT_PLAIN, type);
                metadata.set(HttpHeaders.CONTENT_TYPE, type.toString());
                parser.parse(stream, handler, metadata, context);
            }
        }
        return handler.toString();
    }

    private static Charset detectEncoding(byte[] bytes, Metadata metadata) throws Exception {
        try (AutoDetectReader reader = new AutoDetectReader(new ByteArrayInputStream(bytes), metadata, encodingDetector)) {
            return reader.getCharset();
        }
    }

    @Test
    public void testUtf16WithoutByteOrderMark() throws Exception {
        // a file that Tika 4 detects as plain text
        byte[] file = Files.readAllBytes(Paths.get("../iped-parsers/iped-parsers-impl/src/test/resources/test-files/test_utf16"));
        assertEquals(MediaType.TEXT_PLAIN, detectType(file));
        String text = extract(file);
        assertTrue(text, text.contains("codificada"));
        assertTrue(text, text.contains("utilizada"));

        // the type detected depends on the content: the words must be found in any case
        for (Charset charset : new Charset[] { StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE }) {
            for (int len = 40; len <= TEXT.length(); len += 7) {
                text = extract(TEXT.substring(0, len).getBytes(charset));
                String message = charset + " " + len + ": " + text;
                assertTrue(message, text.contains("noite destas"));
                if (len == TEXT.length()) {
                    assertTrue(message, text.contains("conheço de vista e de chapéu"));
                }
            }
            assertEquals(charset, detectEncoding(TEXT.getBytes(charset), new Metadata()));
            assertEquals(charset, detectEncoding(RUSSIAN_TEXT.getBytes(charset), new Metadata()));
        }
    }

    @Test
    public void testOtherEncodings() throws Exception {
        for (Charset charset : new Charset[] { StandardCharsets.UTF_8, WINDOWS_1252 }) {
            String text = extract(TEXT.getBytes(charset));
            assertTrue(charset + ": " + text, text.contains("conheço de vista e de chapéu"));
        }
        for (Charset charset : new Charset[] { StandardCharsets.UTF_8, WINDOWS_1251 }) {
            String text = extract(RUSSIAN_TEXT.getBytes(charset));
            assertTrue(charset + ": " + text, text.contains("счастливые семьи"));
        }
        String text = extract(("\uFEFF" + TEXT).getBytes(StandardCharsets.UTF_16LE));
        assertTrue(text, text.contains("conheço de vista e de chapéu"));
        text = extract(("\uFEFF" + TEXT).getBytes(StandardCharsets.UTF_8));
        assertTrue(text, text.contains("conheço de vista e de chapéu"));

        assertEquals(StandardCharsets.US_ASCII, detectEncoding("plain text\n".getBytes(StandardCharsets.US_ASCII), new Metadata()));
    }

    @Test
    public void testDeclaredEncoding() throws Exception {
        // the encoding that a parser of IPED declares for the content it extracts
        Metadata metadata = new Metadata();
        metadata.set(Util.KNOWN_CONTENT_ENCODING, WINDOWS_1252.name());
        assertEquals(WINDOWS_1252, detectEncoding(TEXT.getBytes(WINDOWS_1252), metadata));
        metadata = new Metadata();
        metadata.set(Util.KNOWN_CONTENT_ENCODING, StandardCharsets.UTF_8.name());
        assertEquals(StandardCharsets.UTF_8, detectEncoding("ação".getBytes(StandardCharsets.UTF_8), metadata));

        // the meta tag of an HTML, right and wrong
        String html = "<html><head><meta charset=\"%s\"></head><body><p>" + TEXT + "</p></body></html>";
        assertEquals(WINDOWS_1252, detectEncoding(String.format(html, "windows-1252").getBytes(WINDOWS_1252), new Metadata()));
        assertEquals(StandardCharsets.UTF_8, detectEncoding(String.format(html, "UTF-8").getBytes(StandardCharsets.UTF_8), new Metadata()));
        assertEquals(StandardCharsets.UTF_8, detectEncoding(String.format(html, "windows-1252").getBytes(StandardCharsets.UTF_8), new Metadata()));
    }

    @Test
    public void testBinaryDataIsNotReadAsText() throws Exception {
        byte[] random = new byte[4096];
        new Random(1).nextBytes(random);
        assertEquals(MediaType.OCTET_STREAM, detectType(random));
        assertEquals(MediaType.OCTET_STREAM, detectType(new byte[4096]));

        // numbers of 16 bits
        byte[] numbers = new byte[512];
        for (int i = 0; i < 256; i++) {
            numbers[2 * i] = (byte) (255 - i);
        }
        assertEquals(MediaType.OCTET_STREAM, detectType(numbers));

        // the strings of a binary file are still extracted, in any of their encodings
        byte[] binary = concat(random, TEXT.getBytes(StandardCharsets.UTF_16LE), random, TEXT.getBytes(WINDOWS_1252), random);
        assertEquals(MediaType.OCTET_STREAM, detectType(binary));
        String text = extract(binary);
        assertEquals(text, 2, text.split("noite destas", -1).length - 1);
    }

}
