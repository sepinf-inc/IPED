package iped.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

public class RandomFilterInputStreamTest {

    /** Stream that never returns more than {@code max} bytes per read. */
    private static class ChunkedInputStream extends FilterInputStream {
        private final int max;

        ChunkedInputStream(byte[] data, int max) {
            super(new ByteArrayInputStream(data));
            this.max = max;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return super.read(b, off, Math.min(len, max));
        }
    }

    private static byte[] sampleData() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Random random = new Random(42);
        for (int block = 0; block < 4; block++) {
            byte[] data = new byte[RandomFilterInputStream.BUF_SIZE];
            if (block % 2 == 0)
                Arrays.fill(data, (byte) 'a');
            else
                random.nextBytes(data);
            out.write(data);
        }
        return out.toByteArray();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int read;
        while ((read = in.read(buf)) != -1)
            out.write(buf, 0, read);
        return out.toByteArray();
    }

    // #3321: the filtered output must not depend on how many bytes each
    // read of the underlying stream returns.
    @Test
    public void testResultDoesNotDependOnReadChunkSize() throws IOException {
        byte[] data = sampleData();
        RandomFilterInputStream reference = new RandomFilterInputStream(new ByteArrayInputStream(data));
        byte[] expected = readAll(reference);

        for (int chunk : new int[] { 32 * 1024, 8 * 1024, 1024 }) {
            RandomFilterInputStream in = new RandomFilterInputStream(new ChunkedInputStream(data, chunk));
            assertArrayEquals("chunk size " + chunk, expected, readAll(in));
            assertEquals(reference.getCompressRatio(), in.getCompressRatio());
        }
    }

    // After EOF is returned for an exactly-full final block, further reads
    // must keep returning -1 instead of stale bytes from the buffer.
    @Test
    public void testReadsAfterEofReturnMinusOne() throws IOException {
        byte[] data = new byte[RandomFilterInputStream.BUF_SIZE];
        Arrays.fill(data, (byte) 'a');

        for (int chunk : new int[] { RandomFilterInputStream.BUF_SIZE, 8 * 1024 }) {
            RandomFilterInputStream in = new RandomFilterInputStream(new ByteArrayInputStream(data));
            byte[] buf = new byte[chunk];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1)
                total += read;
            assertEquals("chunk size " + chunk, data.length, total);
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(buf));
            assertEquals(-1, in.read());
        }
    }
}
