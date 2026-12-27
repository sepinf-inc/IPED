package iped.parsers.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

import org.apache.tika.metadata.Geographic;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.TIFF;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.image.ImageMetadataExtractor;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.content.TikaManager;
import iped.parsers.image.TiffPageParser;
import iped.parsers.standard.StandardParser;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.properties.MediaTypes;

/**
 * Characterization test of {@link MetadataUtil#normalizeMetadata(Metadata)},
 * which decides the names of all the metadata fields of the index.
 * <p>
 * Each case normalizes a synthetic metadata and compares the result to the one
 * stored in {@value #EXPECTED_RESOURCE}. That file was generated from the code
 * as it was before the normalization became a chain of filters, so any
 * difference means that the name, the values or the order of the values of some
 * field changed.
 * <p>
 * If a change of behaviour is intended, regenerate the file by running this
 * test with {@code -Diped.updateExpectedMetadata=true} and review its diff.
 */
public class MetadataUtilNormalizeTest {

    private static final String EXPECTED_RESOURCE = "/test-files/metadata-normalize-expected.txt";

    private static final String UPDATE_PROP = "iped.updateExpectedMetadata";

    private static final String CASE_MARK = "### ";

    // replaces the localized subject of the messages without one
    private static final String NO_SUBJECT = "${MetadataUtil.NoSubject}";

    private static final String CUSTOM_PREFIX = "ipedtest:";

    private static final String JPEG = "image/jpeg";
    private static final String PLAIN = "text/plain";
    private static final String MSG = MediaTypes.OUTLOOK_MSG.toString();

    private static final String LAT = Geographic.LATITUDE.getName();
    private static final String LON = Geographic.LONGITUDE.getName();
    private static final String ALT = Geographic.ALTITUDE.getName();
    private static final String UFED = ExtraProperties.UFED_META_PREFIX;
    private static final String TITLE = TikaCoreProperties.TITLE.getName();
    private static final String THUMB = ExtraProperties.THUMBNAIL_BASE64;

    private static final boolean update = Boolean.getBoolean(UPDATE_PROP);

    private static final Map<String, String> expected = new TreeMap<>();

    private static final Map<String, String> actual = new TreeMap<>();

    @BeforeClass
    public static void setUp() throws IOException {
        // the media types hierarchy is used to choose the prefix of the keys
        TikaManager.initializeTikaConfig(false, false);
        MetadataUtil.addCustomMetadataPrefix(CUSTOM_PREFIX);
        if (update) {
            return;
        }
        try (InputStream is = MetadataUtilNormalizeTest.class.getResourceAsStream(EXPECTED_RESOURCE)) {
            assertNotNull(EXPECTED_RESOURCE + " not found", is);
            String name = null;
            StringBuilder sb = new StringBuilder();
            for (String line : new String(is.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (line.startsWith(CASE_MARK)) {
                    if (name != null) {
                        expected.put(name, sb.toString());
                    }
                    name = line.substring(CASE_MARK.length());
                    sb.setLength(0);
                } else {
                    sb.append(line).append('\n');
                }
            }
            if (name != null) {
                expected.put(name, sb.toString());
            }
        }
    }

    @AfterClass
    public static void writeExpected() throws IOException {
        if (update) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : actual.entrySet()) {
                sb.append(CASE_MARK).append(e.getKey()).append('\n').append(e.getValue());
            }
            Path file = Paths.get("src/test/resources" + EXPECTED_RESOURCE);
            Files.write(file, sb.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * @param contentType
     *            the Content-Type, null to not set it
     * @param keysAndValues
     *            pairs of key and value, repeat the key to add more values
     */
    private static Metadata meta(String contentType, String... keysAndValues) {
        Metadata metadata = new Metadata();
        if (contentType != null) {
            metadata.addTrusted("Content-Type", contentType);
        }
        for (int i = 0; i < keysAndValues.length; i += 2) {
            metadata.addTrusted(keysAndValues[i], keysAndValues[i + 1]);
        }
        return metadata;
    }

    // metadata with keys of different kinds: plain, common, of Tika 4, basic property and with a kept prefix
    private static Metadata sample(String contentType, String... keysAndValues) {
        Metadata metadata = meta(contentType, keysAndValues);
        metadata.addTrusted("ipedSample", "sample value");
        metadata.addTrusted(TITLE, "Sample Title");
        metadata.addTrusted(TikaCoreProperties.RESOURCE_NAME_KEY.getName(), "sample.ext");
        metadata.addTrusted(BasicProps.NAME, "sample name");
        metadata.addTrusted(UFED + "ipedSample", "sample ufed");
        return metadata;
    }

    private static String dump(Metadata metadata) {
        StringBuilder sb = new StringBuilder();
        String[] names = metadata.names();
        Arrays.sort(names);
        String noSubject = Messages.getString("MetadataUtil.NoSubject");
        for (String name : names) {
            sb.append(name).append('\n');
            // the values are not sorted, their order is part of the result
            for (String value : metadata.getValues(name)) {
                if (name.equals(ExtraProperties.MESSAGE_SUBJECT) && value.equals(noSubject)) {
                    value = NO_SUBJECT;
                }
                sb.append("    [").append(value.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")).append("]\n");
            }
        }
        return sb.toString();
    }

    private static String normalizeAndDump(Metadata metadata) {
        try {
            MetadataUtil.normalizeMetadata(metadata);
            return dump(metadata);
        } catch (RuntimeException e) {
            // the steps already executed are part of the result
            return "EXCEPTION " + e.getClass().getName() + "\n" + dump(metadata);
        }
    }

    private static void check(String name, Metadata metadata) {
        String result = normalizeAndDump(metadata);
        // an item may be processed more than once
        String again = normalizeAndDump(metadata);
        result += again.equals(result) ? "(normalized again: no changes)\n" : "(normalized again)\n" + again;
        assertEquals("Repeated case name", null, actual.put(name, result));
        if (!update) {
            assertNotNull("No expected result for the case " + name, expected.get(name));
            assertEquals("Case " + name, expected.get(name), result);
        }
    }

    @Test
    public void testNullKeyAndMissingContentType() {
        check("null key", meta(PLAIN, null, "value of the null key", TITLE, "Title"));
        // fails after the first steps, as before
        check("no content type", sample(null, "File Name", "ignored.txt", "key", " a ", "key", ""));
        check("only content type", meta(PLAIN));
    }

    @Test
    public void testKeysOfTika4() {
        check("tika 4 keys", meta("video/x-flv",
                TikaCoreProperties.RESOURCE_NAME_KEY.getName(), "video.flv",
                TikaCoreProperties.TIKA_PARSED_BY.getName(), "b.Parser",
                TikaCoreProperties.TIKA_PARSED_BY.getName(), "a.Parser",
                TikaCoreProperties.EMBEDDED_RELATIONSHIP_ID.getName(), "rel1",
                "tk:digest:SHA-256", "00ff",
                "tk:ipedtest-unknown", "unknown",
                "flv:duration", "36.9",
                "ner:PERSON", "Fulano",
                "pdf:found-non-adobe-extension-name", "ext",
                "mp4:ipedtest", "mp4 value",
                "html:ipedtest", "html value"));
        check("tika 4 audio keys", meta("audio/mpeg", "audio:ipedtest", "audio value", "xmpDM:artist", "Artist"));
        check("tika 3 keys", meta("video/x-flv",
                "resourceName", "video.flv",
                "X-TIKA:Parsed-By", "a.Parser",
                "X-TIKA:ipedtest", "kept",
                "embeddedRelationshipId", "rel1",
                "duration", "36.9",
                "NER_PERSON", "Fulano"));
        check("tika 3 and 4 keys", meta(PLAIN,
                "resourceName", "old.txt",
                TikaCoreProperties.RESOURCE_NAME_KEY.getName(), "new.txt"));
    }

    @Test
    public void testThumbnail() {
        check("thumbnail empty", meta(JPEG, THUMB, ""));
        check("thumbnail empty with other value", meta(JPEG, THUMB, "", THUMB, "AAAA"));
        check("thumbnail with empty second value", meta(JPEG, THUMB, "AAAA", THUMB, ""));
        check("thumbnail blank", meta(JPEG, THUMB, "  "));
        check("thumbnail", meta(JPEG, THUMB, "AAAA"));
        check("thumbnail empty in plain text", meta(PLAIN, THUMB, ""));
    }

    @Test
    public void testIgnoredKeysAndEmptyValues() {
        check("ignored keys", meta(JPEG,
                "File Name", "a.jpg",
                "File Modified Date", "2020-01-01",
                "File Size", "10 bytes",
                ExtraProperties.ITEM_VIRTUAL_ID, "1",
                ExtraProperties.PARENT_VIRTUAL_ID, "2",
                BasicProps.HASCHILD, "true",
                "File Name 2", "kept"));
        check("empty values", meta(PLAIN,
                "onlyEmpty", "",
                "onlyBlank", "   ",
                "emptyTwice", "", "emptyTwice", "\t",
                "someEmpty", "", "someEmpty", " b ", "someEmpty", " ", "someEmpty", "a",
                "notStripped", " a ", "notStripped", "b ",
                "single", " single "));
    }

    @Test
    public void testOutlookMsg() {
        check("msg tika 4 keys", meta(MSG,
                TITLE, "The subject",
                "subject", "The subject",
                TikaCoreProperties.CREATED.getName(), "2020-01-02T03:04:05Z",
                Message.MESSAGE_FROM.getName(), "Sender One",
                Message.MESSAGE_FROM_NAME.getName(), "sender one",
                Message.MESSAGE_FROM_EMAIL.getName(), "sender@example.com",
                Message.MESSAGE_RAW_HEADER_PREFIX + "From", "raw from",
                Message.MESSAGE_RAW_HEADER_PREFIX + "subject", "raw subject",
                Message.MESSAGE_RAW_HEADER_PREFIX + "To", "raw to",
                Message.MESSAGE_RAW_HEADER_PREFIX + "Bcc", "raw bcc",
                Message.MESSAGE_RAW_HEADER_PREFIX + "Cc", "raw cc",
                Message.MESSAGE_RAW_HEADER_PREFIX + "Date", "raw date",
                Message.MESSAGE_RAW_HEADER_PREFIX + "Received", "raw received",
                Message.MESSAGE_TO.getName(), "replaced to",
                Message.MESSAGE_TO_NAME.getName(), " Name A ",
                Message.MESSAGE_TO_NAME.getName(), "Name B",
                Message.MESSAGE_TO_NAME.getName(), "Name C",
                Message.MESSAGE_TO_DISPLAY_NAME.getName(), "name a",
                Message.MESSAGE_TO_DISPLAY_NAME.getName(), " Display B ",
                Message.MESSAGE_TO_EMAIL.getName(), "a@example.com",
                Message.MESSAGE_CC_NAME.getName(), "c@example.com",
                Message.MESSAGE_CC_EMAIL.getName(), "C@EXAMPLE.COM",
                Message.MESSAGE_CC_EMAIL.getName(), " d@example.com ",
                Message.MESSAGE_BCC_DISPLAY_NAME.getName(), "Display E",
                Message.MESSAGE_BCC_DISPLAY_NAME.getName(), "Display F",
                Message.MESSAGE_BCC_EMAIL.getName(), "e@example.com",
                Message.MESSAGE_RECIPIENT_ADDRESS.getName(), "a@example.com",
                "ipedSample", "not prefixed"));
        check("msg tika 3 keys", meta(MSG,
                "Message-From", "Sender One",
                "Message:From-Name", "Other Name",
                "Message:From-Email", "other@example.com",
                "Message:Raw-Header:From", "raw from",
                "Message:Raw-Header:Received", "raw received",
                "Message-To", "replaced to",
                "Message-Cc", "removed cc",
                "Message-Bcc", "removed bcc",
                "Message:To-Email", "b@example.com",
                "Message:To-Email", "a@example.com",
                "Message:To-Email", "b@example.com"));
        check("msg without subject and sender", meta(MSG,
                Message.MESSAGE_FROM_NAME.getName(), "Only Name",
                Message.MESSAGE_FROM_EMAIL.getName(), "only@example.com"));
        check("msg empty", meta(MSG));
        // these keys are changed only in Outlook messages
        check("not msg", meta("message/rfc822",
                TITLE, "The subject",
                "subject", "The subject",
                TikaCoreProperties.CREATED.getName(), "2020-01-02T03:04:05Z",
                Message.MESSAGE_FROM.getName(), "Sender One",
                Message.MESSAGE_FROM_NAME.getName(), "Other Name",
                Message.MESSAGE_FROM_EMAIL.getName(), "sender@example.com",
                Message.MESSAGE_RAW_HEADER_PREFIX + "From", "raw from",
                Message.MESSAGE_TO.getName(), "Name B",
                Message.MESSAGE_TO.getName(), "Name A",
                Message.MESSAGE_TO_NAME.getName(), "Name A",
                Message.MESSAGE_TO_EMAIL.getName(), "a@example.com",
                Message.MESSAGE_CC.getName(), "Name C",
                "ipedSample", "not prefixed"));
    }

    @Test
    public void testDuplicateKeys() {
        String keyword = Office.KEYWORDS.getName();
        String subject = "dc:subject";
        check("secondary key with the same values", meta("application/pdf",
                keyword, "k1", keyword, "k2", subject, "k1", subject, "k2"));
        check("secondary key with other values", meta("application/pdf",
                keyword, "k1", keyword, "k2", subject, "k1", subject, "k3"));
        check("secondary key with less values", meta("application/pdf",
                keyword, "k1", keyword, "k2", subject, "k1"));
        check("secondary key alone", meta("application/pdf", subject, "k1"));
        check("primary key alone", meta("application/pdf", keyword, "k1"));
        check("tiff pages", meta("image/tiff", TiffPageParser.propNumPages, "3", TiffPageParser.propExifPageCount, "3"));
        check("tiff exif pages", meta("image/tiff", TiffPageParser.propExifPageCount, "3"));
    }

    @Test
    public void testGps() {
        check("gps", meta(JPEG, LAT, "-15.5", LON, "-47.25", ALT, "1100"));
        check("gps with comma", meta(JPEG, LAT, "-15,5", LON, "47,25"));
        check("gps of ufed", meta(MediaTypes.UFED_MESSAGE_MIME.toString(),
                UFED + "Latitude", "10.5", UFED + "Longitude", "20.5", UFED + "Altitude", "30"));
        check("gps of ufed associated location", meta(JPEG,
                UFED + "Associated Location Latitude", "10.5", UFED + "Associated Location Longitude", "20.5"));
        check("gps precedence", meta(JPEG,
                LAT, "1.5", LON, "2.5",
                UFED + "Latitude", "3.5", UFED + "Longitude", "4.5",
                UFED + "Associated Location Latitude", "5.5", UFED + "Associated Location Longitude", "6.5"));
        check("gps mixed keys", meta(JPEG, LAT, "1.5", UFED + "Associated Location Longitude", "6.5",
                UFED + "Latitude", "3.5"));
        check("gps with many values", meta(JPEG, LAT, "1.5", LAT, "7.5", LON, "2.5", LON, "8.5"));
        check("gps added to locations", meta(JPEG, LAT, "1.5", LON, "2.5",
                ExtraProperties.LOCATIONS, "9.5;9.5", ExtraProperties.LOCATIONS, "1.5;2.5"));
        check("gps limits", meta(JPEG, LAT, "-90", LON, "180"));
        check("gps without longitude", meta(JPEG, LAT, "-15.5", ALT, "1100"));
        check("gps without latitude", meta(JPEG, UFED + "Longitude", "20.5", ALT, "1100"));
        check("gps invalid latitude", meta(JPEG, LAT, "90.5", LON, "10", ALT, "1100"));
        check("gps invalid negative latitude", meta(JPEG, LAT, "-90.5", LON, "10"));
        check("gps invalid longitude", meta(JPEG, LAT, "10", LON, "180.5"));
        check("gps invalid negative longitude", meta(JPEG, LAT, "10", LON, "-180.5"));
        check("gps NaN", meta(JPEG, LAT, "NaN", LON, "10"));
        check("gps NaN longitude", meta(JPEG, LAT, "10", LON, "NaN"));
        check("gps zero", meta(JPEG, LAT, "0.0", LON, "0", ALT, "0"));
        check("gps zero latitude", meta(JPEG, LAT, "0", LON, "10"));
        check("gps not a number", meta(JPEG, LAT, "15 deg", LON, "10", ALT, "1100"));
        check("gps of ufed invalid", meta(JPEG, UFED + "Latitude", "abc", UFED + "Longitude", "20.5",
                UFED + "Altitude", "30"));
        check("altitude without gps", meta(JPEG, ALT, "1100", UFED + "Altitude", "30"));
    }

    @Test
    public void testKeyCase() {
        // the first spelling normalized is the one kept for the other spellings, in the whole process
        check("key case first", meta(PLAIN, "IpedTest-CaseKey", "first"));
        check("key case other", meta(PLAIN, "ipedtest-casekey", "lower", "IPEDTEST-CASEKEY", "upper"));
        check("key case merged", meta(JPEG, "ipedtest-CASEKEY", "b", "ipedtest-CASEKEY", "a",
                "IpedTest-CaseKey", "first"));
        // spellings of the renamed keys are known since the start
        check("key case of renamed keys", meta(JPEG, "WIDTH", "10", "height", "20", "MAKE", "Maker", "model", "M1"));
        check("key case of renamed keys in video", meta("video/mp4", "WIDTH", "10", "height", "20",
                "GEO:ALT", "5", "COMMUNICATION:FROM", "sender"));
    }

    @Test
    public void testCommonKeys() {
        check("common keys", meta(PLAIN,
                TikaCoreProperties.CREATOR.getName(), "Creator B",
                TikaCoreProperties.CREATOR.getName(), "Creator A",
                TikaCoreProperties.CREATED.getName(), "2020-01-02T03:04:05Z",
                TikaCoreProperties.MODIFIED.getName(), "2021-01-02T03:04:05Z",
                TikaCoreProperties.COMMENTS.getName(), "A comment",
                Office.KEYWORDS.getName(), "keyword",
                TikaCoreProperties.MODIFIER.getName(), "Modifier",
                TikaCoreProperties.LANGUAGE.getName(), "pt",
                TITLE, "Title",
                TikaCoreProperties.DESCRIPTION.getName(), "Description",
                TikaCoreProperties.CREATOR_TOOL.getName(), "Tool",
                TikaCoreProperties.ALTITUDE.getName(), "10",
                LAT, "1.5", LON, "2.5",
                ExtraProperties.LOCATIONS, "3.5;4.5",
                // not common
                TikaCoreProperties.PUBLISHER.getName(), "Publisher",
                TikaCoreProperties.FORMAT.getName(), "format",
                ExtraProperties.COMMON_META_PREFIX + "ipedSample", "already common"));
        check("common key already prefixed", meta("application/pdf",
                TITLE, "Title", ExtraProperties.COMMON_META_PREFIX + TITLE, "Other Title"));
    }

    @Test
    public void testPrefixOfTheContentType() {
        for (String contentType : new String[] {
                // video
                "video/mp4", "application/vnd.rn-realmedia", "application/vnd.rn-realmedia-vbr",
                // audio
                "audio/mpeg",
                // image
                JPEG, "application/coreldraw", "application/x-vnd.corel.zcf.draw.document+zip", "image/svg+xml",
                // pdf
                "application/pdf",
                // no prefix
                "message/rfc822", "message/x-emlx", MSG, MediaTypes.UFED_EMAIL_MIME.toString(),
                MediaTypes.UFED_MESSAGE_MIME.toString(), "application/x-plist", PLAIN, "application/octet-stream",
                "application/zip", "application/x-ipedtest-unknown", "not a content type",
                // html
                "text/html", "text/html; charset=UTF-8", "application/xhtml+xml", "application/xml",
                "application/rss+xml",
                // office
                "application/x-tika-msoffice", "application/msword", "application/vnd.ms-excel",
                "application/x-tika-ooxml",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/rtf",
                "application/vnd.oasis.opendocument.text" }) {
            check("content type " + contentType, sample(contentType));
        }
        check("video by indexer content type", sample("application/octet-stream",
                StandardParser.INDEXER_CONTENT_TYPE, "video/x-msvideo"));
        check("video before audio", sample("audio/mp4", StandardParser.INDEXER_CONTENT_TYPE, "video/mp4"));
        check("image with other indexer content type", sample("image/gif",
                StandardParser.INDEXER_CONTENT_TYPE, "audio/mpeg"));
    }

    @Test
    public void testKeysNotPrefixed() {
        String[] keys = {
                // general keys
                StandardParser.INDEXER_CONTENT_TYPE, "image/x-other",
                "Content-Length", "10",
                "resourceName", "a.jpg",
                ExtraProperties.TIKA_PARSER_USED, "a.Parser",
                ExtraProperties.MESSAGE_SUBJECT, "Subject",
                ExtraProperties.URL, "http://localhost/",
                ExtraProperties.DELETED, "true",
                // kept prefixes
                "image:Already", "1",
                "IMAGE:Upper", "2",
                "video:Already", "3",
                "Audio:Already", "4",
                "pdf:Already", "5",
                "HTML:Already", "6",
                "office:Already", "7",
                UFED + "key", "8",
                ExtraProperties.COMMON_META_PREFIX + "key", "9",
                ExtraProperties.CONVERSATION_PREFIX + "key", "10",
                ExtraProperties.COMMUNICATION_PREFIX + "key", "11",
                "X-TIKA:ipedtest", "12",
                "tk:ipedtest", "13",
                CUSTOM_PREFIX + "key", "14",
                "IPEDTEST:upper", "15",
                ExtraProperties.GENERIC_META_PREFIX + "key", "16",
                ExtraProperties.P2P_META_PREFIX + "key", "17",
                "plain", "18" };
        for (String contentType : new String[] { JPEG, "video/mp4", "audio/mpeg", "application/pdf", "text/html",
                "application/msword", PLAIN }) {
            check("keys not prefixed in " + contentType, meta(contentType, keys));
        }
    }

    @Test
    public void testHtmlKeys() {
        String[] keys = {
                "3Dviewport", "a",
                "3D", "b",
                "\"quoted\"", "c",
                "\"\"", "d",
                "\"q\"", "e",
                "\"open", "f",
                "3D\"both\"", "g",
                "\"3Dinside\"", "h",
                "x3Dmiddle", "i",
                "description", "j",
                "3Ddescription", "k" };
        check("html keys", meta("text/html", keys));
        check("html keys in xml", meta("application/rss+xml", keys));
        check("html keys in other type", meta(PLAIN, keys));
    }

    /**
     * The metadata of an item is written in the head of the HTML generated for it,
     * and the HTML parser reads it back with its prefix.
     */
    @Test
    public void testHtmlMetaEchoes() {
        String html = ExtraProperties.HTML_META_PREFIX;
        String[] keys = {
                "author", "Author", html + "author", "Author",
                "keywords", "a", "keywords", "b", html + "keywords", "a", html + "keywords", "b",
                "generator", "one", html + "generator", "other",
                "revised", "a", "revised", "b", html + "revised", "b", html + "revised", "a",
                html + "onlyInThePage", "kept",
                html + TikaCoreProperties.RESOURCE_NAME_KEY.getName(), "general key",
                html + BasicProps.NAME, "basic property",
                html + ExtraProperties.DECODED_DATA, "true",
                html, "empty name" };
        check("html meta echoes", meta("text/html", keys));
        check("html meta echoes in other type", meta(PLAIN, keys));
        check("html meta echoes in image", meta(JPEG, keys));
    }

    /** The names of the meta tags of a page are case-insensitive. */
    @Test
    public void testHtmlMetaCase() {
        String html = ExtraProperties.HTML_META_PREFIX;
        String[] keys = {
                html + "Description", "a", html + "DESCRIPTION", "b", html + "description", "c",
                html + "Viewport", "d",
                html + "content-encoding", "e", html + "Content-Encoding", "f",
                html + "icbm", "g",
                html + "Content-Language", "h",
                html + "content-location", "i",
                "Generator", "j", "generator", "k",
                html + "3DQuoted", "l", html + "\"Quoted\"", "m",
                html + "lower", "n" };
        check("html meta case", meta("text/html", keys));
        check("html meta case in xhtml", meta("application/xhtml+xml", keys));
        check("html meta case in other type", meta(PLAIN, keys));
    }

    /**
     * The keys of Tika about the content of the file get the prefix of its type,
     * the ones about the parsing do not.
     */
    @Test
    public void testTikaContentKeys() {
        String tk = TikaCoreProperties.TIKA_META_PREFIX;
        String[] keys = {
                TikaCoreProperties.HAS_SIGNATURE.getName(), "true",
                tk + "signature:name", "Signer",
                tk + "num-images", "3",
                tk + "version-count", "2",
                tk + "encrypted", "false",
                tk + "page:rotation", "90",
                tk + "xml-external-reference", "ref",
                tk + "detected-encoding", "UTF-8",
                tk + "decoded-charset", "UTF-8",
                tk + "encoding-detector", "Detector",
                tk + "ipedtest-parsing", "about the parsing",
                TikaCoreProperties.ENCODING_DETECTION_TRACE.getName(), "ignored" };
        for (String contentType : new String[] { "application/pdf", JPEG, "text/html", "application/msword", "video/mp4",
                "audio/mpeg", PLAIN }) {
            check("tika content keys in " + contentType, meta(contentType, keys));
        }
    }

    /** Tags about the temporary file read by the image parser, not about the item. */
    @Test
    public void testIgnoredImageFileTags() {
        String unknown = ImageMetadataExtractor.UNKNOWN_IMG_NS;
        String[] keys = {
                "File Name", "tmp.jpg", "File Size", "10 bytes", "File Modified Date", "today",
                unknown + "File Name", "tmp.jpg", unknown + "File Size", "10 bytes", unknown + "File Modified Date", "today",
                unknown + "Other Tag", "kept" };
        check("ignored image file tags", meta(JPEG, keys));
        check("ignored image file tags in other type", meta(PLAIN, keys));
    }

    @Test
    public void testBasicProperties() {
        String[] keys = {
                BasicProps.NAME, "b", BasicProps.NAME, "a",
                BasicProps.LENGTH, "10",
                BasicProps.TYPE, "type",
                BasicProps.CREATED, "2020-01-02",
                BasicProps.CONTENTTYPE, "text/x-other",
                BasicProps.HASCHILD, "ignored",
                ExtraProperties.GENERIC_META_PREFIX + BasicProps.NAME, "c",
                "Name", "other case",
                "notBasic", "value" };
        check("basic properties", meta(PLAIN, keys));
        check("basic properties in message", meta("message/rfc822", keys));
        check("basic properties in image", meta(JPEG, keys));
    }

    @Test
    public void testDuplicateValues() {
        check("duplicate values", meta(PLAIN,
                "duplicated", "b", "duplicated", "a", "duplicated", "b", "duplicated", "a",
                "allEqual", "x", "allEqual", "x",
                "notDuplicated", "c", "notDuplicated", "a", "notDuplicated", "b",
                "caseAndSpaces", "A", "caseAndSpaces", "a", "caseAndSpaces", " a", "caseAndSpaces", "a ",
                "numbers", "10", "numbers", "9", "numbers", "10",
                "single", "value"));
        check("duplicate values of merged keys", meta(JPEG,
                "Width", "100", TIFF.IMAGE_WIDTH.getName(), "100",
                ExtraProperties.LOCATIONS, "1.5;2.5", LAT, "1.5", LON, "2.5"));
    }

    @Test
    public void testRenamedKeys() {
        String[] tiff = {
                TIFF.EQUIPMENT_MAKE.getName(), "Maker",
                TIFF.EQUIPMENT_MODEL.getName(), "Model 1",
                TIFF.IMAGE_WIDTH.getName(), "800",
                TIFF.IMAGE_LENGTH.getName(), "600",
                TIFF.ORIENTATION.getName(), "1" };
        check("renamed keys of image", meta(JPEG, tiff));
        check("renamed keys of video", meta("video/mp4", tiff));
        check("renamed keys of audio", meta("audio/mpeg", tiff));
        check("renamed keys of pdf", meta("application/pdf", tiff));
        check("renamed keys already prefixed", meta(PLAIN,
                "image:tiff:Make", "Maker", "image:tiff:ImageWidth", "800", "video:tiff:ImageLength", "600",
                "video:tiff:ImageWidth", "800", "video:tiff:Make", "not renamed"));
        check("renamed keys of message", meta("message/rfc822",
                Message.MESSAGE_FROM.getName(), "Sender",
                Message.MESSAGE_TO.getName(), "Name B", Message.MESSAGE_TO.getName(), "Name A",
                Message.MESSAGE_CC.getName(), "Name C",
                UFED + "Altitude", "30"));
        check("renamed keys of message with the new keys", meta("message/rfc822",
                "Message-From", "Sender", ExtraProperties.COMMUNICATION_FROM, "Other Sender",
                "Message-To", "Name B", "Message-To", "Name A", ExtraProperties.COMMUNICATION_TO, "Name C"));
        check("renamed altitude of ufed", meta(JPEG, UFED + "Altitude", "30", ALT, "1100", LAT, "1.5", LON, "2.5"));
    }

    @Test
    public void testRenamedOrRemovedKeys() {
        check("renamed image dimensions", meta(JPEG, "Image Width", "800 pixels", "Image Height", "600 pixels"));
        check("removed image dimensions", meta(JPEG,
                "Image Width", "801 pixels", "Image Height", "601 pixels",
                TIFF.IMAGE_WIDTH.getName(), "800", "Height", "600"));
        check("image dimensions with many values", meta(JPEG,
                "Image Width", "802", "Image Width", "801", "Image Height", "601", "Image Height", "601"));
        check("image dimensions in video", meta("video/mp4", "Image Width", "800 pixels", "Image Height", "600"));
    }

    @Test
    public void testSingleValueKeys() {
        check("single value keys of image", meta(JPEG,
                "Make", "Maker Z", TIFF.EQUIPMENT_MAKE.getName(), "Maker A",
                "Model", "Model B", "Model", "Model A", "Model", "Model C",
                "Width", "900", TIFF.IMAGE_WIDTH.getName(), "800", "Image Width", "700",
                TIFF.IMAGE_LENGTH.getName(), "600", TIFF.IMAGE_LENGTH.getName(), "500",
                "Other", "b", "Other", "a"));
        check("single value keys of video", meta("video/mp4",
                "Make", "Maker Z", TIFF.EQUIPMENT_MAKE.getName(), "Maker A",
                "Width", "900", TIFF.IMAGE_WIDTH.getName(), "800",
                TIFF.IMAGE_LENGTH.getName(), "600", TIFF.IMAGE_LENGTH.getName(), "500"));
    }

    @Test
    public void testImageDimensions() {
        check("image dimensions in pixels", meta(JPEG, "Width", "1920 pixels", "Height", "1080 PIXELS"));
        check("image dimensions without number", meta(JPEG, "Width", "pixels", "Height", " pixels"));
        check("image dimensions in pixels with text", meta(JPEG, "Width", "1920pixels wide", "Height", " 1080  Pixels "));
        check("image dimensions without unit", meta(JPEG, "Width", "1920", "Height", "1080 px"));
        check("image dimensions in pixels with many values", meta(JPEG,
                TIFF.IMAGE_WIDTH.getName(), "1920 pixels", TIFF.IMAGE_WIDTH.getName(), "1280 pixels",
                "Image Height", "1080 pixels"));
        check("video dimensions in pixels", meta("video/mp4", "Width", "1920 pixels", "Height", "1080 pixels"));
        check("image dimensions in pixels in other type", meta(PLAIN, "image:Width", "1920 pixels"));
    }

    @Test
    public void testAllSteps() {
        check("all steps", sample(JPEG,
                null, "null key",
                "File Name", "ignored.jpg",
                THUMB, "",
                "empty", "",
                TikaCoreProperties.TIKA_PARSED_BY.getName(), "b.Parser",
                TikaCoreProperties.TIKA_PARSED_BY.getName(), "a.Parser",
                Office.KEYWORDS.getName(), "k1", "dc:subject", "k1",
                LAT, "-15,5", LON, "-47,25", ALT, "1100",
                "MAKE", "Maker", TIFF.EQUIPMENT_MODEL.getName(), "Model 1",
                TIFF.IMAGE_WIDTH.getName(), "1920 pixels", "Image Width", "1921 pixels",
                "Image Height", "1080 pixels",
                "Exif Tag", "b", "Exif Tag", "a", "Exif Tag", "b",
                CUSTOM_PREFIX + "key", "custom"));
    }

}
