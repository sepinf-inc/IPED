package iped.engine.io;

import java.io.IOException;
import java.nio.file.Path;

import iped.io.SeekableInputStream;

public class UFDRInputStreamFactory extends ZIPInputStreamFactory {

    public static final String UFDR_PATH_PREFIX = "ufdr:///";

    public UFDRInputStreamFactory(Path dataSource) {
        super(dataSource);
    }

    @Override
    public SeekableInputStream getSeekableInputStream(String path) throws IOException {
        return super.getSeekableInputStream(removePrefix(path));
    }

    @Override
    public SeekableInputStream getDirectInputStream(String path) throws IOException {
        return super.getDirectInputStream(removePrefix(path));
    }

    private static String removePrefix(String path) {
        int idx = path.indexOf(UFDR_PATH_PREFIX);
        return idx == -1 ? path : path.substring(idx + UFDR_PATH_PREFIX.length());
    }

}
