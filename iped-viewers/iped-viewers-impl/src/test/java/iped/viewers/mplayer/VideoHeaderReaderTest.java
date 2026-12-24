package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;

import org.junit.Test;

/**
 * Tests with the headers of real videos, in small files made here.
 */
public class VideoHeaderReaderTest {

    // avcC of a camera that uses all the values from 0 to 255
    private static final byte[] AVC = hex(
            "01640029ffe1001427640029ac1b2b01e0089f97016e02020204000001000828de010e2c000000");

    // Sequences of H.264: of an Ambarella processor, which declares that a frame
    // must be held, of a camera that declares nothing, and of an encoder that
    // declares two
    private static final byte[] AMBARELLA = hex("274d00289a6280a00b76022000007d20003a981d0c002dc8000337ff77971a18005b9000"
            + "066ffeef2e1f088451e00000");
    private static final byte[] CANON = hex("27640029ac1b2b01e0089f97016e020202040000");
    private static final byte[] TWO = hex("6764001eacd940a02ff9701100001c5800069e560f162d96");

    private static final byte[] MATROSKA_START = hex("1a45dfa3010000000000001f4286810142f7810142f2810442f381084282847765626d");

    private static byte[] hex(String text) {
        return HexFormat.of().parseHex(text);
    }

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static byte[] number(long value, int bytes) {
        byte[] result = new byte[bytes];
        for (int i = 0; i < bytes; i++) {
            result[i] = (byte) (value >> 8 * (bytes - 1 - i));
        }
        return result;
    }

    private static byte[] box(String type, byte[]... content) {
        byte[] data = join(content);
        return join(number(8 + data.length, 4), type.getBytes(StandardCharsets.ISO_8859_1), data);
    }

    /**
     * @param handler
     *            "vide" or "soun".
     * @param boxes
     *            those of the sample description.
     */
    private static byte[] track(String handler, byte[]... boxes) {
        return track(handler, box("stts", new byte[8]), join(boxes), true);
    }

    private static byte[] track(String handler, byte[] times, byte[] boxes, boolean timesAfter) {
        byte[] entry = box("test", new byte[78], boxes);
        byte[] description = box("stsd", new byte[4], number(1, 4), entry);
        return box("trak", box("tkhd", new byte[84]),
                box("mdia", box("mdhd", new byte[24]),
                        box("hdlr", new byte[8], handler.getBytes(StandardCharsets.ISO_8859_1), new byte[12]),
                        box("minf", box("vmhd", new byte[12]),
                                box("stbl", timesAfter ? join(description, times) : join(times, description)))));
    }

    /**
     * An MP4 file with H.264.
     *
     * @param order
     *            in which each frame is shown.
     */
    static byte[] avcMp4(byte[] sequence, int... order) {
        byte[] later = {};
        for (int i = 0; i < order.length; i++) {
            // Some of them before their place, as some files do
            later = join(later, number(1, 4), number(100 * (order[i] - i), 4));
        }
        return avcMp4(sequence, box("ctts", number(1 << 24, 4), number(order.length, 4), later), order.length);
    }

    private static byte[] avcMp4(byte[] sequence, byte[] later, int frames) {
        byte[] configuration = box("avcC", hex("014d0028ffe1"), number(sequence.length, 2), sequence, hex("0100"));
        byte[] durations = box("stts", new byte[4], number(1, 4), number(frames, 4), number(100, 4));
        return mp4(false, track("vide", join(durations, later), configuration, frames % 2 == 0));
    }

    /**
     * The file of a camera whose decoder must hold two frames, and one is declared.
     */
    static byte[] ambarellaMp4() {
        return avcMp4(AMBARELLA, 0, 4, 2, 1, 3, 8, 6, 5, 7, 9);
    }

    private static int heldFrames(byte[] file) {
        return VideoHeaderReader.readHeader(new BytesStream(file)).heldFrames();
    }

    private static byte[] mp4(boolean movieAtEnd, byte[]... tracks) {
        byte[] start = box("ftyp", "isom".getBytes(StandardCharsets.ISO_8859_1), new byte[4]);
        byte[] movie = box("moov", box("mvhd", new byte[100]), join(tracks));
        // With a size of 64 bits
        byte[] media = join(number(1, 4), "mdat".getBytes(StandardCharsets.ISO_8859_1), number(16 + 5000, 8),
                new byte[5000]);
        return movieAtEnd ? join(start, media, movie) : join(start, movie, media);
    }

    /**
     * The frames that the decoder must hold are told if it would hold less.
     */
    @Test
    public void testHeldFrames() {
        assertEquals(2, heldFrames(ambarellaMp4()));
        // What it declares is enough
        assertEquals(0, heldFrames(avcMp4(AMBARELLA, 0, 2, 1, 4, 3, 5)));
        assertEquals(0, heldFrames(avcMp4(TWO, 0, 4, 2, 1, 3, 5)));
        assertEquals(3, heldFrames(avcMp4(TWO, 0, 8, 4, 2, 1, 3, 6, 5, 7)));
        // Nothing is declared
        assertEquals(1, heldFrames(avcMp4(CANON, 0, 3, 1, 2, 6, 4, 5, 7)));
        assertEquals(0, heldFrames(avcMp4(CANON, 0, 1, 2, 3)));
        assertEquals(0, heldFrames(avcMp4(CANON, 0, 1, 1, 3)));
        assertEquals(0, heldFrames(avcMp4(CANON, new byte[0], 5)));
        // Just the first frames are read, but all of them count
        int[] order = new int[5000];
        Arrays.setAll(order, i -> i);
        order[1500] = 1502;
        order[1501] = 1500;
        order[1502] = 1501;
        assertEquals(1, heldFrames(avcMp4(CANON, order)));
        // It is not known in Matroska
        assertEquals(0, heldFrames(matroska(element(0x86, 1, "V_MPEG4/ISO/AVC".getBytes(StandardCharsets.ISO_8859_1)),
                element(0x63A2, 2, AVC))));
    }

    /**
     * @param frames
     *            pairs: numbers of frames and the time of each one, of 1000 per
     *            second.
     * @param edits
     *            parts shown, in units of 600 per second, or null.
     */
    private static double videoEnd(int[] frames, long[] edits, byte[]... more) {
        return VideoHeaderReader.readHeader(new BytesStream(getMovie(frames, edits, more))).videoEnd();
    }

    static byte[] getMovie(int[] frames, long[] edits, byte[]... more) {
        byte[] times = number(frames.length / 2, 4);
        for (int value : frames) {
            times = join(times, number(value, 4));
        }
        byte[] list = {};
        for (int i = 0; edits != null && i < edits.length; i++) {
            list = join(list, number(edits[i], 4), number(0, 4), number(1 << 16, 4));
        }
        byte[] entry = box("avc1", new byte[78], box("avcC", AVC));
        byte[] track = box("trak", edits == null ? new byte[0]
                : box("edts", box("elst", new byte[4], number(edits.length, 4), list)),
                box("mdia", box("mdhd", new byte[12], number(1000, 4), new byte[8]),
                        box("hdlr", new byte[8], "vide".getBytes(StandardCharsets.ISO_8859_1), new byte[12]),
                        box("minf", box("stbl", box("stsd", new byte[4], number(1, 4), entry),
                                box("stts", new byte[4], times)))));
        byte[] movie = box("moov", box("mvhd", new byte[12], number(600, 4), new byte[84]), track, join(more));
        return join(box("ftyp", "isom".getBytes(StandardCharsets.ISO_8859_1), new byte[4]), movie);
    }

    /**
     * With a bit more, as some frames are shown later than their order tells.
     */
    @Test
    public void testVideoEnd() {
        // A still picture
        assertEquals(0.29, videoEnd(new int[] { 1, 40 }, null), 1e-9);
        assertEquals(100.25, videoEnd(new int[] { 1000, 40, 600, 100 }, null), 1e-9);
        // Frames must not be missed if one of the two is wrong
        assertEquals(100.25, videoEnd(new int[] { 1000, 40, 600, 100 }, new long[] { 600 }), 1e-9);
        assertEquals(12.25, videoEnd(new int[] { 250, 40 }, new long[] { 1200, 6000 }), 1e-9);
        // In fragments, or damaged
        assertTrue(Double.isNaN(videoEnd(new int[] { 1, 40 }, null, box("mvex", new byte[4]))));
        assertTrue(Double.isNaN(videoEnd(new int[0], null)));
        assertTrue(Double.isNaN(videoEnd(new int[] { 0, 40 }, null)));
        assertTrue(Double.isNaN(VideoHeaderReader.readHeader(new BytesStream(mp4(false, track("vide", box("avcC", AVC)))))
                .videoEnd()));
        assertTrue(Double.isNaN(VideoHeaderReader.readHeader(new BytesStream(MATROSKA_START)).videoEnd()));
    }

    @Test
    public void testDamagedTimes() {
        // More frames, or more pairs, than there are, and a table cut
        byte[] many = box("ctts", new byte[4], number(1, 4), number(-1, 4), number(100, 4));
        byte[] pairs = box("ctts", new byte[4], number(Integer.MAX_VALUE, 4), number(3, 4), number(100, 4));
        for (byte[] later : new byte[][] { many, pairs, box("ctts", new byte[4]), box("ctts") }) {
            assertEquals(0, heldFrames(avcMp4(CANON, later, 5)));
        }
        // More pairs than there are, but the ones that are there are right
        byte[] later = {};
        for (int offset : new int[] { 0, 300, 0, -200, -100 }) {
            later = join(later, number(1, 4), number(offset, 4));
        }
        assertEquals(2, heldFrames(avcMp4(CANON, box("ctts", new byte[4], number(100, 4), later), 5)));
        // The sequence is cut before what it declares
        assertEquals(2, heldFrames(avcMp4(Arrays.copyOf(AMBARELLA, 20), 0, 4, 2, 1, 3)));
    }

    /**
     * @param id
     *            with its marker, e.g. 0xAE.
     * @param sizeBytes
     *            in which its size is written, 0 if it is not known.
     */
    private static byte[] element(int id, int sizeBytes, byte[]... content) {
        byte[] data = join(content);
        int idBytes = id > 0xFFFFFF || id < 0 ? 4 : id > 0xFFFF ? 3 : id > 0xFF ? 2 : 1;
        byte[] size = sizeBytes == 0 ? hex("01FFFFFFFFFFFFFF") : number(data.length, sizeBytes);
        if (sizeBytes > 0) {
            size[0] |= 0x80 >> sizeBytes - 1;
        }
        return join(number(id, idBytes), size, data);
    }

    private static byte[] matroska(byte[]... video) {
        byte[] start = element(0x1A45DFA3, 1, element(0x4282, 1, "matroska".getBytes(StandardCharsets.ISO_8859_1)));
        byte[] sound = element(0xAE, 1, element(0x83, 1, number(2, 1)));
        return join(start, element(0x18538067, 0, element(0xEC, 2, new byte[300]),
                element(0x1654AE6B, 4, sound, element(0xAE, 2, element(0x83, 1, number(1, 1)), join(video))),
                element(0x1F43B675, 0, new byte[1000])));
    }

    /**
     * It is read while the item is open: a file must not make it last for hours.
     */
    @Test
    public void testManyBoxes() {
        byte[][] empty = new byte[200_000][];
        Arrays.fill(empty, box("trak"));
        int[] reads = new int[1];
        for (byte[] file : new byte[][] { mp4(false, empty), join(join(empty), mp4(false)), mp4(false, join(empty)) }) {
            reads[0] = 0;
            assertTrue(Double.isNaN(VideoHeaderReader.readHeader(new BytesStream(file) {
                @Override
                public void seek(long position) {
                    reads[0]++;
                    super.seek(position);
                }
            }).videoEnd()));
            assertTrue(String.valueOf(reads[0]), reads[0] <= 10_001);
        }
        // Usual files have much less
        byte[][] tracks = new byte[500][];
        Arrays.fill(tracks, track("soun"));
        tracks[499] = getVp9Track();
        assertTrue(isOneFrame(mp4(true, tracks)));
    }

    /**
     * H.264 with a frame of two fields in each group of pictures.
     *
     * @param times
     *            what begins a packet, before the first field and the second one.
     */
    private static byte[] getFields(boolean fields, byte[]... times) {
        RawVideoWriter w = new RawVideoWriter();
        for (int i = 0; i < 3; i++) {
            w.raw(unsigned(times[0])).h264Sequence(0, fields, 1).h264Picture(1);
            w.h264Slice(5, 3, 0, 2, 0, fields ? 2 : 0, 0, 90).h264Slice(5, 3, 40, 2, 0, fields ? 2 : 0, 0, 90);
            w.raw(unsigned(times[1])).h264Slice(1, 3, 0, 0, fields ? 0 : 1, fields ? 3 : 0, 1, 90);
            w.raw(unsigned(times[0])).h264Slice(1, 2, 0, 0, fields ? 1 : 2, fields ? 1 : 0, 4, 90);
        }
        return w.raw(new int[50]).toBytes();
    }

    private static int[] unsigned(byte[] bytes) {
        int[] values = new int[bytes.length];
        Arrays.setAll(values, i -> bytes[i] & 0xFF);
        return values;
    }

    private static byte[] getVp9Track() {
        byte[] track = track("vide");
        int entry = new String(track, StandardCharsets.ISO_8859_1).lastIndexOf("test");
        System.arraycopy("vp09".getBytes(StandardCharsets.ISO_8859_1), 0, track, entry, 4);
        return track;
    }

    private static boolean isOneFrame(byte[] file) {
        return VideoHeaderReader.readHeader(new BytesStream(file)).oneFrame();
    }

    /**
     * @param gap
     *            bytes after each 7 packets, as in captures of the network.
     */
    private static byte[] getTransportStream(byte[] video, int gap) {
        byte[] file = {};
        for (int at = 0, count = 0; at < video.length; at += 184) {
            byte[] packet = Arrays.copyOf(join(hex("47010010"), Arrays.copyOfRange(video, at, at + 184)), 188);
            // Those of the sound are between them
            file = join(file, packet, hex("47010110"), new byte[184]);
            count += 2;
            file = count % 7 == 0 ? join(file, new byte[gap]) : file;
        }
        return file;
    }

    /**
     * Without frame threads: H.264 whose fields have a time each, in MPEG-TS and
     * MPEG-PS, and VP9.
     */
    @Test
    public void testOneFrame() {
        byte[] time = hex("000001E000008080052100010001");
        byte[] noTime = hex("000001E00000800000");
        byte[] sound = hex("000001C000008080052100010001");
        byte[] none = {};
        for (int gap : new int[] { 0, 12 }) {
            assertTrue(isOneFrame(getTransportStream(join(new byte[5000], getFields(true, time, time)), gap)));
            assertFalse(isOneFrame(getTransportStream(getFields(false, time, time), gap)));
            assertFalse(isOneFrame(getTransportStream(getFields(true, time, none), gap)));
        }
        assertTrue(isOneFrame(getFields(true, time, time)));
        assertFalse(isOneFrame(getFields(true, time, none)));
        assertFalse(isOneFrame(getFields(true, time, noTime)));
        assertFalse(isOneFrame(getFields(true, time, sound)));
        // The stream alone
        assertFalse(isOneFrame(getFields(true, none, none)));
        // Frames whose order looks as if they were fields
        RawVideoWriter frames = new RawVideoWriter().h264Sequence(0, false, 1).h264Picture(1);
        frames.h264Slice(5, 3, 0, 2, 0, 0, 0, 90).raw(unsigned(time)).h264Slice(1, 0, 0, 1, 1, 0, 8, 90);
        frames.raw(unsigned(time)).h264Slice(1, 0, 0, 1, 1, 0, 12, 90);
        assertFalse(isOneFrame(frames.toBytes()));
        // A damaged picture among the others
        RawVideoWriter damaged = new RawVideoWriter().h264Sequence(0, true, 1).h264Picture(1);
        damaged.raw(0, 0, 1, 0x41, 0x80, 0, 0, 3, 0, 0, 3, 0);
        assertTrue(isOneFrame(join(damaged.toBytes(), getFields(true, time, time))));

        assertTrue(isOneFrame(matroska(element(0x86, 1, "V_VP9".getBytes(StandardCharsets.ISO_8859_1)))));
        assertFalse(isOneFrame(matroska(element(0x86, 1, "V_VP8".getBytes(StandardCharsets.ISO_8859_1)))));
        assertTrue(isOneFrame(mp4(false, track("soun"), getVp9Track())));
        assertFalse(isOneFrame(mp4(false, track("soun"), track("vide"))));
        // MPEG-2 has codes as those of H.264
        assertFalse(isOneFrame(join(hex("000001B31E01E0230000000000000000"), getFields(true, time, time))));
    }

    /**
     * Damaged and cut files tell nothing, or what is still there, without errors.
     */
    @Test
    public void testDamaged() {
        byte[] time = hex("000001E000008080052100010001");
        byte[][] files = { ambarellaMp4(), getMovie(new int[] { 1000, 40 }, new long[] { 600 }),
                matroska(element(0x86, 1, "V_VP9".getBytes(StandardCharsets.ISO_8859_1))),
                getFields(true, time, time) };
        Random random = new Random(1);
        int found = 0;
        for (byte[] file : files) {
            for (int i = 0; i < 3000; i++) {
                byte[] damaged = Arrays.copyOf(file, i % 3 == 0 ? random.nextInt(file.length) : file.length);
                for (int n = random.nextInt(6); n > 0 && damaged.length > 0; n--) {
                    damaged[random.nextInt(damaged.length)] = (byte) random.nextInt(256);
                }
                VideoHeaderReader.Header header = VideoHeaderReader.readHeader(new BytesStream(damaged));
                found += header.heldFrames() == 2 || header.oneFrame() || header.videoEnd() == 40.25 ? 1 : 0;
            }
        }
        assertTrue(String.valueOf(found), found > 1000);
        // It can't be read
        assertEquals(new VideoHeaderReader.Header(0, false, Double.NaN),
                VideoHeaderReader.readHeader(new BytesStream(files[0], 100)));
        assertEquals(0, heldFrames(new byte[0]));
    }
}
