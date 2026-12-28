package iped.parsers.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.junit.Test;

import com.sun.management.ThreadMXBean;

import iped.utils.SimpleInputStreamFactory;

public class MP4DetectorTest {

    /** An "ftyp" box that declares ftypSize bytes, followed by a movie with one track of the given type. */
    private static byte[] mp4(int ftypSize, String handler) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(ftypSize);
        out.writeBytes("ftypmp42");
        out.writeInt(0);
        out.writeBytes("mp42isom");
        int hdlr = 8 + 4 + 4 + 4 + 12 + 1;
        out.writeInt(hdlr + 24);
        out.writeBytes("moov");
        out.writeInt(hdlr + 16);
        out.writeBytes("trak");
        out.writeInt(hdlr + 8);
        out.writeBytes("mdia");
        out.writeInt(hdlr);
        out.writeBytes("hdlr");
        out.writeInt(0);
        out.writeInt(0);
        out.write(handler.getBytes(StandardCharsets.ISO_8859_1));
        out.write(new byte[13]);
        out.write(new byte[1 << 18]);
        return bytes.toByteArray();
    }

    private static MediaType detect(byte[] data) throws IOException {
        try (TikaInputStream tis = TikaInputStream.get(new ByteArrayInputStream(data))) {
            tis.setOpenContainer(new SimpleInputStreamFactory() {
                @Override
                public InputStream getInputStream() {
                    return new ByteArrayInputStream(data);
                }
            });
            return new MP4Detector().detect(tis, new Metadata(), new ParseContext());
        }
    }

    @Test
    public void typeComesFromTheTracks() throws IOException {
        assertEquals(MediaType.video("mp4"), detect(mp4(24, "vide")));
        assertEquals(MediaType.audio("mp4"), detect(mp4(24, "soun")));
        assertEquals(MediaType.application("mp4"), detect(mp4(24, "text")));
    }

    @Test
    public void oversizedFileTypeBoxIsNotRead() throws IOException {
        // with a video track found by the search used for corrupted files
        assertEquals(MediaType.video("mp4"), detect(mp4(100_000, "vide")));
        assertEquals(MediaType.application("mp4"), detect(mp4(100_000, "soun")));
        assertEquals(MediaType.application("mp4"), detect(mp4(Integer.MAX_VALUE, "soun")));
        assertEquals(MediaType.application("mp4"), detect(mp4(-1, "soun")));
    }

    @Test
    public void oversizedFileTypeBoxTakesLittleMemory() throws IOException {
        byte[] data = Arrays.copyOf(mp4(1 << 24, "soun"), 1 << 24);
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        detect(mp4(24, "soun")); // loads the classes
        long before = threads.getCurrentThreadAllocatedBytes();
        assertEquals(MediaType.application("mp4"), detect(data));
        long allocated = threads.getCurrentThreadAllocatedBytes() - before;
        assertTrue(allocated + " bytes allocated", allocated < 100L << 20);
    }
}
