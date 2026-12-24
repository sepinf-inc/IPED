package iped.viewers.mplayer;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Header of an MP4 file for the frames of a raw video stream. With it before the
 * stream, whose bytes do not change, a player knows the duration, the time of
 * each frame and where the key frames are.
 */
final class Mp4Index {

    /**
     * Seconds that a frame may be shown: if they are more, its time is wrong.
     */
    private static final int MAX_TIME = 10;

    private static final int LARGE_BOX = 16;

    private final byte[] header;
    private final double duration;

    private Mp4Index(byte[] header, double duration) {
        this.header = header;
        this.duration = duration;
    }

    /**
     * @return what goes before the stream.
     */
    byte[] getHeader() {
        return header;
    }

    /**
     * @return seconds that all the frames are shown.
     */
    double getDuration() {
        return duration;
    }

    /**
     * @param n
     *            number of frames to use: the first ones.
     * @param size
     *            of the stream.
     * @return null if there are no frames.
     */
    static Mp4Index make(RawVideoParser frames, int n, long size) {
        if (n == 0) {
            return null;
        }
        // The first one is where it begins, even if it is not a key frame
        boolean[] keys = Arrays.copyOf(frames.keys, n);
        keys[0] = true;
        int[] times = new int[n];
        int[] offsets = new int[n];
        int least = 0;
        long total = 0;
        for (int from = 0, to; from < n; from = to) {
            to = from + 1;
            while (to < n && !keys[to]) {
                to++;
            }
            total += setTimes(frames, from, to, times, offsets);
        }
        for (int offset : offsets) {
            least = Math.min(least, offset);
        }
        for (int i = 0; i < n; i++) {
            offsets[i] -= least;
        }
        Writer writer = new Writer(64 * 1024 + 32 * n);
        writer.write(frames, n, keys, times, offsets, total, 0, size);
        int length = writer.length();
        writer.write(frames, n, keys, times, offsets, total, length, size);
        return new Mp4Index(writer.toArray(), (double) total / frames.timeScale);
    }

    /**
     * Sets how long the frames from a key one to the next are shown, in the order
     * of the stream, and how much later than their place in it.
     *
     * @return the sum of how long they are shown.
     */
    private static long setTimes(RawVideoParser frames, int from, int to, int[] times, int[] offsets) {
        int n = to - from;
        long first = Long.MAX_VALUE;
        long last = Long.MIN_VALUE;
        for (int i = from; i < to; i++) {
            first = Math.min(first, frames.orders[i]);
            last = Math.max(last, frames.orders[i]);
        }
        // Their places in the order in which they are shown, and that of each one
        long[] shown = new long[n];
        boolean known = last - first >= 0 && last - first < Long.MAX_VALUE / n - 1;
        for (int i = 0; i < n; i++) {
            shown[i] = known ? (frames.orders[from + i] - first) * n + i : i;
        }
        Arrays.sort(shown);
        long total = 0;
        long[] begins = new long[n];
        for (int k = 0; k < n; k++) {
            int i = from + (int) (shown[k] % n);
            long time = frames.times[i] > 0 ? frames.times[i] : frames.frameTime;
            if (known && frames.isTimed()) {
                long next = k + 1 < n ? shown[k + 1] / n + first : getFirst(frames, to);
                long after = next - (shown[k] / n + first);
                time = after > 0 && after <= (long) MAX_TIME * frames.timeScale ? after : time;
            }
            times[from + k] = (int) time;
            begins[k] = total;
            total += time;
        }
        for (int k = 0; k < n; k++) {
            int i = (int) (shown[k] % n);
            offsets[from + i] = (int) (begins[k] - begins[i]);
        }
        return total;
    }

    /**
     * @return the time of the first frame shown from a key one to the next, also of
     *         those that are not used.
     */
    private static long getFirst(RawVideoParser frames, int from) {
        long first = from < frames.count ? frames.orders[from] : Long.MIN_VALUE;
        for (int i = from + 1; i < frames.count && !frames.keys[i]; i++) {
            first = Math.min(first, frames.orders[i]);
        }
        return first;
    }

    /**
     * Writes the boxes. All of them have a size and a type of 4 bytes.
     */
    private static final class Writer {
        private static final int[] UNITY = { 0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000 };

        private ByteBuffer buffer;

        Writer(int capacity) {
            buffer = ByteBuffer.allocate(capacity);
        }

        int length() {
            return buffer.position();
        }

        byte[] toArray() {
            return Arrays.copyOf(buffer.array(), buffer.position());
        }

        private Writer ints(int... values) {
            room(4 * values.length);
            for (int value : values) {
                buffer.putInt(value);
            }
            return this;
        }

        private Writer longs(long... values) {
            room(8 * values.length);
            for (long value : values) {
                buffer.putLong(value);
            }
            return this;
        }

        private Writer shorts(int... values) {
            room(2 * values.length);
            for (int value : values) {
                buffer.putShort((short) value);
            }
            return this;
        }

        private Writer text(String text) {
            room(text.length());
            buffer.put(text.getBytes(StandardCharsets.ISO_8859_1));
            return this;
        }

        private void room(int length) {
            if (buffer.remaining() < length) {
                buffer = ByteBuffer.allocate(Math.max(2 * buffer.capacity(), buffer.position() + length))
                        .put(buffer.flip());
            }
        }

        /**
         * @return where it begins, to end it.
         */
        private int begin(String type) {
            int at = buffer.position();
            ints(0).text(type);
            return at;
        }

        private void end(int at) {
            buffer.putInt(at, buffer.position() - at);
        }

        private void setCount(int at, int count) {
            buffer.putInt(at, count);
        }

        /**
         * @param first
         *            position of the stream in the file.
         */
        void write(RawVideoParser frames, int n, boolean[] keys, int[] times, int[] offsets, long total, long first,
                long size) {
            buffer.clear();
            int file = begin("ftyp");
            text("isom").ints(0x200).text("isomiso2mp41");
            end(file);
            int movie = begin("moov");
            int box = begin("mvhd");
            ints(1 << 24).longs(0, 0).ints(frames.timeScale).longs(total).ints(0x10000).shorts(0x100, 0).ints(0, 0);
            ints(UNITY).ints(0, 0, 0, 0, 0, 0).ints(2);
            end(box);
            int track = begin("trak");
            box = begin("tkhd");
            ints(1 << 24 | 7).longs(0, 0).ints(1, 0).longs(total).ints(0, 0).shorts(0, 0, 0, 0).ints(UNITY);
            ints(frames.width << 16, frames.height << 16);
            end(box);
            int media = begin("mdia");
            box = begin("mdhd");
            // The language is not told
            ints(1 << 24).longs(0, 0).ints(frames.timeScale).longs(total).shorts(0x55C4, 0);
            end(box);
            box = begin("hdlr");
            ints(0, 0).text("vide").ints(0, 0, 0).text("\0");
            end(box);
            int information = begin("minf");
            box = begin("vmhd");
            ints(1, 0, 0);
            end(box);
            box = begin("dinf");
            int references = begin("dref");
            ints(0, 1);
            // The data is in the file itself
            int reference = begin("url ");
            ints(1);
            end(reference);
            end(references);
            end(box);
            int table = begin("stbl");
            box = begin("stsd");
            ints(0, 1);
            int entry = begin(frames.getCodec());
            shorts(0, 0, 0, 1).ints(0, 0, 0, 0).shorts(frames.width, frames.height).ints(0x480000, 0x480000, 0);
            shorts(1).ints(0, 0, 0, 0, 0, 0, 0, 0).shorts(24, -1);
            end(entry);
            end(box);
            writeRuns("stts", times, n);
            if (Arrays.stream(offsets, 0, n).anyMatch(offset -> offset != 0)) {
                writeRuns("ctts", offsets, n);
            }
            box = begin("stss");
            int count = 0;
            ints(0, 0);
            for (int i = 0; i < n; i++) {
                if (keys[i]) {
                    ints(i + 1);
                    count++;
                }
            }
            setCount(box + 12, count);
            end(box);
            writeChunks(frames, n, first);
            box = begin("stsz");
            ints(0, 0, n);
            for (int i = 0; i < n; i++) {
                ints(frames.sizes[i]);
            }
            end(box);
            end(table);
            end(information);
            end(media);
            end(track);
            end(movie);
            ints(1).text("mdat").longs(LARGE_BOX + size);
        }

        /**
         * A value for each frame: how many have the same one, and it.
         */
        private void writeRuns(String type, int[] values, int n) {
            int box = begin(type);
            ints(0, 0);
            int count = 0;
            for (int from = 0, to; from < n; from = to) {
                to = from + 1;
                while (to < n && values[to] == values[from]) {
                    to++;
                }
                ints(to - from, values[from]);
                count++;
            }
            setCount(box + 12, count);
            end(box);
        }

        /**
         * The frames that follow each other are a chunk: all of them, if nothing in
         * the stream was left out.
         */
        private void writeChunks(RawVideoParser frames, int n, long first) {
            int box = begin("stsc");
            ints(0, 0);
            int chunk = 0;
            int count = 0;
            int last = 0;
            for (int from = 0, to; from < n; from = to) {
                to = getChunkEnd(frames, from, n);
                chunk++;
                if (to - from != last) {
                    last = to - from;
                    ints(chunk, last, 1);
                    count++;
                }
            }
            setCount(box + 12, count);
            end(box);
            box = begin("co64");
            ints(0, chunk);
            for (int from = 0; from < n; from = getChunkEnd(frames, from, n)) {
                longs(first + frames.starts[from]);
            }
            end(box);
        }

        private static int getChunkEnd(RawVideoParser frames, int from, int n) {
            int to = from + 1;
            while (to < n && frames.starts[to] == frames.starts[to - 1] + frames.sizes[to - 1]) {
                to++;
            }
            return to;
        }
    }
}
