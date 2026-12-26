package iped.io;

import java.io.IOException;
import java.io.InputStream;

public abstract class SeekableInputStream extends InputStream {

    private long markedPos = -1;

    public abstract void seek(long pos) throws IOException;

    public abstract long position() throws IOException;

    public abstract long size() throws IOException;

    /**
     * Gets nearer to a position to be read, if all that comes before it must be read
     * too, as in compressed files, which may take long. It takes just a moment: to
     * be called until it returns 0, before {@link #seek(long)}, by who may give up
     * meanwhile.
     *
     * @return the number of bytes that must still be read before the position is.
     */
    public long approach(long pos) throws IOException {
        return 0;
    }

    @Override
    public boolean markSupported() {
        return true;
    }

    @Override
    public void mark(int readLimit) {
        try {
            markedPos = this.position();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void reset() throws IOException {
        if (markedPos == -1) {
            throw new IOException("stream must be marked before reset");
        }
        this.seek(markedPos);
    }

}
