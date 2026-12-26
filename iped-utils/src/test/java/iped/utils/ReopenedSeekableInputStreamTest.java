package iped.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

public class ReopenedSeekableInputStreamTest {

    private static final int SIZE = 300000;

    private int opened;
    private int closed;

    private ReopenedSeekableInputStream create(byte[] content, long size) {
        return new ReopenedSeekableInputStream(() -> {
            opened++;
            return new ByteArrayInputStream(content) {
                @Override
                public void close() {
                    closed++;
                }
            };
        }, size);
    }

    private static byte[] createContent() {
        byte[] content = new byte[SIZE];
        new Random(1).nextBytes(content);
        return content;
    }

    private static void check(ReopenedSeekableInputStream in, byte[] content, int position, int length)
            throws IOException {
        in.seek(position);
        assertArrayEquals(Arrays.copyOfRange(content, position, position + length), in.readNBytes(length));
    }

    @Test
    public void testSeeks() throws IOException {
        byte[] content = createContent();
        try (ReopenedSeekableInputStream in = create(content, SIZE)) {
            assertEquals(SIZE, in.size());
            assertEquals(0, opened);
            // As a video whose index is at its end
            check(in, content, 0, 1000);
            check(in, content, SIZE - 5000, 5000);
            assertEquals(-1, in.read());
            assertEquals(1, opened);
            check(in, content, 1000, 100000);
            assertEquals(2, opened);
            // Forwards: none is opened again
            check(in, content, 150000, 10);
            check(in, content, SIZE - 10, 10);
            assertEquals(2, opened);
            Random random = new Random(2);
            for (int i = 0; i < 50; i++) {
                check(in, content, random.nextInt(SIZE - 1000), 1000);
            }
            in.seek(10);
            assertEquals(5, in.skip(5));
            assertEquals(15, in.position());
            assertEquals(content[15] & 0xff, in.read());
            assertEquals(SIZE - 16, in.skip(SIZE));
        }
        assertEquals(opened, closed);
    }

    /**
     * A position far ahead is reached in steps, without opening the content again.
     */
    @Test
    public void testApproach() throws IOException {
        long size = 40 << 20;
        long[] read = new long[1];
        try (ReopenedSeekableInputStream in = new ReopenedSeekableInputStream(() -> {
            opened++;
            return new InputStream() {
                private long position;

                @Override
                public int read() {
                    return position < size ? (int) (position++ * 31 >> 3) & 0xFF : -1;
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    int n = (int) Math.min(len, size - position);
                    for (int i = 0; i < n; i++) {
                        b[off + i] = (byte) read();
                    }
                    read[0] += Math.max(0, n);
                    return n <= 0 ? -1 : n;
                }
            };
        }, size)) {
            assertEquals(0, in.read());
            long position = 30 << 20;
            int step = ReopenedSeekableInputStream.APPROACH_STEP;
            int steps = 0;
            long left;
            while ((left = in.approach(position)) > 0) {
                steps++;
                assertEquals(position - 1 - (long) steps * step, left);
                assertTrue(read[0] + " bytes read", read[0] <= 1 + (long) steps * step);
                // Where it was, until it is told to go there
                assertEquals(1, in.position());
            }
            // It started at 1, and the last one gets there
            assertEquals((position - 2) / step, steps);
            in.seek(position);
            assertEquals((int) (position * 31 >> 3) & 0xFF, in.read());
            assertEquals(1, opened);
            // Nothing to wait for
            assertEquals(0, in.approach(position + 1));
            assertEquals(0, in.approach(size));
            // As part of another one
            LimitedSeekableInputStream part = new LimitedSeekableInputStream(in, 1000, size - 1000);
            assertTrue(part.approach(position + step + 5000) > 0);
            assertEquals(0, part.approach(position + step + 5000));
        }
    }

    @Test
    public void testContentShorterThanExpected() throws IOException {
        byte[] content = createContent();
        try (ReopenedSeekableInputStream in = create(content, SIZE + 1000)) {
            check(in, content, SIZE - 10, 10);
            assertEquals(-1, in.read());
            in.seek(SIZE + 500);
            assertEquals(-1, in.read());
            check(in, content, 5, 10);
        }
    }

    @Test
    public void testClosed() throws IOException {
        ReopenedSeekableInputStream in = create(createContent(), SIZE);
        in.read();
        in.close();
        in.close();
        assertEquals(1, closed);
        assertThrows(IOException.class, in::read);
    }
}
