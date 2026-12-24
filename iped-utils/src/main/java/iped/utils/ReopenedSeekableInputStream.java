package iped.utils;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import iped.io.SeekableInputStream;

/**
 * Seeks in content that can only be read from its start, e.g. that of a
 * compressed file, without keeping it in memory nor in a temporary file: to go
 * back, it is opened and read again. Some streams of it are kept open at the
 * positions where they were left, to start from the nearest one: e.g. videos
 * have an index at their end, read before the rest.
 */
public class ReopenedSeekableInputStream extends SeekableInputStream {

    private static final int MAX_STREAMS = 4;

    /**
     * Most bytes read by a call of {@link #approach(long)}: some milliseconds of
     * decompression, and less than a second also from a very slow storage.
     */
    static final int APPROACH_STEP = 1 << 21;

    /**
     * Opens the content.
     */
    public interface Opener {
        InputStream open() throws IOException;
    }

    private static final class Source {
        final InputStream in;
        long position;

        Source(InputStream in) {
            this.in = in;
        }
    }

    private final Opener opener;
    private final long size;
    // The last one used at the end
    private final List<Source> sources = new ArrayList<>();
    private final byte[] skipped = new byte[1 << 16];
    private long position;
    private boolean closed;

    /**
     * @param size
     *            of the content, in bytes.
     */
    public ReopenedSeekableInputStream(Opener opener, long size) {
        this.opener = opener;
        this.size = size;
    }

    /**
     * @return the stream nearest to a position, not after it.
     */
    private Source getNearest(long pos) throws IOException {
        Source nearest = null;
        for (Source source : sources) {
            if (source.position <= pos && (nearest == null || source.position > nearest.position)) {
                nearest = source;
            }
        }
        if (nearest == null) {
            if (sources.size() >= MAX_STREAMS) {
                sources.remove(0).in.close();
            }
            nearest = new Source(opener.open());
        } else {
            sources.remove(nearest);
        }
        sources.add(nearest);
        return nearest;
    }

    /**
     * Reads a stream up to a position.
     *
     * @return false if the content ended before it.
     */
    private boolean skipTo(Source source, long pos) throws IOException {
        while (source.position < pos) {
            int n = source.in.read(skipped, 0, (int) Math.min(skipped.length, pos - source.position));
            if (n < 0) {
                return false;
            }
            source.position += n;
        }
        return true;
    }

    private void checkIfClosed() throws IOException {
        if (closed) {
            throw new IOException("Stream already closed.");
        }
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        checkIfClosed();
        if (len == 0) {
            return 0;
        }
        if (position >= size) {
            return -1;
        }
        Source source = getNearest(position);
        int n = skipTo(source, position) ? source.in.read(b, off, (int) Math.min(len, size - position)) : -1;
        if (n > 0) {
            source.position += n;
            position += n;
        }
        return n;
    }

    @Override
    public int read() throws IOException {
        byte[] b = new byte[1];
        int n;
        do {
            n = read(b, 0, 1);
        } while (n == 0);
        return n < 0 ? -1 : b[0] & 0xFF;
    }

    @Override
    public long skip(long n) throws IOException {
        checkIfClosed();
        long skip = Math.max(0, Math.min(n, size - position));
        position += skip;
        return skip;
    }

    @Override
    public long approach(long pos) throws IOException {
        checkIfClosed();
        if (pos < 0 || pos >= size) {
            return 0;
        }
        Source source = getNearest(pos);
        return skipTo(source, Math.min(pos, source.position + APPROACH_STEP)) ? pos - source.position : 0;
    }

    @Override
    public void seek(long pos) throws IOException {
        checkIfClosed();
        if (pos < 0) {
            throw new IOException("Negative position");
        }
        position = pos;
    }

    @Override
    public long position() throws IOException {
        checkIfClosed();
        return position;
    }

    @Override
    public long size() throws IOException {
        checkIfClosed();
        return size;
    }

    @Override
    public void close() throws IOException {
        closed = true;
        while (!sources.isEmpty()) {
            sources.remove(0).in.close();
        }
    }
}
