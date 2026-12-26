package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

public class RawVideoParserTest {

    /**
     * Finds the kind of a stream and reads it in blocks of a size.
     */
    private static RawVideoParser parse(byte[] stream, int blockSize) {
        RawVideoParser parser = RawVideoParser.detect(stream, stream.length, true);
        if (parser == null) {
            return null;
        }
        byte[] block = new byte[blockSize + RawVideoParser.LOOK_AHEAD];
        int length = 0;
        int at = 0;
        while (true) {
            int n = Math.min(block.length - length, stream.length - at - length);
            System.arraycopy(stream, at + length, block, length, n);
            length += n;
            boolean last = at + length == stream.length;
            int used = parser.read(block, length, at, last);
            if (last) {
                parser.end(stream.length);
                return parser;
            }
            System.arraycopy(block, used, block, 0, length - used);
            at += used;
            length -= used;
        }
    }

    /**
     * Checks where the frames begin, whatever the blocks are.
     */
    private static RawVideoParser check(byte[] stream, String codec, long... starts) {
        RawVideoParser parser = parse(stream, stream.length);
        assertNotNull(parser);
        assertEquals(codec, parser.getCodec());
        assertArrayEquals(Arrays.toString(Arrays.copyOf(parser.starts, parser.count)), starts,
                Arrays.copyOf(parser.starts, parser.count));
        for (int i = 0; i < parser.count; i++) {
            long end = i + 1 < parser.count ? starts[i + 1] : stream.length;
            assertEquals(end - starts[i], parser.sizes[i]);
        }
        for (int size : new int[] { 1, 7, 100, 333 }) {
            RawVideoParser other = parse(stream, size);
            assertEquals(parser.count, other.count);
            assertArrayEquals(parser.starts, other.starts);
            assertArrayEquals(parser.sizes, other.sizes);
            assertArrayEquals(parser.keys, other.keys);
            assertArrayEquals(parser.orders, other.orders);
            assertArrayEquals(parser.times, other.times);
            assertEquals(parser.totalTime, other.totalTime);
        }
        return parser;
    }

    private static void checkKeys(RawVideoParser parser, Integer... keys) {
        assertEquals(Arrays.asList(keys), java.util.stream.IntStream.range(0, parser.count)
                .filter(i -> parser.keys[i]).boxed().toList());
    }

    private static void checkOrders(RawVideoParser parser, long... orders) {
        assertArrayEquals(orders, Arrays.copyOf(parser.orders, parser.count));
    }

    @Test
    public void testH264() {
        RawVideoWriter w = new RawVideoWriter();
        // Two frames that others don't need after each one that is shown after them
        w.h264Sequence(0, false, 1).h264Picture(1);
        long[] starts = new long[8];
        starts[0] = 1;
        w.h264Slice(5, 3, 0, 2, 0, 0, 0, 300);
        starts[1] = w.position();
        w.h264Slice(1, 2, 0, 0, 1, 0, 6, 200);
        starts[2] = w.position();
        w.h264Slice(1, 0, 0, 1, 2, 0, 2, 100);
        starts[3] = w.position();
        w.h264Slice(1, 0, 0, 1, 2, 0, 4, 100);
        starts[4] = w.position();
        // The order has 4 bits: 12 and 18
        w.h264Slice(1, 2, 0, 0, 2, 0, 12, 200);
        starts[5] = w.position();
        w.h264Slice(1, 2, 0, 0, 3, 0, 2, 200);
        starts[6] = w.position();
        w.h264Slice(1, 0, 0, 1, 4, 0, 14, 100);
        starts[7] = w.position() + 1;
        w.h264Sequence(0, false, 1).h264Picture(1).h264Slice(5, 3, 0, 2, 0, 0, 0, 300);
        RawVideoParser parser = check(w.toBytes(), "avc1", starts);
        checkKeys(parser, 0, 7);
        checkOrders(parser, 0, 6, 2, 4, 12, 18, 14, 0);
        assertEquals(320, parser.width);
        assertEquals(240, parser.height);
        assertEquals(60000, parser.timeScale);
        assertEquals(2002, parser.frameTime);
        assertEquals(8 * 2002, parser.totalTime);
        assertEquals(7, parser.countToKey);
        assertEquals(7 * 2002, parser.timeToKey);
    }

    @Test
    public void testH264Slices() {
        RawVideoWriter w = new RawVideoWriter();
        w.h264Sequence(2, false, 1).h264Picture(1);
        w.h264Slice(5, 3, 0, 2, 0, 0, -1, 90).h264Slice(5, 3, 100, 2, 0, 0, -1, 90).h264Slice(5, 3, 200, 2, 0, 0, -1, 90);
        long second = w.position();
        w.h264Slice(1, 2, 0, 0, 1, 0, -1, 90).h264Slice(1, 2, 100, 0, 1, 0, -1, 90);
        // Some recorders write the same header in the next one
        long third = w.position();
        w.h264Slice(1, 2, 0, 0, 1, 0, -1, 90).h264Slice(1, 2, 100, 0, 1, 0, -1, 90);
        checkKeys(check(w.toBytes(), "avc1", 1, second, third), 0);
    }

    @Test
    public void testH264Fields() {
        RawVideoWriter w = new RawVideoWriter();
        w.h264Sequence(0, true, 1).h264Picture(1);
        w.h264Slice(5, 3, 0, 2, 0, 2, 0, 90).h264Slice(1, 3, 0, 0, 0, 3, 1, 90);
        long second = w.position();
        w.h264Slice(1, 2, 0, 0, 1, 2, 2, 90).h264Slice(1, 2, 0, 0, 1, 3, 3, 90);
        long third = w.position();
        // A whole one
        w.h264Slice(1, 2, 0, 0, 2, 1, 4, 90);
        RawVideoParser parser = check(w.toBytes(), "avc1", 1, second, third);
        checkKeys(parser, 0);
        checkOrders(parser, 0, 2, 4);
        assertEquals(480, parser.height);
    }

    /**
     * What is told of all the stream is that of its first sequence.
     */
    @Test
    public void testOtherSequence() {
        RawVideoWriter w = new RawVideoWriter();
        w.h264Sequence(2, false, 1).h264Picture(1).h264Slice(5, 3, 0, 2, 0, 0, -1, 90).h264Sequence(2, true, 1);
        assertEquals(240, parse(w.toBytes(), 100).height);
    }

    /**
     * Start codes that begin in a block and end in the next one.
     */
    @Test
    public void testLargeFrames() {
        RawVideoWriter w = new RawVideoWriter();
        w.h264Sequence(2, false, 1).h264Picture(1);
        long[] starts = new long[30];
        starts[0] = 1;
        w.h264Slice(5, 3, 0, 2, 0, 0, -1, 5000);
        for (int i = 1; i < starts.length; i++) {
            starts[i] = w.position();
            w.h264Slice(1, 2, 0, 0, i & 15, 0, -1, 3000 + 7 * i);
        }
        check(w.toBytes(), "avc1", starts);
        // One that begins at any place of a block
        for (int size = 3000; size < 3010 + RawVideoParser.LOOK_AHEAD; size++) {
            w = new RawVideoWriter();
            w.h264Sequence(2, false, 1).h264Picture(1).h264Slice(5, 3, 0, 2, 0, 0, -1, size);
            long second = w.position();
            w.h264Slice(1, 2, 0, 0, 1, 0, -1, 100);
            RawVideoParser parser = parse(w.toBytes(), 1);
            assertEquals(2, parser.count);
            assertEquals(second, parser.starts[1]);
        }
    }

    /**
     * Key frames that are not marked: those of streams where a frame just needs the
     * one before it, and those told by a message.
     */
    @Test
    public void testH264KeyFrames() {
        RawVideoWriter w = new RawVideoWriter();
        w.h264Sequence(2, false, 1).h264Picture(1).h264Slice(1, 2, 0, 2, 0, 0, -1, 90).h264Slice(1, 2, 0, 0, 1, 0, -1, 90)
                .h264Slice(1, 2, 0, 2, 2, 0, -1, 90);
        checkKeys(parse(w.toBytes(), 100), 0, 2);
        w = new RawVideoWriter();
        w.h264Sequence(2, false, 4).h264Picture(3).h264Slice(1, 2, 0, 2, 0, 0, -1, 90);
        // Another message, with a size of 300, and that of the point to begin
        w.raw(0, 0, 1, 6, 5, 255, 45);
        for (int i = 0; i < 300; i++) {
            w.raw(9);
        }
        w.raw(6, 1, 0xC0, 0x80).h264Slice(1, 2, 0, 0, 1, 0, -1, 90);
        w.raw(0, 0, 1, 6, 5, 1, 6, 0x80).h264Slice(1, 2, 0, 2, 2, 0, -1, 90);
        // A time, with a byte that keeps a start code out of it, not counted in its
        // size. What comes after the messages is not one of them
        w.raw(0, 0, 1, 6, 1, 8, 0x12, 0, 0, 3, 1, 0x45, 1, 1, 6, 0x80, 0, 0, 1, 12, 6, 1, 6, 1)
                .h264Slice(1, 2, 0, 0, 3, 0, -1, 90);
        w.raw(0, 0, 1, 6, 1, 8, 0x12, 0, 0, 3, 1, 0x45, 1, 1, 9, 6, 1, 0xC0, 0x80).h264Slice(1, 2, 0, 0, 4, 0, -1, 90);
        checkKeys(parse(w.toBytes(), 100), 1, 4);
        // The same whatever the blocks are, also if a message is long
        w = new RawVideoWriter();
        w.h264Sequence(2, false, 4).h264Picture(3).h264Slice(5, 3, 0, 2, 0, 0, -1, 90);
        w.raw(0, 0, 1, 6, 5, 255, 255, 255, 255, 255, 25);
        for (int i = 0; i < 1300; i++) {
            w.raw(9);
        }
        w.raw(6, 1, 0xC0, 0x80).h264Slice(1, 2, 0, 0, 1, 0, -1, 90);
        for (int size : new int[] { 1, 500, 5000 }) {
            checkKeys(parse(w.toBytes(), size), 0);
        }
    }

    /**
     * A stream that was cut, and the headers that some recorders put before frames.
     */
    @Test
    public void testH264WithOtherData() {
        RawVideoWriter w = new RawVideoWriter();
        w.raw(0, 0, 1, 9, 0x10).h264Slice(1, 2, 0, 0, 7, 0, 3, 200).h264Slice(1, 2, 0, 0, 8, 0, 5, 200);
        long first = w.position() + 1;
        w.h264Sequence(0, false, 1).h264Picture(1).h264Slice(5, 3, 0, 2, 0, 0, 0, 200);
        long second = w.position();
        w.h264Slice(1, 2, 0, 0, 1, 0, 2, 200);
        check(w.toBytes(), "avc1", first, second);

        w = new RawVideoWriter();
        w.raw(0, 0, 1, 0xFC, 1, 25, 40, 30, 9, 9, 9, 9, 0, 3, 0, 0).h264Sequence(2, false, 1).h264Picture(1)
                .h264Slice(5, 3, 0, 2, 0, 0, -1, 200).raw(0, 0, 1, 0xFD, 5, 1, 0, 0).h264Slice(1, 2, 0, 0, 1, 0, -1, 200);
        RawVideoParser parser = parse(w.toBytes(), 50);
        assertEquals("avc1", parser.getCodec());
        assertEquals(2, parser.count);
    }

    @Test
    public void testHevc() {
        RawVideoWriter w = new RawVideoWriter();
        w.hevcSequence().hevcPicture().hevcSlice(19, true, 0, 300).hevcSlice(19, false, 0, 100);
        long second = w.position();
        w.hevcSlice(1, true, 4, 200);
        long third = w.position();
        w.hevcSlice(0, true, 2, 100);
        long fourth = w.position();
        // After the last order with 8 bits
        w.hevcSlice(1, true, 130, 200);
        long fifth = w.position();
        w.hevcSlice(1, true, 1, 200);
        long sixth = w.position() + 1;
        w.hevcSequence().hevcPicture().hevcSlice(21, true, 9, 300);
        RawVideoParser parser = check(w.toBytes(), "hev1", 1, second, third, fourth, fifth, sixth);
        checkKeys(parser, 0, 5);
        checkOrders(parser, 0, 4, 2, 130, 257, 265);
        assertEquals(640, parser.width);
        assertEquals(360, parser.height);
        assertEquals(50, parser.timeScale);
        assertEquals(1, parser.frameTime);

        // The order of one that others don't need does not count for the next ones
        w = new RawVideoWriter();
        w.hevcSequence().hevcPicture().hevcSlice(19, true, 0, 300).hevcSlice(1, true, 100, 200)
                .hevcSlice(0, true, 226, 100).hevcSlice(1, true, 90, 200);
        checkOrders(parse(w.toBytes(), 100), 0, 100, 226, 90);
    }

    @Test
    public void testMpeg2() {
        RawVideoWriter w = new RawVideoWriter();
        w.mpegSequence(3, true, false).mpegGroup().mpegPicture(1, 2, 3, false, 400);
        long[] starts = new long[6];
        starts[1] = w.position();
        w.mpegPicture(3, 0, 3, true, 100);
        starts[2] = w.position();
        w.mpegPicture(3, 1, 3, false, 100);
        starts[3] = w.position();
        // Its two fields
        w.mpegPicture(2, 5, 1, false, 100).mpegPicture(2, 5, 2, false, 100);
        starts[4] = w.position();
        w.mpegSequence(3, true, false).mpegGroup().mpegPicture(1, 0, 1, false, 200).mpegPicture(2, 0, 2, false, 200);
        starts[5] = w.position();
        w.mpegPicture(2, 1, 3, false, 100);
        RawVideoParser parser = check(w.toBytes(), "mpg2", starts);
        checkKeys(parser, 0, 4);
        checkOrders(parser, 2, 0, 1, 5, 0, 1);
        assertEquals(720, parser.width);
        assertEquals(576, parser.height);
        // The unit is a field
        assertEquals(50, parser.timeScale);
        assertEquals(2, parser.frameTime);
        assertArrayEquals(new int[] { 0, 3, 0, 0, 0, 0 }, Arrays.copyOf(parser.times, 6));
        assertEquals(13, parser.totalTime);
    }

    @Test
    public void testMpeg1() {
        RawVideoWriter w = new RawVideoWriter();
        w.mpegSequence(4, false, false).mpegGroup().mpegPicture(1, 0, 0, false, 400);
        long second = w.position();
        w.mpegPicture(2, 1, 0, false, 100);
        RawVideoParser parser = check(w.toBytes(), "mpg1", 0, second);
        checkKeys(parser, 0);
        assertEquals(2 * 30000, parser.timeScale);
        assertEquals(2 * 1001, parser.frameTime);
    }

    @Test
    public void testMpeg4() {
        RawVideoWriter w = new RawVideoWriter();
        w.mpeg4Layer(1000, 0).mpeg4Frame(0, 0, 0, 10, 300);
        long second = w.position();
        w.mpeg4Frame(1, 0, 900, 10, 200);
        long third = w.position();
        w.mpeg4Frame(2, 0, 450, 10, 100);
        long fourth = w.position();
        // Later by a second, and those before it by none and by one
        w.mpeg4Frame(1, 1, 800, 10, 200);
        long fifth = w.position();
        w.mpeg4Frame(2, 0, 950, 10, 100);
        long sixth = w.position();
        w.mpeg4Frame(2, 1, 350, 10, 100);
        long seventh = w.position();
        w.mpeg4Layer(1000, 0).mpeg4Frame(0, 1, 250, 10, 300);
        RawVideoParser parser = check(w.toBytes(), "mp4v", 0, second, third, fourth, fifth, sixth, seventh);
        checkKeys(parser, 0, 6);
        checkOrders(parser, 0, 900, 450, 1800, 950, 1350, 2250);
        assertTrue(parser.isTimed());
        assertEquals(352, parser.width);
        assertEquals(288, parser.height);
        assertEquals(1000, parser.timeScale);
        // The last one is shown as usual
        assertEquals(2250 + 40, parser.totalTime);
        // Shapes that FFmpeg does not decode
        assertNull(parse(new RawVideoWriter().mpeg4Layer(25, 2).mpeg4Frame(0, 0, 0, 5, 300).toBytes(), 100));
    }

    @Test
    public void testH263() {
        RawVideoWriter w = new RawVideoWriter();
        w.h263Frame(true, 254, 300);
        long second = w.position();
        w.h263Frame(false, 255, 100);
        long third = w.position();
        // The time has 8 bits
        w.h263Frame(false, 2, 100);
        long fourth = w.position();
        w.h263Frame(true, 3, 300);
        RawVideoParser parser = check(w.toBytes(), "h263", 0, second, third, fourth);
        checkKeys(parser, 0, 3);
        assertEquals(176, parser.width);
        assertEquals(144, parser.height);
        assertEquals(30000, parser.timeScale);
        assertArrayEquals(new int[] { 1001, 3003, 1001, 0 }, Arrays.copyOf(parser.times, 4));
    }

    /**
     * Headers with a number that is too large, where others are, also in the first
     * MB, by which the kind of the stream is found: just they are lost.
     */
    @Test
    public void testDamagedHeaders() {
        int[] number = { 0, 0, 3, 0, 0x7F, 0xFF, 0xFF, 0xFF, 0xFF };
        RawVideoWriter w = new RawVideoWriter();
        w.h264Sequence(2, false, 1).h264Picture(1).raw(0, 0, 1, 0x41, 0xC0).raw(number);
        w.raw(0, 0, 1, 0x68).raw(number).raw(0, 0, 1, 0x68, 0x80).raw(number);
        w.raw(0, 0, 1, 0x67, 66, 0, 30).raw(number).h264Slice(5, 3, 0, 2, 0, 0, -1, 300);
        long second = w.position();
        w.h264Slice(1, 2, 0, 0, 1, 0, -1, 100).raw(0, 0, 1, 0x41, 0xC0).raw(number);
        long third = w.position();
        w.h264Slice(1, 2, 0, 0, 2, 0, -1, 100);
        checkKeys(check(w.toBytes(), "avc1", 1, second, third), 0);

        w = new RawVideoWriter();
        w.hevcSequence().hevcPicture().raw(0, 0, 1, 2, 1, 0xC0).raw(number).raw(0, 0, 1, 68, 1).raw(number);
        w.raw(0, 0, 1, 68, 1, 0x80).raw(number).hevcSlice(19, true, 0, 300);
        second = w.position();
        w.hevcSlice(1, true, 1, 100).raw(0, 0, 1, 2, 1, 0xC0).raw(number);
        third = w.position();
        w.hevcSlice(1, true, 2, 100);
        checkKeys(check(w.toBytes(), "hev1", 1, second, third), 0);
    }

    /**
     * Whatever is wrong with a header, the stream is read on.
     */
    @Test
    public void testFailure() {
        int[] codes = new int[1];
        RawVideoParser parser = new RawVideoParser() {
            @Override
            String getCodec() {
                return "test";
            }

            @Override
            void onCode(byte[] block, int code, int to, long position) {
                if (++codes[0] == 2) {
                    throw new NegativeArraySizeException();
                }
            }

            @Override
            void end(long position) {
            }

            @Override
            boolean isRight() {
                return true;
            }

            @Override
            RawVideoParser create() {
                return this;
            }
        };
        byte[] stream = { 0, 0, 1, 5, 0, 0, 1, 5, 0, 0, 1, 5 };
        assertEquals(stream.length, parser.read(stream, stream.length, 0, true));
        assertEquals(3, codes[0]);
    }

    private static RawVideoParser detect(int... bytes) {
        byte[] b = new byte[4000];
        Arrays.fill(b, (byte) 0x55);
        for (int i = 0; i < bytes.length; i++) {
            b[i] = (byte) bytes[i];
        }
        return RawVideoParser.detect(b, b.length, true);
    }

    @Test
    public void testOthers() {
        // MPEG program stream, MP4 with a size of 64 bits and with a usual one, JPEG in
        // a stream, text
        assertNull(parse(new RawVideoWriter().raw(0, 0, 1, 0xBA, 0x44, 0, 4, 0, 4, 1, 0, 0, 0, 1, 0xE0, 9, 9)
                .mpegSequence(3, true, false).mpegGroup().mpegPicture(1, 0, 3, false, 400).toBytes(), 100));
        assertNull(detect(0, 0, 0, 1, 'f', 't', 'y', 'p', 0, 0, 0, 0, 0, 0, 0, 0x20, 'i', 's', 'o', 'm'));
        assertNull(detect(0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'));
        assertNull(detect(0xFF, 0xD8, 0xFF, 0xE0, 0, 0x10, 'J', 'F', 'I', 'F'));
        assertNull(detect("RIFF".getBytes(StandardCharsets.US_ASCII)[0]));
        assertNull(detect());
        // Just zeros, and a start code with nothing after it
        assertNull(RawVideoParser.detect(new byte[3000], 3000, true));
        assertNull(RawVideoParser.detect(new byte[] { 0, 0, 1 }, 3, true));
        // The Chinese standard AVS, which begins as MPEG-4 does
        assertNull(detect(0, 0, 1, 0xB0, 0x20, 0x42, 0x81, 0x68, 0, 0, 1, 0xB6, 0x10, 0, 0, 1, 1, 9, 9));
        // Bytes at random after a start code
        Random random = new Random(1);
        for (int i = 0; i < 2000; i++) {
            byte[] b = new byte[600];
            random.nextBytes(b);
            for (int k = 0; k + 4 < b.length; k += 40) {
                b[k] = b[k + 1] = 0;
                b[k + 2] = 1;
            }
            RawVideoParser parser = RawVideoParser.detect(b, b.length, true);
            if (parser != null) {
                // It must end anyway
                parser = parse(b, 64);
                assertTrue(parser.count >= 0);
            }
        }
    }

    /**
     * If the stream has other data after its end, it is not all in its last frame.
     */
    @Test
    public void testDataAfterTheEnd() {
        byte[] stream = RawVideoWriter.h264(2, 2);
        byte[] more = Arrays.copyOf(stream, 5 << 20);
        Arrays.fill(more, stream.length, more.length, (byte) 0x55);
        RawVideoParser parser = parse(more, 1 << 20);
        assertEquals(6, parser.count);
        assertEquals(1 << 20, parser.sizes[5]);
    }
}
