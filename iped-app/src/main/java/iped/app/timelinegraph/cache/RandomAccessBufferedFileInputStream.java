package iped.app.timelinegraph.cache;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

import org.apache.pdfbox.io.RandomAccessReadBufferedFile;

/**
 * Seekable and buffered stream of a file. It replaces the class with the same
 * name of PDFBox 2, removed in PDFBox 3, keeping its page cache.
 */
public class RandomAccessBufferedFileInputStream extends InputStream {

    private final RandomAccessReadBufferedFile file;

    public RandomAccessBufferedFileInputStream(File file) throws IOException {
        this.file = new RandomAccessReadBufferedFile(file);
    }

    public long getPosition() throws IOException {
        return file.getPosition();
    }

    public void seek(long position) throws IOException {
        file.seek(position);
    }

    @Override
    public int read() throws IOException {
        return file.read();
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        return file.read(b, off, len);
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = Math.max(0, Math.min(n, file.length() - file.getPosition()));
        file.seek(file.getPosition() + skipped);
        return skipped;
    }

    @Override
    public int available() throws IOException {
        return file.available();
    }

    @Override
    public void close() throws IOException {
        file.close();
    }

}
