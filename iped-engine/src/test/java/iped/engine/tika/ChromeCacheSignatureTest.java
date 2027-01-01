package iped.engine.tika;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MimeTypeException;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.mime.MimeTypesFactory;
import org.apache.tika.parser.ParseContext;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The HTTP response info of the Chrome cache, exported by UFED with the name of
 * the cached resource, must not be detected as an image or video by its
 * extension, while the real ones must keep their types.
 */
public class ChromeCacheSignatureTest {

    private static final String HTTP_INFO = "application/x-chrome-cache-http-info";

    private static MimeTypes types;

    @BeforeClass
    public static void loadSignatures() throws IOException, MimeTypeException {
        types = MimeTypesFactory.create(MimeTypes.class.getResource("tika-mimetypes.xml"),
                Paths.get("../iped-app/resources/config/conf/CustomSignatures.xml").toUri().toURL());
    }

    /** the base type of the detected type, as SignatureTask keeps it */
    private static String detect(byte[] content, String name) throws IOException {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        try (TikaInputStream tis = TikaInputStream.get(content)) {
            return types.detect(tis, metadata, new ParseContext()).getBaseType().toString();
        }
    }

    /**
     * A synthetic response info, as written by HttpResponseInfo of Chromium: payload
     * size, flags, extra flags (if bit 31 of the flags is set), request and response
     * times, original response time (if bit 2 of the extra flags is set), and the
     * headers.
     */
    private static byte[] httpInfo(String statusLine, int flags, int extraFlags) {
        byte[] headers = (statusLine + "\0content-type:image/webp\0content-length:1000\0\0").getBytes(StandardCharsets.ISO_8859_1);
        ByteBuffer buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(buf.capacity() - 4).putInt(flags);
        boolean hasExtraFlags = flags < 0;
        if (hasExtraFlags) {
            buf.putInt(extraFlags);
        }
        buf.putLong(1).putLong(2);
        if (hasExtraFlags && (extraFlags & 4) != 0) {
            buf.putLong(3);
        }
        buf.putInt(headers.length).put(headers);
        return buf.array();
    }

    private static void assertHttpInfo(String statusLine, int flags, int extraFlags) throws IOException {
        for (String name : new String[] { "image.webp", "image.jpg", "p.gif", "video.mp4", "page.html", "noext" }) {
            assertEquals(name, HTTP_INFO, detect(httpInfo(statusLine, flags, extraFlags), name));
        }
    }

    @Test
    public void testHttpInfo() throws IOException {
        // flags change with the response
        for (int flags : new int[] { 0x8A476503, 0x8A476D03, 0xAA476503 }) {
            // 4: entry of Chrome 127 or older, updated by a newer version, 7: with a shared
            // dictionary, 0x26: requested without credentials (Chrome 160)
            for (int extraFlags : new int[] { 4, 6, 7, 0x26 }) {
                assertHttpInfo("HTTP/1.1 200", flags, extraFlags);
            }
        }
        // some servers answer like this
        assertHttpInfo("HTTP/2.0 200", 0x8A476503, 6);
    }

    @Test
    public void testHttpInfoOfOlderVersions() throws IOException {
        // Chrome 128 to 131: headers at offset 32
        assertHttpInfo("HTTP/1.1 200", 0x8A476503, 2);
        // before Chrome 128: headers at offset 28
        assertHttpInfo("HTTP/1.1 200", 0x0A476503, 0);
    }

    @Test
    public void testRealFiles() throws IOException {
        byte[] webp = new byte[64];
        System.arraycopy("RIFF8\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1), 0, webp, 0, 16);
        assertEquals("image/webp", detect(webp, "image.webp"));

        byte[] jpeg = new byte[64];
        jpeg[0] = (byte) 0xFF;
        jpeg[1] = (byte) 0xD8;
        jpeg[2] = (byte) 0xFF;
        jpeg[3] = (byte) 0xE0;
        assertEquals("image/jpeg", detect(jpeg, "image.jpg"));

        // comment segment with 0x03 at offset 4 and "HTTP/" where the headers of the cache can start
        jpeg[3] = (byte) 0xFE;
        jpeg[4] = 0x03;
        for (int offset : new int[] { 28, 32, 40 }) {
            byte[] comment = jpeg.clone();
            System.arraycopy("HTTP/1.1".getBytes(StandardCharsets.ISO_8859_1), 0, comment, offset, 8);
            assertEquals("offset " + offset, "image/jpeg", detect(comment, "image.jpg"));
        }

        // "HTTP/" at offset 28
        byte[] request = "GET /images/logo/header.png HTTP/1.1\r\nHost: example.com\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
        assertEquals("text/plain", detect(request, "request.txt"));
    }
}
