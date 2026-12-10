package iped.parsers.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.OfficeOpenXMLExtended;
import org.apache.tika.metadata.TikaCoreProperties;
import org.junit.Test;

import iped.properties.ExtraProperties;
import iped.properties.LegacyTikaKeys;

/**
 * The keys renamed by Tika 4 must keep, in the metadata of the items, the names
 * they had before.
 */
public class LegacyTikaKeysTest {

    @Test
    public void testNamesUsedUpToTika3() {
        assertEquals("resourceName", LegacyTikaKeys.of(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertEquals("X-TIKA:Parsed-By", ExtraProperties.TIKA_PARSER_USED);
        assertEquals("Message-Cc", LegacyTikaKeys.of(Message.MESSAGE_CC));
        assertEquals("Message:Raw-Header:Received", LegacyTikaKeys.of(Message.MESSAGE_RAW_HEADER_PREFIX + "Received"));
        assertEquals("Message:IsEmailAttachment", ExtraProperties.MESSAGE_IS_ATTACHMENT);
        assertEquals("NER_PERSON", LegacyTikaKeys.of("ner:PERSON"));
        // families not handled by the filter of Tika
        assertEquals("duration", LegacyTikaKeys.of("flv:duration"));
        assertEquals("pdf:foundNonAdobeExtensionName", LegacyTikaKeys.of("pdf:found-non-adobe-extension-name"));
        assertEquals("protected", LegacyTikaKeys.of(Office.PROTECTED_WORKSHEET));
        assertEquals("extended-properties:DocSecurityString", LegacyTikaKeys.of(OfficeOpenXMLExtended.DOC_SECURITY_STRING));
    }

    @Test
    public void testOtherKeysAreKept() {
        for (String key : new String[] { "Content-Type", "dc:creator", "resourceName", "Message-From", "X-TIKA:Parsed-By",
                ExtraProperties.COMMUNICATION_FROM, ExtraProperties.UFED_META_PREFIX + "id", "image:Width",
                "video:duration", "pdf:PDFVersion", "office:meta:word-count", ExtraProperties.LOCATIONS }) {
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
        metadata.addTrusted("flv:duration", "36.9");

        MetadataUtil.normalizeMetadata(metadata);

        assertEquals("video.flv", metadata.get("resourceName"));
        assertNull(metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertArrayEquals(new String[] { "a.Parser", "b.Parser" }, metadata.getValues(ExtraProperties.TIKA_PARSER_USED));
        assertEquals("36.9", metadata.get(ExtraProperties.VIDEO_META_PREFIX + "duration"));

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
        assertEquals("mailer", metadata.get("Message:Raw-Header:X-Mailer"));
    }

}
