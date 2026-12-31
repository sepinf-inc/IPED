package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Test;

public class Mp4IndexTest {

    /**
     * Reads the tables as a player does.
     */
    static final class Mp4 {
        final ByteBuffer file;
        final String codec;
        final int count;
        final long timeScale;
        final long duration;
        final long[] times;
        final long[] offsets;
        final int[] sizes;
        final boolean[] keys;
        final int chunks;

        Mp4(byte[] bytes) {
            file = ByteBuffer.wrap(bytes);
            int table = find(find(find(find(find(0, bytes.length, "moov") + 8, "trak") + 8, "mdia") + 8, "minf") + 8, "stbl")
                    + 8;
            int media = find(find(find(0, bytes.length, "moov") + 8, "trak") + 8, "mdia") + 8;
            int header = find(media, "mdhd");
            timeScale = file.getInt(header + 28);
            duration = file.getLong(header + 32);
            codec = type(find(table, "stsd") + 16);
            int box = find(table, "stsz");
            count = file.getInt(box + 16);
            sizes = new int[count];
            for (int i = 0; i < count; i++) {
                sizes[i] = file.getInt(box + 20 + 4 * i);
            }
            times = new long[count];
            box = find(table, "stts");
            long time = 0;
            for (int i = 0, run = 0; run < file.getInt(box + 12); run++) {
                for (int k = file.getInt(box + 16 + 8 * run); k > 0; k--) {
                    times[i++] = time;
                    time += file.getInt(box + 20 + 8 * run);
                }
            }
            assertEquals(duration, time);
            box = find(table, "ctts");
            for (int i = 0, run = 0; box >= 0 && run < file.getInt(box + 12); run++) {
                for (int k = file.getInt(box + 16 + 8 * run); k > 0; k--) {
                    int later = file.getInt(box + 20 + 8 * run);
                    assertTrue(later >= 0);
                    times[i++] += later;
                }
            }
            keys = new boolean[count];
            box = find(table, "stss");
            for (int i = 0; i < file.getInt(box + 12); i++) {
                keys[file.getInt(box + 16 + 4 * i) - 1] = true;
            }
            offsets = new long[count];
            int places = find(table, "co64");
            box = find(table, "stsc");
            chunks = file.getInt(places + 12);
            for (int i = 0, chunk = 0, run = 0; chunk < chunks; chunk++) {
                if (run + 1 < file.getInt(box + 12) && file.getInt(box + 16 + 12 * (run + 1)) == chunk + 1) {
                    run++;
                }
                long at = file.getLong(places + 16 + 8 * chunk);
                for (int k = file.getInt(box + 20 + 12 * run); k > 0; k--) {
                    offsets[i] = at;
                    at += sizes[i++];
                }
            }
        }

        private String type(int box) {
            return new String(file.array(), box + 4, 4, StandardCharsets.ISO_8859_1);
        }

        int find(int from, String type) {
            return find(from, from - 8 + file.getInt(from - 8), type);
        }

        int find(int from, int to, String type) {
            for (int at = from; at < to; at += file.getInt(at)) {
                assertTrue(type + " " + at, file.getInt(at) >= 8 || file.getInt(at) == 1);
                if (type(at).equals(type)) {
                    return at;
                }
            }
            return -1;
        }
    }

    private static RawVideoParser parse(byte[] stream) {
        RawVideoParser parser = RawVideoParser.detect(stream, stream.length, true);
        parser.read(stream, stream.length, 0, true);
        parser.end(stream.length);
        return parser;
    }

    /**
     * @return the file, with the frames where they are in the stream.
     */
    private static Mp4 check(RawVideoParser parser, int n, byte[] stream) {
        Mp4Index index = Mp4Index.make(parser, n, stream.length);
        byte[] header = index.getHeader();
        Mp4 file = new Mp4(header);
        assertEquals(parser.getCodec(), file.codec);
        assertEquals(n, file.count);
        assertEquals(parser.timeScale, file.timeScale);
        assertEquals((double) file.duration / file.timeScale, index.getDuration(), 1e-9);
        for (int i = 0; i < n; i++) {
            assertEquals(header.length + parser.starts[i], file.offsets[i]);
            assertEquals(parser.sizes[i], file.sizes[i]);
        }
        // The stream is all that follows
        ByteBuffer end = ByteBuffer.wrap(header, header.length - 16, 16);
        assertEquals(1, end.getInt());
        assertEquals("mdat", new String(header, header.length - 12, 4, StandardCharsets.ISO_8859_1));
        assertEquals(16 + stream.length, end.getLong(header.length - 8));
        return file;
    }

    @Test
    public void testOrder() {
        RawVideoWriter w = new RawVideoWriter();
        w.h264Sequence(0, false, 1).h264Picture(1).h264Slice(5, 3, 0, 2, 0, 0, 0, 300);
        int[] orders = { 6, 2, 4, 12, 10 };
        for (int order : orders) {
            w.h264Slice(1, order % 4 == 0 && order < 12 || order == 6 ? 2 : 0, 0, 1, order / 2, 0, order, 100);
        }
        w.h264Sequence(0, false, 1).h264Picture(1).h264Slice(5, 3, 0, 2, 0, 0, 0, 300);
        w.h264Slice(1, 2, 0, 0, 1, 0, 2, 100);
        byte[] stream = w.toBytes();
        RawVideoParser parser = parse(stream);
        Mp4 file = check(parser, 8, stream);
        // They are shown in this order, the first one later as the second one is before
        long f = parser.frameTime;
        assertArrayEquals(new long[] { f, 4 * f, 2 * f, 3 * f, 6 * f, 5 * f, 7 * f, 8 * f }, file.times);
        assertArrayEquals(new boolean[] { true, false, false, false, false, false, true, false }, file.keys);
        assertEquals(1, file.chunks);
        // Just the ones before the last key frame: they are the same
        Mp4 part = check(parser, parser.countToKey, stream);
        assertEquals(6, part.count);
        assertArrayEquals(Arrays.copyOf(file.times, 6), part.times);
    }

    @Test
    public void testWithoutOrder() {
        byte[] stream = RawVideoWriter.h264(3, 4);
        RawVideoParser parser = parse(stream);
        Mp4 file = check(parser, 15, stream);
        for (int i = 0; i < 15; i++) {
            assertEquals((long) i * parser.frameTime, file.times[i]);
            assertEquals(i % 5 == 0, file.keys[i]);
        }
        assertEquals(15 * 2002 / 60000.0, Mp4Index.make(parser, 15, stream.length).getDuration(), 1e-9);
        assertNull(Mp4Index.make(parser, 0, stream.length));
    }

    @Test
    public void testTimes() {
        RawVideoWriter w = new RawVideoWriter();
        w.mpeg4Layer(1000, 0).mpeg4Frame(0, 0, 0, 10, 300).mpeg4Frame(1, 0, 900, 10, 200).mpeg4Frame(2, 0, 400, 10, 100);
        w.mpeg4Layer(1000, 0).mpeg4Frame(0, 1, 250, 10, 300);
        // A time that can't be right: after a minute
        w.mpeg4Frame(1, 60, 0, 10, 200).mpeg4Frame(1, 0, 40, 10, 200);
        byte[] stream = w.toBytes();
        RawVideoParser parser = parse(stream);
        Mp4 file = check(parser, 6, stream);
        // The third one is shown before the second one: 100 after its place
        long first = file.times[0];
        long[] times = Arrays.stream(file.times).map(t -> t - first).toArray();
        assertArrayEquals(new long[] { 0, 900, 400, 1250, 1290, 1330 }, times);
        assertEquals(1370, file.duration);
    }

    @Test
    public void testThreeFields() {
        RawVideoWriter w = new RawVideoWriter();
        w.mpegSequence(4, true, false).mpegGroup().mpegPicture(1, 0, 3, true, 400).mpegPicture(2, 1, 3, false, 100)
                .mpegPicture(2, 2, 3, true, 100).mpegPicture(2, 3, 3, false, 100);
        byte[] stream = w.toBytes();
        Mp4 file = check(parse(stream), 4, stream);
        assertArrayEquals(new long[] { 0, 3003, 5005, 8008 }, file.times);
        assertEquals(10010, file.duration);
    }

    /**
     * What is not part of any frame is left out, and the first frame can be shown
     * whatever it is.
     */
    @Test
    public void testChunks() {
        byte[] stream = RawVideoWriter.h264(2, 5);
        RawVideoParser parser = parse(stream);
        parser.sizes[0] -= 10;
        parser.sizes[1] -= 10;
        parser.sizes[6] -= 10;
        parser.keys[0] = false;
        Mp4 file = check(parser, 12, stream);
        assertEquals(4, file.chunks);
        assertTrue(file.keys[0]);
        assertFalse(file.keys[1]);
        assertTrue(file.keys[6]);
    }
}
