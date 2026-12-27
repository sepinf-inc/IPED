package iped.parsers.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.parsers.util.ShippedParserConfig;
import iped.parsers.util.ShippedParserConfig.Result;

/**
 * Checks, with the parser configuration distributed with IPED, the WARC and
 * ARC web archives: the body of each HTTP response is an embedded document
 * named after its address, and the strings of the file are kept when it is not
 * compressed.
 */
public class WebArchiveParserTest {

    private static ShippedParserConfig config;
    private static MimeTypes types;

    @BeforeClass
    public static void loadConfig() throws Exception {
        config = ShippedParserConfig.load("iped-multiple-parser", "iped-warc-parser", "iped-raw-string-parser");
        types = ShippedParserConfig.loadMimeTypes();
    }

    @Test
    public void testNameFromUri() {
        assertEquals("page.html", WebArchiveParser.getNameFromUri("http://example.org/dir/page.html"));
        assertEquals("page.html", WebArchiveParser.getNameFromUri("<http://example.org/dir/page.html?id=1&x=/y#top>"));
        assertEquals("dir", WebArchiveParser.getNameFromUri("https://example.org/dir/"));
        assertEquals("example.org", WebArchiveParser.getNameFromUri("https://example.org/"));
        assertEquals("example.org:8080", WebArchiveParser.getNameFromUri("http://example.org:8080"));
        assertEquals("robots.txt", WebArchiveParser.getNameFromUri(" example.org/robots.txt "));
        assertNull(WebArchiveParser.getNameFromUri("http://"));
        assertNull(WebArchiveParser.getNameFromUri(""));
    }

    @Test
    public void testWarc() throws Exception {
        MediaType type = ShippedParserConfig.detect(types, "/test-files/test_warc.warc");
        assertEquals("application/warc", type.toString());

        Result result = config.parse("/test-files/test_warc.warc", type);
        assertEquals(MultipleParser.class, result.parser.getClass());
        assertEquals(Arrays.asList("russellvets.org", "kendrick_joseph_b.jpg"), result.embeddedNames());

        Metadata page = result.embedded.get(0);
        assertEquals("https://russellvets.org/", page.get(WebArchiveParser.TARGET_URI));
        assertEquals("2023-05-18T12:18:43Z", page.get(WebArchiveParser.CAPTURE_DATE));
        assertEquals("192.249.125.194", page.get("warc:WARC-IP-Address"));
        assertEquals("<urn:uuid:220a24ae-f576-11ed-bd26-0242ac110002>", page.get("warc:WARC-Record-ID"));
        assertEquals("200", page.get("warc:http:status"));
        assertEquals("Mon, 02 Nov 2015 16:42:28 GMT", page.get("warc:http:Last-Modified"));
        assertEquals("1596", page.get(HttpHeaders.CONTENT_LENGTH));
        assertEquals(1596, result.embeddedContent.get(0).length);

        Metadata image = result.embedded.get(1);
        assertEquals("image/jpeg", image.get("warc:payload-content-type"));
        // JPEG signature
        assertEquals((byte) 0xFF, result.embeddedContent.get(1)[0]);
        assertEquals((byte) 0xD8, result.embeddedContent.get(1)[1]);

        // the headers of all the records, also of the ones that are not responses, stay in the text
        assertTrue(result.text, result.text.contains("WARC-Type: response"));
        assertTrue(result.text, result.text.contains("WARC-Target-URI: https://russellvets.org/"));
    }

    @Test
    public void testArc() throws Exception {
        MediaType type = ShippedParserConfig.detect(types, "/test-files/test_arc.arc");
        assertEquals("application/x-internet-archive", type.toString());

        Result result = config.parse("/test-files/test_arc.arc", type);
        assertEquals(MultipleParser.class, result.parser.getClass());
        assertEquals(Arrays.asList("robots.txt"), result.embeddedNames());

        Metadata record = result.embedded.get(0);
        assertEquals("http://www.uq.edu.au/robots.txt", record.get(WebArchiveParser.TARGET_URI));
        assertEquals("2005-06-14T07:01:51Z", record.get(WebArchiveParser.CAPTURE_DATE));
        assertEquals("302", record.get("warc:http:status"));
        assertEquals("http://www.uq.edu.au/", record.get("warc:http:Location"));
        String body = new String(result.embeddedContent.get(0), StandardCharsets.ISO_8859_1);
        assertEquals(278, body.length());

        assertTrue(result.text, result.text.contains("filedesc://"));
    }

    /**
     * The compressed archives have one gzip member per record: all of them must be
     * read, not only the first one.
     */
    @Test
    public void testCompressedWarc() throws Exception {
        // the type the detectors of Tika give by the content of the first gzip member
        MediaType type = MediaType.application("warc+gz");

        Result result = config.parse("/test-files/test_warc.warc.gz", type);
        assertEquals(WebArchiveParser.class, result.parser.getClass());
        assertEquals(Arrays.asList("russellvets.org", "kendrick_joseph_b.jpg"), result.embeddedNames());
        assertEquals(1596, result.embeddedContent.get(0).length);
        assertEquals(1916, result.embeddedContent.get(1).length);
        assertEquals("2023-05-18T12:39:12Z", result.embedded.get(1).get(WebArchiveParser.CAPTURE_DATE));
    }

    @Test
    public void testCompressedArc() throws Exception {
        MediaType type = MediaType.application("arc+gz");

        Result result = config.parse("/test-files/test_arc.arc.gz", type);
        assertEquals(WebArchiveParser.class, result.parser.getClass());
        assertEquals(1, result.embedded.size());
        assertEquals("200", result.embedded.get(0).get("warc:http:status"));
    }
}
