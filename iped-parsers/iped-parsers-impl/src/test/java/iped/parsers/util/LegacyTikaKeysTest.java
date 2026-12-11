package iped.parsers.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.junit.Test;

import iped.properties.ExtraProperties;
import iped.properties.LegacyTikaKeys;

/**
 * The items use the names of the keys of Tika 4, except for the few keys that
 * IPED uses to build its own properties, which keep the names they had before.
 */
public class LegacyTikaKeysTest {

    @Test
    public void testNamesUsedBeforeTika4() {
        assertEquals("resourceName", LegacyTikaKeys.of(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertEquals("embeddedRelationshipId", LegacyTikaKeys.of(TikaCoreProperties.EMBEDDED_RELATIONSHIP_ID));
        assertEquals("Message-From", LegacyTikaKeys.of(Message.MESSAGE_FROM));
        assertEquals("Message-Cc", LegacyTikaKeys.of(Message.MESSAGE_CC));
        assertEquals("Message:IsEmailAttachment", ExtraProperties.MESSAGE_IS_ATTACHMENT);
        assertEquals("NER_PERSON", LegacyTikaKeys.of("ner:PERSON"));
    }

    @Test
    public void testNamesOfTika4() {
        assertEquals("tk:parsed-by", ExtraProperties.TIKA_PARSER_USED);
        for (String key : new String[] { Message.MESSAGE_RAW_HEADER_PREFIX + "Received",
                Message.MESSAGE_RECIPIENT_ADDRESS.getName(), "pdf:pdf-version", "access-permission:can-print",
                "tk:version-count", "flv:duration" }) {
            assertEquals(key, LegacyTikaKeys.of(key));
        }
    }

    @Test
    public void testOtherKeysAreKept() {
        for (String key : new String[] { "Content-Type", "dc:creator", "resourceName", "Message-From",
                ExtraProperties.COMMUNICATION_FROM, ExtraProperties.UFED_META_PREFIX + "id", "image:Width",
                "video:duration", "office:meta:word-count", ExtraProperties.LOCATIONS }) {
            assertEquals(key, LegacyTikaKeys.of(key));
        }
    }

    @Test
    public void testNormalizedMetadata() {
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "video/x-flv");
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, "video.flv");
        metadata.add(TikaCoreProperties.TIKA_PARSED_BY, "a.Parser");
        metadata.add(TikaCoreProperties.TIKA_PARSED_BY, "b.Parser");
        metadata.addTrusted("pdf:pdf-version", "1.7");

        MetadataUtil.normalizeMetadata(metadata);

        assertEquals("video.flv", metadata.get("resourceName"));
        assertNull(metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertArrayEquals(new String[] { "a.Parser", "b.Parser" }, metadata.getValues(ExtraProperties.TIKA_PARSER_USED));
        assertEquals("1.7", metadata.get(ExtraProperties.VIDEO_META_PREFIX + "pdf:pdf-version"));

        // normalizing again, as when an item is processed twice, changes nothing
        String[] names = metadata.names();
        MetadataUtil.normalizeMetadata(metadata);
        assertArrayEquals(names, metadata.names());
    }

    @Test
    public void testNormalizedEmailMetadata() {
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "message/rfc822");
        metadata.add(Message.MESSAGE_FROM, "from@example.com");
        metadata.add(Message.MESSAGE_CC, "cc@example.com");
        metadata.add(Message.MESSAGE_RAW_HEADER_PREFIX + "X-Mailer", "mailer");

        MetadataUtil.normalizeMetadata(metadata);

        assertEquals("from@example.com", metadata.get(ExtraProperties.COMMUNICATION_FROM));
        assertEquals("cc@example.com", metadata.get("Message-Cc"));
        assertEquals("mailer", metadata.get(Message.MESSAGE_RAW_HEADER_PREFIX + "X-Mailer"));
    }

    @Test
    public void testPropertiesOfIpedKeepTheirPrefix() {
        // a transcribed audio that the parser reports as video
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "video/mp4");
        metadata.set(ExtraProperties.TRANSCRIPT_ATTR, "transcription");
        metadata.set(ExtraProperties.CONFIDENCE_ATTR, "0.9");

        MetadataUtil.normalizeMetadata(metadata);

        assertEquals("transcription", metadata.get(ExtraProperties.TRANSCRIPT_ATTR));
        assertEquals("0.9", metadata.get(ExtraProperties.CONFIDENCE_ATTR));
    }

    @Test
    public void testCloneCopiesTheKeysOfTika() {
        // Tika only accepts its own keys through the trusted API
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, "file.txt");
        metadata.add(TikaCoreProperties.TIKA_PARSED_BY, "a.Parser");
        metadata.add(TikaCoreProperties.TIKA_PARSED_BY, "b.Parser");

        Metadata clone = MetadataUtil.clone(metadata);

        assertEquals("file.txt", clone.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertArrayEquals(new String[] { "a.Parser", "b.Parser" }, clone.getValues(TikaCoreProperties.TIKA_PARSED_BY));
    }

}
