package iped.engine.task.video;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import org.junit.Assume;
import org.junit.Test;

public class HeaderRepairTest {

    private static final String VIDEO = "c0ef19bc4d5bcf11a8fd00805f5c442b";
    private static final String AUDIO = "409e69f84d5bcf11a8fd00805f5c442b";

    private static FFmpegLibs.Reader reader(byte[] bytes) {
        return new FFmpegLibs.Reader() {

            @Override
            public long size() {
                return bytes.length;
            }

            @Override
            public int read(long position, byte[] buffer, int length) {
                if (position >= bytes.length) {
                    return -1;
                }
                // In small parts, as a stream may give them
                int n = (int) Math.min(Math.min(length, 1000), bytes.length - position);
                System.arraycopy(bytes, (int) position, buffer, 0, n);
                return n;
            }
        };
    }

    private static FFmpegLibs.Reader repair(FFmpegLibs.Reader reader) {
        return HeaderRepair.repair(reader, FFmpegLibs.deadline(60000));
    }

    private static byte[] readAll(FFmpegLibs.Reader reader) throws IOException {
        byte[] all = new byte[(int) reader.size()];
        byte[] buffer = new byte[777];
        int total = 0;
        int n;
        while ((n = reader.read(total, buffer, buffer.length)) > 0) {
            System.arraycopy(buffer, 0, all, total, n);
            total += n;
        }
        assertEquals(all.length, total);
        return all;
    }

    /**
     * A video of 8 seconds with a track of sound, whose movie box is before its
     * data.
     */
    private static byte[] getMovie() throws IOException {
        try (InputStream in = HeaderRepairTest.class.getResourceAsStream("/video/colors_tones.mp4")) {
            return in.readAllBytes();
        }
    }

    private static int indexOf(byte[] bytes, String type, int from) {
        byte[] wanted = type.getBytes(StandardCharsets.US_ASCII);
        for (int i = from; i + wanted.length <= bytes.length; i++) {
            if (Arrays.equals(bytes, i, i + wanted.length, wanted, 0, wanted.length)) {
                return i;
            }
        }
        throw new AssertionError(type + " not found");
    }

    private static int countFrames(byte[] bytes) throws IOException {
        Assume.assumeTrue("FFmpeg libraries not available", FFmpegLibs.isAvailable());
        int[] frames = { 0 };
        try (FFmpegVideo video = FFmpegVideo.open(reader(bytes), "video.mp4", 15000)) {
            if (video == null) {
                return -1;
            }
            video.extract(4, 32, 24, 45000, 1, (w, h, rows) -> frames[0]++);
        }
        return frames[0];
    }

    /**
     * The whole file is refused because of the table of its sound.
     */
    @Test
    public void testDamagedSoundTrack() throws IOException {
        byte[] bytes = getMovie();
        assertEquals(4, countFrames(bytes));
        int sound = indexOf(bytes, "smhd", 0);
        // The number of entries of its box of descriptions
        bytes[indexOf(bytes, "stsd", sound) + 8] = 0x40;
        byte[] damaged = bytes.clone();

        FFmpegLibs.Reader repaired = repair(reader(bytes));
        assertNotNull(repaired);
        byte[] seen = readAll(repaired);
        // Nothing is written
        assertArrayEquals(damaged, bytes);
        int first = indexOf(bytes, "trak", 0);
        int second = indexOf(bytes, "trak", first + 4);
        assertEquals("trak", new String(seen, first, 4, StandardCharsets.US_ASCII));
        assertEquals("free", new String(seen, second, 4, StandardCharsets.US_ASCII));
        int changed = 0;
        for (int i = 0; i < bytes.length; i++) {
            changed += seen[i] == bytes[i] ? 0 : 1;
        }
        assertTrue("changed " + changed, changed <= 8);
        assertEquals(4, countFrames(bytes));
    }

    /**
     * Some bytes of the data were lost: what follows them is not where its size
     * tells.
     */
    @Test
    public void testLostMovieBox() throws IOException {
        byte[] bytes = getMovie();
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        int start = indexOf(bytes, "moov", 0) - 4;
        int length = buffer.getInt(start);
        // The movie box goes to the end: the data are that much before
        for (int table = indexOf(bytes, "stco", 0), i = 0; i < 2; i++) {
            int count = buffer.getInt(table + 8);
            for (int k = 0; k < count; k++) {
                int at = table + 12 + 4 * k;
                buffer.putInt(at, buffer.getInt(at) - length);
            }
            if (i == 0) {
                table = indexOf(bytes, "stco", table + 4);
            }
        }
        ByteArrayOutputStream moved = new ByteArrayOutputStream();
        moved.write(bytes, 0, start);
        moved.write(bytes, start + length, bytes.length - start - length);
        moved.write(bytes, start, length);
        byte[] file = moved.toByteArray();
        assertEquals(4, countFrames(file));

        int data = indexOf(file, "mdat", 0) - 4;
        ByteBuffer.wrap(file).putInt(data, ByteBuffer.wrap(file).getInt(data) + 500);
        FFmpegLibs.Reader repaired = repair(reader(file));
        assertNotNull(repaired);
        assertEquals(file.length - length - data, ByteBuffer.wrap(readAll(repaired)).getInt(data));
        assertEquals(4, countFrames(file));
    }

    private static byte[] hex(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    private static void put(ByteArrayOutputStream out, String type, int content, String start) {
        out.writeBytes(hex(type));
        out.writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(24 + content).array());
        out.writeBytes(Arrays.copyOf(hex(start), content));
    }

    /**
     * The header of an ASF file with a stream of sound and another of video, and
     * the start of its data.
     */
    private static byte[] getAsf() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put(out, "3026b2758e66cf11a6d900aa0062ce6c", 6, "");
        put(out, "a1dcab8c47a9cf118ee400c00c205365", 80, "");
        put(out, "9107dcb7b7a9cf118ee600c00c205365", 72, AUDIO);
        put(out, "4052d1861d31d011a3a400a0c90348f6", 50, "");
        put(out, "9107dcb7b7a9cf118ee600c00c205365", 105, VIDEO);
        put(out, "3626b2758e66cf11a6d900aa0062ce6c", 2000, "");
        return out.toByteArray();
    }

    private static void checkAsf(byte[] damaged) throws IOException {
        FFmpegLibs.Reader repaired = repair(reader(damaged));
        assertNotNull(repaired);
        assertArrayEquals(getAsf(), readAll(repaired));
    }

    @Test
    public void testAsf() throws IOException {
        int file = 30;
        int sound = file + 104;
        int codecs = sound + 96;
        int video = codecs + 74;
        // Nothing to repair
        assertNull(repair(reader(getAsf())));

        // The type of a stream
        byte[] bytes = getAsf();
        bytes[video + 24] ^= 0x10;
        bytes[video + 39] = 0;
        checkAsf(bytes);

        // The type of an object, and that of the file
        bytes = getAsf();
        bytes[sound + 5] = 0x77;
        bytes[0] = 0;
        checkAsf(bytes);

        // The size of an object: it ends where the next one starts
        bytes = getAsf();
        bytes[sound + 22] = 0x40;
        checkAsf(bytes);

        // Two of these types differ by a byte, which is the one that changed: it is
        // not taken for the other
        bytes = getAsf();
        bytes[video + 129] = 0;
        assertNull(repair(reader(bytes)));
    }

    @Test
    public void testOtherFiles() throws IOException {
        assertNull(repair(reader(new byte[0])));
        assertNull(repair(reader(new byte[100])));
        assertNull(repair(reader("not a video, just some text".getBytes(StandardCharsets.US_ASCII))));
        // Cut before its movie box
        byte[] bytes = getMovie();
        assertNull(repair(reader(Arrays.copyOf(bytes, 30))));
        // A box of an impossible size, and one that fills the file
        byte[] box = { 0, 0, 0, 1, 'm', 'd', 'a', 't', -1, -1, -1, -1, -1, -1, -1, -1, 0, 0, 0, 0 };
        assertNull(repair(reader(box)));
        byte[] toEnd = { 0, 0, 0, 0, 'm', 'd', 'a', 't', 1, 2, 3, 4 };
        assertNull(repair(reader(toEnd)));
    }

    /**
     * Files made to take memory or time: a movie box with millions of boxes, and an
     * object whose size overflows.
     */
    @Test
    public void testMadeOnPurpose() {
        ByteBuffer movie = ByteBuffer.allocate(8 << 20);
        movie.putInt(movie.capacity()).put("moov".getBytes(StandardCharsets.US_ASCII));
        while (movie.remaining() >= 8) {
            movie.putInt(8).put("udta".getBytes(StandardCharsets.US_ASCII));
        }
        assertNull(repair(reader(movie.array())));

        byte[] bytes = getAsf();
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putLong(134 + 16, Long.MAX_VALUE);
        assertNotNull(repair(reader(bytes)));
        // Without time nothing is done
        assertNull(HeaderRepair.repair(reader(bytes), System.nanoTime() - 1));
    }
}
