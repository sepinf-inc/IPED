package iped.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import org.junit.Test;

public class RandomFilterInputStreamTest {

    // several times the size of the blocks that are tested
    private static final int BLOCK = 512 * 1024;

    /** Blocks of text and of random bytes, one after the other. */
    private static byte[] createContent() {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        Random random = new Random(7);
        byte[] text = "a line of text that is easy to compress\n".getBytes(StandardCharsets.US_ASCII);
        byte[] noise = new byte[BLOCK];
        for (int i = 0; i < 6; i++) {
            if (i % 2 == 0) {
                for (int written = 0; written < BLOCK; written += text.length) {
                    content.write(text, 0, text.length);
                }
            } else {
                random.nextBytes(noise);
                content.write(noise, 0, noise.length);
            }
        }
        return content.toByteArray();
    }

    /**
     * A source that returns at most a number of bytes in each read, like a stream
     * that reads an evidence, and not all bytes asked for, like a file.
     */
    private static InputStream shortReads(byte[] content, int maxBytesPerRead) {
        return new ByteArrayInputStream(content) {
            @Override
            public synchronized int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(len, maxBytesPerRead));
            }

            @Override
            public synchronized int available() {
                return 0;
            }
        };
    }

    private static byte[] filter(byte[] content, int maxBytesPerRead, double[] compressRatio) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (RandomFilterInputStream in = new RandomFilterInputStream(shortReads(content, maxBytesPerRead))) {
            byte[] buf = new byte[64 * 1024];
            int read;
            // 0 is returned when a random block is skipped
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            compressRatio[0] = in.getCompressRatio();
        }
        return out.toByteArray();
    }

    /**
     * The same content gives the same result, no matter how many bytes each read
     * of the source returns.
     */
    @Test
    public void testResultDoesNotDependOnTheSizeOfTheReads() throws IOException {
        byte[] content = createContent();
        double[] expectedRatio = new double[1];
        byte[] expected = filter(content, Integer.MAX_VALUE, expectedRatio);

        // random blocks were skipped, the text was not
        assertTrue(expected.length < content.length * 3 / 4);
        assertTrue(expected.length >= content.length / 2);

        for (int maxBytesPerRead : new int[] { 128 * 1024, 64 * 1024, 32 * 1024, 8191, 1000, 1 }) {
            double[] ratio = new double[1];
            byte[] filtered = filter(content, maxBytesPerRead, ratio);
            assertArrayEquals(maxBytesPerRead + " bytes per read", expected, filtered);
            assertEquals(maxBytesPerRead + " bytes per read", expectedRatio[0], ratio[0], 0);
        }
    }

    private static byte[] createText(int size) {
        byte[] text = new byte[size];
        for (int i = 0; i < size; i++) {
            text[i] = (byte) ('a' + (i * 7 + i / 100) % 20);
        }
        return text;
    }

    /** Reads with a buffer of the given size, or byte by byte if it is 0. */
    private static byte[] readWithBuffer(byte[] content, int bufSize) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (RandomFilterInputStream in = new RandomFilterInputStream(new ByteArrayInputStream(content))) {
            if (bufSize == 0) {
                int b;
                while ((b = in.read()) != -1) {
                    out.write(b);
                }
            } else {
                byte[] buf = new byte[bufSize];
                int read;
                while ((read = in.read(buf)) != -1) {
                    out.write(buf, 0, read);
                }
            }
        }
        return out.toByteArray();
    }

    /**
     * The same content gives the same result, no matter the size of the reads of
     * the caller. A read that ended 1 KiB before the end of a block lost that end.
     */
    @Test
    public void testResultDoesNotDependOnTheSizeOfTheReadsOfTheCaller() throws IOException {
        byte[] content = createContent();
        byte[] expected = readWithBuffer(content, 64 * 1024);
        assertTrue(expected.length < content.length * 3 / 4);
        for (int bufSize : new int[] { 128 * 1024, 8192, 1024, 1000, 1, 0 }) {
            assertArrayEquals("buffer of " + bufSize + " bytes", expected, readWithBuffer(content, bufSize));
        }
    }

    /** Data that is not random is returned whole, bytes above 127 included. */
    @Test
    public void testTextIsNotLost() throws IOException {
        byte[] content = createText(300 * 1024 + 123);
        content[70000] = (byte) 0xFF;
        content[70001] = (byte) 0x80;
        for (int bufSize : new int[] { 64 * 1024, 8192, 1024, 1, 0 }) {
            assertArrayEquals("buffer of " + bufSize + " bytes", content, readWithBuffer(content, bufSize));
        }
    }

    /** A stream shorter than a block is not changed. */
    @Test
    public void testSmallStream() throws IOException {
        byte[] content = new byte[20000];
        new Random(3).nextBytes(content);
        for (int maxBytesPerRead : new int[] { Integer.MAX_VALUE, 1000 }) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (RandomFilterInputStream in = new RandomFilterInputStream(shortReads(content, maxBytesPerRead))) {
                byte[] buf = new byte[4096];
                int read;
                while ((read = in.read(buf)) != -1) {
                    out.write(buf, 0, read);
                }
                assertEquals(null, in.getCompressRatio());
            }
            assertArrayEquals(content, out.toByteArray());
        }
    }
}
