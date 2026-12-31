package iped.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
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
