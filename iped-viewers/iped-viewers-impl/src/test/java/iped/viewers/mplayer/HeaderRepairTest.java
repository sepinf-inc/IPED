package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import org.junit.Test;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;

public class HeaderRepairTest {

    private static final String VIDEO = "c0ef19bc4d5bcf11a8fd00805f5c442b";
    private static final String AUDIO = "409e69f84d5bcf11a8fd00805f5c442b";

    private static IStreamSource source(byte[] bytes) {
        return new IStreamSource() {
            @Override
            public SeekableInputStream getSeekableInputStream() throws IOException {
                throw new AssertionError("Must be read directly");
            }

            @Override
            public SeekableInputStream getDirectInputStream() throws IOException {
                return new BytesStream(bytes) {
                    @Override
                    public int read(byte[] b, int off, int len) throws IOException {
                        // In small parts, as a stream may give them
                        return super.read(b, off, Math.min(len, 1000));
                    }

                    @Override
                    public long approach(long position) {
                        return position / 2;
                    }
                };
            }

            @Override
            public SeekableByteChannel getSeekableByteChannel() throws IOException {
                throw new IOException("Not read in these tests");
            }

            @Override
            public File getTempFile() throws IOException {
                throw new IOException("No temporary files");
            }
        };
    }

    private static HeaderRepair.RepairedSource repair(byte[] bytes) {
        return HeaderRepair.repair(source(bytes), new BytesStream(bytes), () -> false);
    }

    private static byte[] readAll(IStreamSource source) throws IOException {
        try (SeekableInputStream in = source.getDirectInputStream()) {
            byte[] all = new byte[(int) in.size()];
            int total = 0;
            int n;
            while (total < all.length && (n = in.read(all, total, Math.min(777, all.length - total))) > 0) {
                total += n;
            }
            assertEquals(all.length, total);
            assertEquals(-1, in.read());
            // Told by the stream of the item, which may be a compressed file
            assertEquals(50, in.approach(100));
            // The same from other positions
            for (int from : new int[] { 0, 5, all.length / 2, all.length - 3 }) {
                in.seek(from);
                assertEquals(all[from] & 0xFF, in.read());
                assertEquals(from + 1, in.position());
            }
            return all;
        }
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

    /**
     * The whole file is refused because of the table of its sound.
     */
    @Test
    public void testDamagedSoundTrack() throws IOException {
        byte[] bytes = getMovie();
        int sound = indexOf(bytes, "smhd", 0);
        // The number of entries of its box of descriptions
        bytes[indexOf(bytes, "stsd", sound) + 8] = 0x40;
        byte[] damaged = bytes.clone();

        HeaderRepair.RepairedSource repaired = repair(bytes);
        assertNotNull(repaired);
        assertTrue(repaired.isSoundHidden());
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

        // The kind of the track is damaged too, or it is not one of sound
        int handler = indexOf(bytes, "soun", 0);
        bytes[handler] = 0;
        assertTrue(repair(bytes).isSoundHidden());
        bytes[sound] = 0;
        assertFalse(repair(bytes).isSoundHidden());
        System.arraycopy("tmcd".getBytes(StandardCharsets.US_ASCII), 0, bytes, handler, 4);
        assertFalse(repair(bytes).isSoundHidden());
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

        int data = indexOf(file, "mdat", 0) - 4;
        ByteBuffer.wrap(file).putInt(data, ByteBuffer.wrap(file).getInt(data) + 500);
        IStreamSource repaired = repair(file);
        assertNotNull(repaired);
        assertEquals(file.length - length - data, ByteBuffer.wrap(readAll(repaired)).getInt(data));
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
        return getAsf(true);
    }

    static byte[] getAsf(boolean video) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put(out, "3026b2758e66cf11a6d900aa0062ce6c", 6, "");
        put(out, "a1dcab8c47a9cf118ee400c00c205365", 80, "");
        put(out, "9107dcb7b7a9cf118ee600c00c205365", 72, AUDIO);
        put(out, "4052d1861d31d011a3a400a0c90348f6", 50, "");
        if (video) {
            put(out, "9107dcb7b7a9cf118ee600c00c205365", 105, VIDEO);
        }
        put(out, "3626b2758e66cf11a6d900aa0062ce6c", 2000, "");
        return out.toByteArray();
    }

    private static void checkAsf(byte[] damaged) throws IOException {
        HeaderRepair.RepairedSource repaired = repair(damaged);
        assertNotNull(repaired);
        assertArrayEquals(getAsf(), readAll(repaired));
        assertFalse(repaired.isSoundHidden());
    }

    @Test
    public void testAsf() throws IOException {
        int file = 30;
        int sound = file + 104;
        int codecs = sound + 96;
        int video = codecs + 74;
        // Nothing to repair
        assertNull(repair(getAsf()));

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

        // The type of a stream can't be known anymore: just the video is seen
        bytes = getAsf();
        Arrays.fill(bytes, sound + 24, sound + 34, (byte) 0);
        assertTrue(repair(bytes).isSoundHidden());

        // Two of these types differ by a byte, which is the one that changed: it is
        // not taken for the other
        bytes = getAsf();
        bytes[video + 129] = 0;
        assertNull(repair(bytes));

        // With just sound, as WMA files
        assertNull(repair(getAsf(false)));
        for (int damaged : new int[] { 0, file + 3, sound + 5, sound + 30 }) {
            bytes = getAsf(false);
            bytes[damaged] ^= 0x55;
            HeaderRepair.RepairedSource repaired = repair(bytes);
            assertNotNull(repaired);
            assertArrayEquals(getAsf(false), readAll(repaired));
            assertFalse(repaired.isSoundHidden());
        }
        // With nothing that is known
        bytes = getAsf(false);
        Arrays.fill(bytes, sound + 24, sound + 40, (byte) 1);
        assertNull(repair(bytes));
    }

    @Test
    public void testOtherFiles() throws IOException {
        assertNull(repair(new byte[0]));
        assertNull(repair(new byte[100]));
        assertNull(repair("not a video, just some text".getBytes(StandardCharsets.US_ASCII)));
        // Cut before its movie box
        byte[] bytes = getMovie();
        assertNull(repair(Arrays.copyOf(bytes, 30)));
        // A box of an impossible size, and one that fills the file
        byte[] box = { 0, 0, 0, 1, 'm', 'd', 'a', 't', -1, -1, -1, -1, -1, -1, -1, -1, 0, 0, 0, 0 };
        assertNull(repair(box));
        byte[] toEnd = { 0, 0, 0, 0, 'm', 'd', 'a', 't', 1, 2, 3, 4 };
        assertNull(repair(toEnd));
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
        assertNull(repair(movie.array()));

        byte[] bytes = getAsf();
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putLong(134 + 16, Long.MAX_VALUE);
        assertNotNull(repair(bytes));
        // Without time nothing is done
        assertNull(HeaderRepair.repair(source(bytes), new BytesStream(bytes), () -> true));
    }
}
