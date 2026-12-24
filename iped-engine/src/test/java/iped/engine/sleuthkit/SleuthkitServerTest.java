package iped.engine.sleuthkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import iped.io.SeekableInputStream;

/**
 * Tests how much is read at once from an image.
 */
public class SleuthkitServerTest {

    private static final int MIN = SleuthkitServer.Reader.MIN_TO_READ;
    private static final int SIZE = 10 * MIN;

    private final byte[] buf = new byte[4 * MIN];
    private final List<Integer> lengths = new ArrayList<>();
    private final SleuthkitServer.Reader reader = new SleuthkitServer.Reader();
    private int failures;

    /**
     * Each byte is a part of its position. Reads that touch a bad byte fail as a
     * whole, and may leave the stream elsewhere.
     */
    private SeekableInputStream open(long bad) {
        return new SeekableInputStream() {
            private long position;

            @Override
            public void seek(long pos) {
                position = pos;
            }

            @Override
            public long position() {
                return position;
            }

            @Override
            public long size() {
                return SIZE;
            }

            @Override
            public int read() throws IOException {
                throw new IOException("Not used");
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                lengths.add(len);
                int n = (int) Math.min(len, SIZE - position);
                if (n <= 0) {
                    return -1;
                }
                if (position <= bad && position + n > bad) {
                    failures++;
                    position += 100;
                    throw new IOException("Bad sector");
                }
                for (int i = 0; i < n; i++) {
                    b[off + i] = (byte) (position++ >> 8);
                }
                return n;
            }
        };
    }

    private int read(SeekableInputStream in, long position, int asked) throws IOException {
        in.seek(position);
        int n = reader.read(in, buf, asked);
        if (n > 0) {
            assertEquals((byte) (position >> 8), buf[0]);
            assertEquals((byte) (position + n - 1 >> 8), buf[n - 1]);
            assertEquals(position + n, in.position());
        }
        return n;
    }

    /**
     * More is read than what is asked, if it is little.
     */
    @Test
    public void testMoreThanAsked() throws IOException {
        SeekableInputStream in = open(Long.MAX_VALUE);
        assertEquals(MIN, read(in, 0, 1));
        assertEquals(MIN, read(in, 5000, MIN - 1));
        assertEquals(MIN + 1, read(in, 5000, MIN + 1));
        // Not more than what fits
        assertEquals(buf.length, read(in, 0, Integer.MAX_VALUE));
        // The end of the item
        assertEquals(10, read(in, SIZE - 10, 4096));
        assertEquals(-1, read(in, SIZE, 4096));
        assertEquals(6, lengths.size());
    }

    /**
     * Reads all of the item, some bytes each time, but the parts of a sector that
     * can't be read.
     *
     * @return the number of bytes that were not read.
     */
    private int readAll(SeekableInputStream in, int asked) {
        int missing = 0;
        for (long position = 0; position < SIZE;) {
            try {
                position += read(in, position, asked);
            } catch (IOException e) {
                missing += asked;
                position += asked;
            }
        }
        return missing;
    }

    /**
     * Just the part with the bad sector can't be read, whatever is asked. Few reads
     * fail, as each one may take seconds, and small ones are not needed far from it.
     */
    @Test
    public void testBadSector() throws IOException {
        for (long bad : new long[] { 2 * MIN, 2 * MIN + 1, 2 * MIN + 20000, 3 * MIN - 1, SIZE - 1, 0 }) {
            for (int asked : new int[] { 1, 512, 4096, MIN, 4 * MIN }) {
                failures = 0;
                lengths.clear();
                assertEquals("Bad " + bad + ", asked " + asked, asked, readAll(open(bad), asked));
                assertTrue(failures + " failures, asked " + asked,
                        failures <= (asked < 4096 ? 3 : asked < MIN ? 2 : 1));
                assertTrue(lengths.size() + " reads, asked " + asked, lengths.size() <= 40 + 4096 / asked);
            }
        }
    }

    /**
     * It is another stream, or another part.
     */
    @Test
    public void testOnlyWhereItFailed() throws IOException {
        SeekableInputStream in = open(2 * MIN + 20000);
        assertEquals(4096, read(in, 2 * MIN, 4096));
        assertEquals(MIN, read(in, MIN, 4096));
        assertEquals(MIN, read(in, 3 * MIN, 4096));
        assertEquals(MIN, read(open(Long.MAX_VALUE), 2 * MIN, 4096));
        assertEquals(4096, read(in, 2 * MIN + 4096, 4096));
        assertEquals(1, failures);
    }
}
