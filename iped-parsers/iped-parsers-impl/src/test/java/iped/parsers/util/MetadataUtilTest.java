package iped.parsers.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.junit.Test;

import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

/**
 * The metadata of the items use the names of the keys of Tika 4.
 */
public class MetadataUtilTest {

    @Test
    public void testNamesOfTika4() {
        assertEquals("tk:parsed-by", ExtraProperties.TIKA_PARSER_USED);
        assertEquals("message:IsEmailAttachment", ExtraProperties.MESSAGE_IS_ATTACHMENT);
        assertTrue(ExtraProperties.COMMUNICATION_BASIC_PROPS.contains("message:cc"));
        assertTrue(ExtraProperties.COMMUNICATION_BASIC_PROPS.contains("message:bcc"));
    }

    @Test
    public void testFileSystemTagsOfImagesAreRemoved() {
        // Tika 4 writes the file-system tags of metadata-extractor, which describe the temp file it read
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "image/jpeg");
        metadata.addTrusted("img:File Name", "apache-tika-123.tmp");
        metadata.addTrusted("img:File Size", "1024 bytes");
        metadata.addTrusted("img:File Modified Date", "Fri Dec 11 09:29:51 -03:00 2026");
        metadata.addTrusted("File Name", "apache-tika-123.tmp");
        metadata.addTrusted("img:Image Width", "1024 pixels");

        MetadataUtil.normalizeMetadata(metadata);

        for (String name : metadata.names()) {
            assertTrue(name, !name.contains("File Name") && !name.contains("File Size") && !name.contains("File Modified Date"));
        }
        assertEquals("1024 pixels", metadata.get(ExtraProperties.IMAGE_META_PREFIX + "img:Image Width"));
    }

    @Test
    public void testEncodingDetectionTraceIsRemoved() {
        // the chosen encoding and its detector are kept, the list of the candidates is not
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "application/pdf");
        metadata.set(TikaCoreProperties.DETECTED_ENCODING, "UTF-8");
        metadata.set(TikaCoreProperties.ENCODING_DETECTOR, "MojibusterEncodingDetector");
        metadata.set(TikaCoreProperties.ENCODING_DETECTION_TRACE, "MojibusterEncodingDetector->UTF-8[STATISTICAL](0.90)");
        MetadataUtil.normalizeMetadata(metadata);

        for (String name : metadata.names()) {
            assertTrue(name, !name.contains("encoding-detection-trace"));
        }
        assertEquals("UTF-8", metadata.get(ExtraProperties.PDF_META_PREFIX + "tk:detected-encoding"));
        assertEquals("MojibusterEncodingDetector", metadata.get(ExtraProperties.PDF_META_PREFIX + "tk:encoding-detector"));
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

        assertEquals("video.flv", metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertNull(metadata.get(ExtraProperties.VIDEO_META_PREFIX + TikaCoreProperties.RESOURCE_NAME_KEY.getName()));
        assertArrayEquals(new String[] { "a.Parser", "b.Parser" }, metadata.getValues(ExtraProperties.TIKA_PARSER_USED));
        assertEquals("1.7", metadata.get(ExtraProperties.VIDEO_META_PREFIX + "pdf:pdf-version"));

        // normalizing again, as when an item is processed twice, changes nothing
        String[] names = metadata.names();
        MetadataUtil.normalizeMetadata(metadata);
        assertArrayEquals(names, metadata.names());
    }

    @Test
    public void testTikaContentKeysAreGroupedByType() {
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "application/pdf");
        metadata.set(TikaCoreProperties.HAS_SIGNATURE, "true");
        metadata.addTrusted("tk:version-count", "2");
        metadata.add(TikaCoreProperties.TIKA_PARSED_BY, "a.Parser");
        metadata.addTrusted("tk:embedded-depth", "1");

        MetadataUtil.normalizeMetadata(metadata);

        // properties of the file
        assertEquals("true", metadata.get(ExtraProperties.PDF_META_PREFIX + "tk:has-signature"));
        assertEquals("2", metadata.get(ExtraProperties.PDF_META_PREFIX + "tk:version-count"));
        assertNull(metadata.get(TikaCoreProperties.HAS_SIGNATURE));
        // keys about the parsing
        assertEquals("a.Parser", metadata.get(ExtraProperties.TIKA_PARSER_USED));
        assertEquals("1", metadata.get("tk:embedded-depth"));

        String[] names = metadata.names();
        MetadataUtil.normalizeMetadata(metadata);
        assertArrayEquals(names, metadata.names());
    }

    @Test
    public void testHtmlCopiesOfTheItemMetadataAreRemoved() {
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "text/html");
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, "History");
        metadata.set("ufed:id", "abc");
        // read back by the HTML parser from the head of the generated HTML
        metadata.addTrusted("html:tk:resource-name", "History");
        metadata.add("html:ufed:id", "abc");
        // properties of the item that are no longer in the metadata when it is parsed
        metadata.add("html:" + ExtraProperties.ITEM_VIRTUAL_ID, "1");
        metadata.add("html:" + BasicProps.HASCHILD, "true");
        metadata.add("html:3Dkeywords", "k");
        // metadata of the page itself
        metadata.add("html:viewport", "width=device-width");
        metadata.add("html:generator", "a");
        metadata.add("generator", "b");

        MetadataUtil.normalizeMetadata(metadata);

        assertNull(metadata.get("html:tk:resource-name"));
        assertNull(metadata.get("html:" + ExtraProperties.ITEM_VIRTUAL_ID));
        assertNull(metadata.get("html:ufed:id"));
        assertNull(metadata.get("html:" + BasicProps.HASCHILD));
        assertEquals("k", metadata.get("html:keywords"));
        assertEquals("width=device-width", metadata.get("html:viewport"));
        assertArrayEquals(new String[] { "a", "b" }, metadata.getValues("html:generator"));
    }

    @Test
    public void testCaseOfHtmlMetaDoesNotDependOnOtherDocuments() {
        // the spelling of the first document seen must not be kept
        for (String[] spellings : new String[][] { { "Generator", "generator" }, { "generator", "Generator" } }) {
            Metadata previous = new Metadata();
            previous.set(HttpHeaders.CONTENT_TYPE, "text/html");
            previous.add("html:" + spellings[0], "prior");
            MetadataUtil.normalizeMetadata(previous);
            assertArrayEquals(new String[] { "prior" }, previous.getValues("html:generator"));

            Metadata metadata = new Metadata();
            metadata.set(HttpHeaders.CONTENT_TYPE, "text/html");
            metadata.add("html:" + spellings[1], "a");
            metadata.add(spellings[0], "b");
            MetadataUtil.normalizeMetadata(metadata);

            assertArrayEquals(new String[] { "a", "b" }, metadata.getValues("html:generator"));
            for (String name : metadata.names()) {
                assertTrue(name, name.equals("html:generator") || !name.equalsIgnoreCase("html:generator"));
            }
        }
    }

    @Test
    public void testHtmlKeysOfTheParserKeepTheirCase() {
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "text/html");
        metadata.set(HttpHeaders.CONTENT_LANGUAGE, "pt");
        metadata.add("html:content-language", "pt-BR");
        metadata.add("html:Last-Modified", "2020-01-01");

        MetadataUtil.normalizeMetadata(metadata);

        assertArrayEquals(new String[] { "pt", "pt-BR" },
                metadata.getValues("html:" + HttpHeaders.CONTENT_LANGUAGE.getName()));
        assertNull(metadata.get("html:content-language"));
        assertEquals("2020-01-01", metadata.get("html:last-modified"));
        assertNull(metadata.get("html:Last-Modified"));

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
        assertEquals("cc@example.com", metadata.get(Message.MESSAGE_CC));
        assertEquals("mailer", metadata.get(Message.MESSAGE_RAW_HEADER_PREFIX + "X-Mailer"));
        assertNull(metadata.get(Message.MESSAGE_FROM));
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
