package iped.io;

import java.io.File;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;

public interface IStreamSource {

    public SeekableInputStream getSeekableInputStream() throws IOException;

    /**
     * Gets a stream as {@link #getSeekableInputStream()}, but that reads the content
     * from where it is, never from a copy made in a temporary file, even if seeking
     * in it is slower.
     */
    public default SeekableInputStream getDirectInputStream() throws IOException {
        return getSeekableInputStream();
    }

    public SeekableByteChannel getSeekableByteChannel() throws IOException;

    public File getTempFile() throws IOException;

}
