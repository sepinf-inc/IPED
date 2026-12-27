package iped.parsers.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;

import org.apache.tika.metadata.DublinCore;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.parser.mkv.MatroskaParser;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.parsers.util.ShippedParserConfig;
import iped.parsers.util.ShippedParserConfig.Result;

/**
 * Checks, with the parser configuration distributed with IPED, that the text
 * subtitles of Matroska and WebM videos are extracted. The parser must come
 * after EmptyVideoParser, which takes the video types that have no parser.
 */
public class MatroskaParserConfigTest {

    private static ShippedParserConfig config;
    private static MimeTypes types;

    @BeforeClass
    public static void loadConfig() throws Exception {
        config = ShippedParserConfig.load("iped-empty-video-parser");
        types = ShippedParserConfig.loadMimeTypes();
    }

    private static Result parse(String resource, String expectedType) throws Exception {
        MediaType type = ShippedParserConfig.detect(types, resource);
        assertEquals(expectedType, type.toString());
        Result result = config.parse(resource, type);
        assertEquals(MatroskaParser.class, result.parser.getClass());
        assertNull(result.metadata.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING));
        return result;
    }

    @Test
    public void testAllTypes() {
        for (String type : new String[] { "application/x-matroska", "video/x-matroska", "audio/x-matroska", "video/webm" }) {
            assertEquals(type, MatroskaParser.class, config.getParser(MediaType.parse(type)).getClass());
        }
        // the other videos stay with the parser of IPED
        assertEquals(EmptyVideoParser.class, config.getParser(MediaType.video("x-msvideo")).getClass());
    }

    @Test
    public void testMatroskaSubtitles() throws Exception {
        Result result = parse("/test-files/test_mkvSubtitles.mkv", "video/x-matroska");
        assertEquals(1, result.embedded.size());
        Metadata track = result.embedded.get(0);
        assertEquals("track-2.vtt", track.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertEquals("por", track.get(DublinCore.LANGUAGE));
        assertEquals("Test track", track.get(DublinCore.TITLE));
        String subtitles = new String(result.embeddedContent.get(0), StandardCharsets.UTF_8);
        assertTrue(subtitles, subtitles.contains("First subtitle line of the Matroska test"));
        assertTrue(subtitles, subtitles.contains("Segunda linha da legenda com acentuação"));
    }

    @Test
    public void testWebmSubtitles() throws Exception {
        Result result = parse("/test-files/test_webmSubtitles.webm", "video/webm");
        assertEquals(1, result.embedded.size());
        String subtitles = new String(result.embeddedContent.get(0), StandardCharsets.UTF_8);
        assertTrue(subtitles, subtitles.contains("First subtitle line of the Matroska test"));
        assertTrue(subtitles, subtitles.contains("Segunda linha da legenda com acentuação"));
    }
}
