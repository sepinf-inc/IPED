package iped.viewers.mplayer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.SeekableByteChannel;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;

/**
 * Gives MPlayer a raw video stream (H.264, HEVC, MPEG-1, MPEG-2, MPEG-4 or H.263
 * without a container, as those that video recorders export) as an MP4 file: a
 * header made here, with the place and the time of each frame, and then the
 * bytes of the stream as they are. Without it the duration and the time are not
 * known, it can't seek, and H.264 is played as fast as it can be decoded.
 * <p>
 * All the stream must be read once to find its frames. It is done in a thread:
 * the part read until a moment can be played meanwhile.
 */
final class RawVideoIndex {

    private static final Logger LOGGER = LoggerFactory.getLogger(RawVideoIndex.class);

    /**
     * Bytes by which the kind of a stream is found.
     */
    private static final int BEGINNING = 1 << 20;

    /**
     * Most bytes of the stream kept in memory: half of them are read ahead.
     */
    private static final int MAX_KEPT = 8 << 20;

    /**
     * Frames after which the stream is not read further, as each one takes memory:
     * more than a day at 30 per second.
     */
    private static final int MAX_FRAMES = 4 << 20;

    private final IStreamSource source;
    private final RawVideoParser parser;
    // Not the one of MPlayer, which needs other parts of the stream meanwhile
    private final MediaReader reader;

    // Guarded by this. The size is not known until the stream is opened
    private long size;
    private long position;
    private boolean complete;
    private boolean closed;
    // Of all the stream, once it is read, or null if no frame was found
    private Part whole;

    /**
     * The stream read until a moment, as an MP4 file.
     *
     * @param duration
     *            of the frames found, in seconds.
     * @param complete
     *            if all the stream was read.
     */
    record Part(IStreamSource source, double duration, boolean complete) {
    }

    private RawVideoIndex(IStreamSource source, String name, RawVideoParser parser) {
        this.source = source;
        this.parser = parser;
        reader = new MediaReader(source, name, MAX_KEPT);
    }

    /**
     * @param in
     *            the bytes of the source, from the first one.
     * @return the index, which begins to read the source in a thread, or null if it
     *         is not a raw video stream.
     */
    static RawVideoIndex open(IStreamSource source, String name, InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(16);
        int length = bytes.length;
        int zeros = 0;
        while (zeros < length && bytes[zeros] == 0) {
            zeros++;
        }
        if (zeros < 2 || zeros == length || bytes[zeros] != 1 && (bytes[zeros] & 0xFC) != 0x80) {
            // Not a start code: so are most files
            return null;
        }
        bytes = Arrays.copyOf(bytes, BEGINNING);
        length += in.readNBytes(bytes, length, bytes.length - length);
        RawVideoParser parser = RawVideoParser.detect(bytes, length, length < bytes.length);
        if (parser == null) {
            return null;
        }
        RawVideoIndex index = new RawVideoIndex(source, name, parser);
        Thread thread = new Thread(index::read, "RawVideoIndex");
        thread.setDaemon(true);
        thread.start();
        return index;
    }

    private void read() {
        long begin = System.nanoTime();
        // What was not used yet of a block, and the next one
        byte[] block = new byte[RawVideoParser.LOOK_AHEAD + MediaReader.BLOCK];
        int length = 0;
        // Of the block in the stream
        long at = 0;
        try {
            setSize(reader.getSize());
            MediaReader.Place place = reader.goTo(0);
            boolean last = false;
            while (!last) {
                byte[] next;
                do {
                    next = reader.get(place, at + length, 1000);
                } while (next == null);
                last = next.length == 0 || parser.count >= MAX_FRAMES;
                System.arraycopy(next, 0, block, length, next.length);
                length += next.length;
                synchronized (this) {
                    int used = parser.read(block, length, at, last);
                    length -= used;
                    System.arraycopy(block, used, block, 0, length);
                    at += used;
                    position = at;
                }
            }
            LOGGER.debug("{} frames found in {} bytes in {} ms", parser.count, at,
                    (System.nanoTime() - begin) / 1000000);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            if (isClosed()) {
                return;
            }
            LOGGER.warn("Error reading a raw video stream after {} bytes: {}", at, e.toString());
        } finally {
            reader.close();
        }
        end(at + length);
    }

    private synchronized void setSize(long value) {
        size = value;
    }

    private synchronized void end(long at) {
        try {
            parser.end(at);
            whole = makePart(parser.count, true);
        } finally {
            complete = true;
            notifyAll();
        }
    }

    /**
     * @return null if no frame was found, or it can't be made: the stream is played
     *         as it is.
     */
    private Part makePart(int frames, boolean last) {
        try {
            Mp4Index index = Mp4Index.make(parser, frames, size);
            return index == null ? null
                    : new Part(new IndexedSource(index.getHeader(), source), index.getDuration(), last);
        } catch (RuntimeException | OutOfMemoryError e) {
            LOGGER.warn("Error making the index of a raw video stream of {} frames", frames, e);
            return null;
        }
    }

    private synchronized boolean isClosed() {
        return closed;
    }

    /**
     * Stops reading the stream.
     */
    synchronized void close() {
        closed = true;
        reader.close();
        notifyAll();
    }

    synchronized boolean isComplete() {
        return complete;
    }

    /**
     * Waits until all the stream is read.
     *
     * @param millis
     *            most time to wait.
     * @param mustStop
     *            tells if it must not be waited for anymore.
     */
    synchronized void await(long millis, BooleanSupplier mustStop) {
        long end = System.nanoTime() + millis * 1000000;
        try {
            while (!complete && !closed && !mustStop.getAsBoolean()) {
                long left = (end - System.nanoTime()) / 1000000;
                if (left <= 0) {
                    break;
                }
                wait(Math.min(left, 20));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * @return the duration of the stream, in seconds, or of its part read as if the
     *         rest was like it.
     */
    synchronized double getDuration() {
        double read = getTimeRead();
        long bytes = parser.countToKey == 0 ? position : parser.starts[parser.countToKey];
        return whole != null ? whole.duration() : complete || bytes == 0 ? read : read * size / bytes;
    }

    /**
     * @return the duration of the part read, up to its last key frame, if it is not
     *         the first one.
     */
    synchronized double getTimeRead() {
        return (double) (complete || parser.countToKey == 0 ? parser.totalTime : parser.timeToKey) / parser.timeScale;
    }

    /**
     * @return the part read until now, or null if no frame was found.
     */
    synchronized Part getPart() {
        return complete ? whole : makePart(parser.countToKey == 0 ? parser.count : parser.countToKey, false);
    }

    /**
     * An item with a header before it.
     */
    private static final class IndexedSource implements IStreamSource {
        private final byte[] header;
        private final IStreamSource source;

        IndexedSource(byte[] header, IStreamSource source) {
            this.header = header;
            this.source = source;
        }

        @Override
        public SeekableInputStream getDirectInputStream() throws IOException {
            return new IndexedStream(header, source.getDirectInputStream());
        }

        @Override
        public SeekableInputStream getSeekableInputStream() throws IOException {
            return getDirectInputStream();
        }

        @Override
        public SeekableByteChannel getSeekableByteChannel() throws IOException {
            throw new IOException("Just read as a stream");
        }

        @Override
        public File getTempFile() throws IOException {
            throw new IOException("Just read as a stream");
        }
    }

    private static final class IndexedStream extends SeekableInputStream {
        private final byte[] header;
        private final SeekableInputStream in;
        private long position;

        IndexedStream(byte[] header, SeekableInputStream in) {
            this.header = header;
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n;
            do {
                n = read(one, 0, 1);
            } while (n == 0);
            return n < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n;
            if (position < header.length) {
                n = (int) Math.min(length, header.length - position);
                System.arraycopy(header, (int) position, buffer, offset, n);
            } else {
                n = in.read(buffer, offset, length);
            }
            position += Math.max(0, n);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = Math.max(0, Math.min(n, size() - position));
            seek(position + skipped);
            return skipped;
        }

        @Override
        public void seek(long to) throws IOException {
            in.seek(Math.max(0, to - header.length));
            position = to;
        }

        @Override
        public long approach(long to) throws IOException {
            return to < header.length ? 0 : in.approach(to - header.length);
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public long size() throws IOException {
            return header.length + in.size();
        }

        @Override
        public int available() throws IOException {
            return position < header.length ? (int) (header.length - position) : in.available();
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
