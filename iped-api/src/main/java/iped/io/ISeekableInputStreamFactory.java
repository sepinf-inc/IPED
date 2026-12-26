package iped.io;

import java.io.IOException;
import java.net.URI;

public interface ISeekableInputStreamFactory {

    public SeekableInputStream getSeekableInputStream(String identifier) throws IOException;

    /**
     * See {@link IStreamSource#getDirectInputStream()}. To be overridden by those
     * whose streams may need a temporary file.
     */
    public default SeekableInputStream getDirectInputStream(String identifier) throws IOException {
        return getSeekableInputStream(identifier);
    }

    public URI getDataSourceURI();

    public default boolean returnsEmptyInputStream() {
        return false;
    }

    public default void dispose() throws IOException {
    }
}
