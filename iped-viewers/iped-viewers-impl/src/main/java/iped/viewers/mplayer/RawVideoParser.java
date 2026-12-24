package iped.viewers.mplayer;

import java.util.Arrays;

/**
 * Finds the frames of a raw video stream, one without a container, as those
 * that recorders and cameras export: where each one is, if it is a key frame and
 * when it is shown. Just the headers of the pictures are read.
 */
abstract class RawVideoParser {

    /**
     * Bytes after a start code that must be there to read the header it starts, if
     * the stream does not end before.
     */
    static final int LOOK_AHEAD = 1024;

    /**
     * Most bytes of a frame. What follows them is not part of it, e.g. a region of
     * the file that was overwritten.
     */
    static final int MAX_FRAME = 64 << 20;

    /**
     * Frames per second of a stream that does not tell them, as FFmpeg does.
     */
    private static final int DEFAULT_RATE = 25;

    /**
     * Most frames per second: the stream is wrong if it tells more.
     */
    private static final int MAX_RATE = 300;

    // Zero if not known: FFmpeg finds them in the frames
    int width;
    int height;

    // Units of time in a second, and those of a usual frame
    int timeScale = DEFAULT_RATE;
    int frameTime = 1;

    // The frames
    int count;
    long[] starts = new long[1024];
    int[] sizes = new int[1024];
    boolean[] keys = new boolean[1024];
    // How long each one is shown, zero if as usual
    int[] times = new int[1024];
    // Grows as the frames are shown, between a key frame and the next one
    long[] orders = new long[1024];
    // Sum of how long they are shown, about right if they tell when they are
    long totalTime;

    // The frames before the last key one, and how long they are shown: those after
    // it may still come in another order
    int countToKey;
    long timeToKey;

    // The frame being read, or -1
    private long start = -1;

    /**
     * @return the code by which the tables of MP4 name the codec, one that MPlayer
     *         also knows.
     */
    abstract String getCodec();

    /**
     * @return if the order of the frames is the time when they are shown, in units
     *         of the time scale.
     */
    boolean isTimed() {
        return false;
    }

    /**
     * @return where the next start code is, or -1.
     */
    int findCode(byte[] block, int from, int to) {
        int i = from + 2;
        while (i < to) {
            int b = block[i];
            if (b == 0) {
                i++;
            } else if (b == 1 && block[i - 1] == 0 && block[i - 2] == 0) {
                return i - 2;
            } else {
                i += 3;
            }
        }
        return -1;
    }

    /**
     * A start code was found.
     *
     * @param code
     *            its position in the block.
     * @param to
     *            end of the block.
     * @param position
     *            of what it starts, in the stream.
     */
    abstract void onCode(byte[] block, int code, int to, long position);

    /**
     * Reads a block of the stream.
     *
     * @param position
     *            of the block in the stream.
     * @param last
     *            if nothing follows it.
     * @return the number of bytes used. The others must be given again, with what
     *         follows them.
     */
    final int read(byte[] block, int length, long position, boolean last) {
        int at = 0;
        while (true) {
            int code = findCode(block, at, length);
            if (code < 0) {
                // A code may be cut
                return last ? length : Math.max(at, length - 2);
            }
            if (!last && code + LOOK_AHEAD > length) {
                return code;
            }
            try {
                onCode(block, code, length, position + code);
            } catch (RuntimeException e) {
                // A damaged header: as if it was not there
            }
            at = code + 3;
        }
    }

    /**
     * Begins the first frame, with the headers before it.
     */
    final void begin(long position) {
        if (start < 0) {
            start = position;
        }
    }

    /**
     * What was read since the beginning of the first frame is not part of it.
     */
    final void forget() {
        start = -1;
    }

    /**
     * The frame being read ends, and another one begins.
     */
    final void next(long position, boolean key, int time, long order) {
        add(position, key, time, order);
        start = position;
    }

    /**
     * The stream ends. Its last frame may be followed by other data: it is not
     * taken much bigger than the others.
     */
    final void finish(long position, boolean key, int time, long order) {
        if (start >= 0) {
            long most = 1 << 20;
            for (int i = 0; i < count; i++) {
                most = Math.max(most, 2L * sizes[i]);
            }
            add(Math.min(position, start + most), key, time, order);
            start = -1;
        }
    }

    /**
     * Ends the last frame.
     *
     * @param position
     *            the end of the stream.
     */
    abstract void end(long position);

    private void add(long end, boolean key, int time, long order) {
        if (count == sizes.length) {
            int length = 2 * count;
            starts = Arrays.copyOf(starts, length);
            sizes = Arrays.copyOf(sizes, length);
            keys = Arrays.copyOf(keys, length);
            times = Arrays.copyOf(times, length);
            orders = Arrays.copyOf(orders, length);
        }
        if (key) {
            countToKey = count;
            timeToKey = totalTime;
        }
        starts[count] = start;
        sizes[count] = (int) Math.min(MAX_FRAME, end - start);
        keys[count] = key;
        times[count] = time;
        orders[count] = order;
        if (isTimed()) {
            totalTime = Math.max(totalTime, order - orders[0] + frameTime);
        } else {
            totalTime += time > 0 ? time : frameTime;
        }
        count++;
    }

    /**
     * Sets what the header of the first sequence of H.264 or H.265 tells.
     */
    final void setSequence(SequenceHeader sequence) {
        width = sequence.width;
        height = sequence.height;
        setRate(sequence.timeScale, sequence.frameTime);
    }

    /**
     * Sets how many frames are shown in a second, if it can be right.
     */
    final void setRate(long frames, long seconds) {
        if (frames > 0 && seconds > 0 && frames >= seconds && frames <= MAX_RATE * seconds
                && frames <= Integer.MAX_VALUE) {
            timeScale = (int) frames;
            frameTime = (int) seconds;
        }
    }

    /**
     * Finds the kind of a stream by its first bytes.
     *
     * @param last
     *            if they are the whole stream.
     * @return the parser for it, or null if it is not a raw video stream of a kind
     *         known here.
     */
    static RawVideoParser detect(byte[] bytes, int length, boolean last) {
        int first = 0;
        while (first < length && bytes[first] == 0) {
            first++;
        }
        if (first < 2 || first + 1 >= length) {
            return null;
        }
        RawVideoParser[] parsers;
        int code = bytes[first + 1] & 0xFF;
        if (bytes[first] == 1) {
            // MPEG program streams, which are not raw. After these codes there are those
            // of the headers that some video recorders put before each frame
            if (code >= 0xB9 && code < 0xF0) {
                return null;
            }
            parsers = new RawVideoParser[] { new MpegVideoParser(), new Mpeg4Parser(), new HevcParser(),
                    new H264Parser() };
        } else if (first == 2 && (bytes[first] & 0xFC) == 0x80) {
            parsers = new RawVideoParser[] { new H263Parser() };
        } else {
            return null;
        }
        for (RawVideoParser parser : parsers) {
            parser.read(bytes, length, 0, last);
            if (last) {
                parser.end(length);
            }
            if (parser.isRight()) {
                return parser.create();
            }
        }
        return null;
    }

    /**
     * @return if what was read is a stream of this kind.
     */
    abstract boolean isRight();

    /**
     * @return a new parser of the same kind.
     */
    abstract RawVideoParser create();
}
