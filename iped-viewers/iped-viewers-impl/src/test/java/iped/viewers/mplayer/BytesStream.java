package iped.viewers.mplayer;

import java.io.IOException;

import iped.io.SeekableInputStream;

/**
 * Stream of bytes in memory, which can fail like a damaged sector.
 */
class BytesStream extends SeekableInputStream {

    private final byte[] data;
    private final int failAt;
    private int pos;

    BytesStream(byte[] data) {
        this(data, Integer.MAX_VALUE);
    }

    /**
     * @param failAt
     *            position from which reads fail.
     */
    BytesStream(byte[] data, int failAt) {
        this.data = data;
        this.failAt = failAt;
    }

    @Override
    public void seek(long position) {
        pos = (int) position;
    }

    @Override
    public long position() {
        return pos;
    }

    @Override
    public long size() {
        return data.length;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (pos >= failAt) {
            throw new IOException("Bad sector");
        }
        if (pos >= data.length) {
            return -1;
        }
        int n = Math.min(len, Math.min(data.length, failAt) - pos);
        System.arraycopy(data, pos, b, off, n);
        pos += n;
        return n;
    }
}
