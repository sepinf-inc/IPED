package iped.parsers.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.apache.tika.metadata.Metadata;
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
    public void testWithoutTheKeysBeforeParsingAllGetThePrefix() {
        Metadata metadata = new Metadata();
        metadata.set(Metadata.CONTENT_TYPE, "text/html");
        metadata.set("URL", "https://example.com/page.html");

        MetadataUtil.normalizeMetadata(metadata);

        assertEquals("https://example.com/page.html", metadata.get(ExtraProperties.HTML_META_PREFIX + "URL"));
    }

}
