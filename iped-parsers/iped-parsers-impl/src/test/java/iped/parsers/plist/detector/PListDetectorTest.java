package iped.parsers.plist.detector;

import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;

import org.apache.tika.detect.apple.BPListDetector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.junit.Test;

import com.dd.plist.BinaryPropertyListWriter;
import com.dd.plist.NSArray;
import com.dd.plist.NSDictionary;
import com.dd.plist.NSObject;
import com.dd.plist.NSString;

public class PListDetectorTest {

    private static MediaType detect(byte[] bytes, String name) throws Exception {
        Metadata metadata = new Metadata();
        if (name != null) {
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        }
        try (TikaInputStream tis = TikaInputStream.get(bytes)) {
            return new PListDetector().detect(tis, metadata, new ParseContext());
        }
    }

    private static MediaType detect(NSObject root, String name) throws Exception {
        return detect(BinaryPropertyListWriter.writeToArray(root), name);
    }

    private static NSDictionary dict(String... keys) {
        NSDictionary dict = new NSDictionary();
        for (String key : keys) {
            dict.put(key, "value");
        }
        return dict;
    }

    @Test
    public void testNotAPList() throws Exception {
        assertEquals(MediaType.OCTET_STREAM, detect("<?xml version=\"1.0\"?>".getBytes(StandardCharsets.US_ASCII), null));
        assertEquals(MediaType.OCTET_STREAM, detect("bpl".getBytes(StandardCharsets.US_ASCII), null));
        assertEquals(MediaType.OCTET_STREAM, detect(new byte[0], null));
        assertEquals(MediaType.OCTET_STREAM, new PListDetector().detect(null, new Metadata(), new ParseContext()));
    }

    @Test
    public void testGenericPList() throws Exception {
        assertEquals(BPListDetector.BPLIST, detect(dict("someKey"), "file.plist"));
        assertEquals(BPListDetector.BPLIST, detect(new NSArray(new NSString("a")), "file.plist"));
    }

    @Test
    public void testTypesOfTika() throws Exception {
        // the same answers of the detector of Tika for the roots it knows
        for (NSDictionary root : new NSDictionary[] { dict("$archiver", "$objects", "$top", "$version"),
                dict("nextBookmarkId", "bookmarks"), dict("WebBookmarkType"), dict("someKey") }) {
            byte[] bytes = BinaryPropertyListWriter.writeToArray(root);
            MediaType expected;
            try (TikaInputStream tis = TikaInputStream.get(bytes)) {
                expected = new BPListDetector().detect(tis, new Metadata(), new ParseContext());
            }
            if (!BPListDetector.BPLIST.equals(expected)) {
                assertEquals(expected, detect(bytes, "file.plist"));
            }
        }
    }

    @Test
    public void testWhatsAppUser() throws Exception {
        assertEquals(PListDetector.WA_USER_PLIST, detect(dict("OwnJabberID", "FullUserName"), "file.plist"));
        assertEquals(PListDetector.WA_USER_PLIST, detect(dict("LastOwnJabberID", "OwnPhoneNumber"), "file.plist"));
        assertEquals(BPListDetector.BPLIST, detect(dict("OwnJabberID"), "file.plist"));
    }

    @Test
    public void testThreemaUser() throws Exception {
        assertEquals(PListDetector.THREEMA_USER_PLIST, detect(dict("Threema device ID"), "file.plist"));
    }

    @Test
    public void testCaar() throws Exception {
        assertEquals(PListDetector.CAAR_PLIST, detect(dict("someKey"), "file.caar"));
    }

    @Test
    public void testNSKeyedArchiver() throws Exception {
        NSDictionary root = dict("someKey");
        root.put("$archiver", "NSKeyedArchiver");
        assertEquals(PListDetector.NSKEYEDARCHIVER_PLIST, detect(root, "file.plist"));
        // the extension is checked first
        assertEquals(PListDetector.CAAR_PLIST, detect(root, "file.caar"));
    }

}
