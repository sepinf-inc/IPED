package iped.parsers.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.junit.Test;

import iped.properties.ExtraProperties;

public class MetadataUtilTest {

    @Test
    public void testOnlyMetadataReadFromHtmlGetsThePrefix() {
        Metadata metadata = new Metadata();
        metadata.set(Metadata.CONTENT_TYPE, "text/html");
        // set by the parser of the container, e.g. the Chrome cache
        metadata.set("URL", "https://example.com/page.html");
        Set<String> keysBeforeParsing = new HashSet<>(Arrays.asList(metadata.names()));
        // read from the HTML
        metadata.set("generator", "some editor");

        MetadataUtil.normalizeMetadata(metadata, keysBeforeParsing);

        assertEquals("https://example.com/page.html", metadata.get("URL"));
        assertNull(metadata.get(ExtraProperties.HTML_META_PREFIX + "URL"));
        assertEquals("some editor", metadata.get(ExtraProperties.HTML_META_PREFIX + "generator"));
    }

    @Test
    public void testKeysBeforeParsingKeepTheirNamesInAnyType() {
        for (String[] type : new String[][] { { "image/jpeg", ExtraProperties.IMAGE_META_PREFIX },
                { "application/pdf", ExtraProperties.PDF_META_PREFIX }, { "audio/mpeg", ExtraProperties.AUDIO_META_PREFIX },
                { "video/mp4", ExtraProperties.VIDEO_META_PREFIX } }) {
            Metadata metadata = new Metadata();
            metadata.set(Metadata.CONTENT_TYPE, type[0]);
            metadata.set("URL", "https://example.com/file");
            Set<String> keysBeforeParsing = new HashSet<>(Arrays.asList(metadata.names()));
            metadata.set("Software", "some editor");

            MetadataUtil.normalizeMetadata(metadata, keysBeforeParsing);

            assertEquals(type[0], "https://example.com/file", metadata.get("URL"));
            assertEquals(type[0], "some editor", metadata.get(type[1] + "Software"));
        }
    }

    @Test
    public void testContentMetadataAddedBeforeParsingGetsTheNamesOfTheParsing() {
        Metadata item = new Metadata();
        item.set(Metadata.CONTENT_TYPE, "video/mp4");
        item.set("URL", "https://example.com/video");

        // as written by VideoThumbTask
        Metadata content = new Metadata();
        content.set("codec", "h264");
        content.set(Metadata.IMAGE_WIDTH.getName(), "1920");
        content.set(TikaCoreProperties.CREATED.getName(), "2024-01-02T03:04:05Z");
        content.set(Metadata.LATITUDE.getName(), "48.8577");
        content.set(Metadata.LONGITUDE.getName(), "2.295");
        content.set(Metadata.ALTITUDE.getName(), "100.0");
        MetadataUtil.addContentMetadata(content, "video/mp4", item);

        assertEquals("h264", item.get(ExtraProperties.VIDEO_META_PREFIX + "codec"));
        assertEquals("1920", item.get(ExtraProperties.VIDEO_META_PREFIX + "Width"));
        assertEquals("2024-01-02T03:04:05Z", item.get(ExtraProperties.COMMON_META_PREFIX + TikaCoreProperties.CREATED.getName()));
        assertEquals("48.8577;2.295", item.get(ExtraProperties.LOCATIONS));
        assertEquals("100.0", item.get(ExtraProperties.COMMON_META_PREFIX + Metadata.ALTITUDE.getName()));
        assertNull(item.get("codec"));
        assertNull(item.get(Metadata.LATITUDE));

        // then the parsing reads the same width and other keys
        Set<String> keysBeforeParsing = new HashSet<>(Arrays.asList(item.names()));
        item.set(Metadata.IMAGE_WIDTH.getName(), "1920");
        item.set("major_brand", "isom");
        MetadataUtil.normalizeMetadata(item, keysBeforeParsing);

        assertArrayEquals(new String[] { "1920" }, item.getValues(ExtraProperties.VIDEO_META_PREFIX + "Width"));
        assertEquals("isom", item.get(ExtraProperties.VIDEO_META_PREFIX + "major_brand"));
        assertEquals("h264", item.get(ExtraProperties.VIDEO_META_PREFIX + "codec"));
        assertEquals("https://example.com/video", item.get("URL"));
    }

    @Test
    public void testContentMetadataOfAnimatedImageGetsTheImagePrefix() {
        Metadata item = new Metadata();
        Metadata content = new Metadata();
        content.set("codec", "gif");
        content.set("framerate", "10.0");
        MetadataUtil.addContentMetadata(content, "image/gif", item);

        assertEquals("gif", item.get(ExtraProperties.IMAGE_META_PREFIX + "codec"));
        assertEquals("10.0", item.get(ExtraProperties.IMAGE_META_PREFIX + "framerate"));
        assertNull(item.get(Metadata.CONTENT_TYPE));
    }

    @Test
    public void testKeysBeforeParsingKeepTheirNamesWhenTheirCaseIsNormalized() {
        // the first spelling of a key in the case is kept for the next items
        Metadata first = new Metadata();
        first.set(Metadata.CONTENT_TYPE, "image/png");
        first.set("sourceAppName", "app");
        MetadataUtil.normalizeMetadata(first);

        Metadata metadata = new Metadata();
        metadata.set(Metadata.CONTENT_TYPE, "image/jpeg");
        metadata.set("SourceAppName", "app");
        Set<String> keysBeforeParsing = new HashSet<>(Arrays.asList(metadata.names()));

        MetadataUtil.normalizeMetadata(metadata, keysBeforeParsing);

        assertEquals("app", metadata.get("sourceAppName"));
        assertNull(metadata.get(ExtraProperties.IMAGE_META_PREFIX + "sourceAppName"));
    }

    @Test
    public void testWithoutTheKeysBeforeParsingAllGetThePrefix() {
        Metadata metadata = new Metadata();
        metadata.set(Metadata.CONTENT_TYPE, "text/html");
        metadata.set("URL", "https://example.com/page.html");

        MetadataUtil.normalizeMetadata(metadata);

        assertEquals("https://example.com/page.html", metadata.get(ExtraProperties.HTML_META_PREFIX + "URL"));
    }

}
