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

    /** a synthetic response info: payload size, flags, times, and the headers */
    private static byte[] httpInfo(int flags) {
        byte[] headers = "HTTP/1.1 200\0content-type:image/webp\0content-length:1000\0\0".getBytes(StandardCharsets.ISO_8859_1);
        ByteBuffer buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(buf.capacity() - 4).putInt(flags).putInt(6);
        buf.putLong(1).putLong(2).putLong(3);
        buf.putInt(headers.length).put(headers);
        return buf.array();
    }

    @Test
    public void testHttpInfo() throws IOException {
        // flags change with the response
        for (int flags : new int[] { 0x8A476503, 0x8A476D03, 0xAA476503 }) {
            for (String name : new String[] { "image.webp", "image.jpg", "p.gif", "video.mp4", "page.html", "noext" }) {
                assertEquals(name, HTTP_INFO, detect(httpInfo(flags), name));
            }
        }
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
    }
}
