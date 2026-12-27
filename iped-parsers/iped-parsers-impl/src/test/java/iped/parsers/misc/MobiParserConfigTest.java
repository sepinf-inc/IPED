package iped.parsers.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.apache.tika.metadata.DublinCore;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.parser.mobi.MobiParser;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.parsers.util.ShippedParserConfig;
import iped.parsers.util.ShippedParserConfig.Result;

/**
 * Checks, with the parser configuration distributed with IPED, that the
 * Mobipocket and Kindle e-books have their text, metadata and images
 * extracted.
 */
public class MobiParserConfigTest {

    private static ShippedParserConfig config;
    private static MimeTypes types;

    @BeforeClass
    public static void loadConfig() throws Exception {
        config = ShippedParserConfig.load();
        types = ShippedParserConfig.loadMimeTypes();
    }

    private static Result parse(String resource, String expectedType) throws Exception {
        MediaType type = ShippedParserConfig.detect(types, resource);
        assertEquals(expectedType, type.toString());
        Result result = config.parse(resource, type);
        assertEquals(MobiParser.class, result.parser.getClass());

        Metadata metadata = result.metadata;
        assertEquals("The Test Book", metadata.get(DublinCore.TITLE));
        assertEquals(Arrays.asList("Ada Example", "Bob Example"), Arrays.asList(metadata.getValues(DublinCore.CREATOR)));
        assertEquals("Tika Press", metadata.get(DublinCore.PUBLISHER));
        assertEquals("2021-03-04", metadata.get(TikaCoreProperties.CREATED));
        assertEquals("none", metadata.get("mobi:encryption"));
        assertTrue(result.text, result.text.contains("Chapter One"));
        assertEquals(Arrays.asList("cover.jpeg", "thumbnail.png", "image5.gif"), result.embeddedNames());
        return result;
    }

    @Test
    public void testMobipocket() throws Exception {
        Result result = parse("/test-files/test_mobi.mobi", "application/x-mobipocket-ebook");
        assertEquals("6", result.metadata.get("mobi:version"));
        assertTrue(result.text, result.text.contains("The café opened at dawn."));
    }

    @Test
    public void testKindleFormat8() throws Exception {
        Result result = parse("/test-files/test_mobiKf8.azw3", "application/vnd.amazon.mobi8-ebook");
        assertEquals("8", result.metadata.get("mobi:version"));
        assertTrue(result.text, result.text.contains("Zwölf Bögen, grüne Türen."));
    }

    @Test
    public void testOldKindleType() {
        assertEquals(MobiParser.class, config.getParser(MediaType.application("vnd.amazon.ebook")).getClass());
    }
}
