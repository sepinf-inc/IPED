package iped.engine.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.tika.io.TikaInputStream;
import org.junit.Test;

import iped.io.SeekableInputStream;
import iped.utils.SeekableFileInputStream;
import iped.utils.SeekableInputStreamFactory;

public class ItemTest {

    /**
     * A large stream that was read with rewind enabled is cached on disk, and Tika
     * says it has a file. Once closed, it cannot create that file: the next stream
     * must be read from the source of the item.
     */
    @Test
    public void testTikaStreamAfterTheLastWasClosed() throws IOException {
        byte[] content = new byte[32 << 20];
        new Random(1).nextBytes(content);

        Item item = new Item();
        item.setLength((long) content.length);
        item.setIdInDataSource("id");
        item.setInputStreamFactory(new SeekableInputStreamFactory(null) {
            @Override
            public SeekableInputStream getSeekableInputStream(String identifier) throws IOException {
                return new SeekableFileInputStream(new SeekableInMemoryByteChannel(content));
            }
        });

        try (TikaInputStream tis = item.getTikaStream()) {
            tis.enableRewind();
            tis.readNBytes(content.length / 2);
        }
        try (TikaInputStream tis = item.getTikaStream()) {
            assertArrayEquals(content, tis.readAllBytes());
        }
        try (SeekableInputStream sis = item.getSeekableInputStream()) {
            assertArrayEquals(content, sis.readAllBytes());
        }
    }

    /**
     * The temp file that a stream created with the whole content is kept after the
     * stream is closed: the next streams use it instead of reading the item from
     * its source again. It is deleted when the item is disposed.
     */
    @Test
    public void testTempFileOfClosedStreamIsReused() throws IOException {
        byte[] content = new byte[4 << 20];
        new Random(2).nextBytes(content);
        AtomicInteger sourceReads = new AtomicInteger();
        Item item = newItem(content, sourceReads);

        File file;
        try (TikaInputStream tis = item.getTikaStream()) {
            file = tis.getFile();
        }
        assertTrue(file.exists());
        assertEquals(1, sourceReads.get());

        try (TikaInputStream tis = item.getTikaStream()) {
            assertTrue(tis.hasFile());
            assertEquals(file, tis.getFile());
            assertArrayEquals(content, tis.readAllBytes());
        }
        try (SeekableInputStream sis = item.getSeekableInputStream()) {
            assertArrayEquals(content, sis.readAllBytes());
        }
        assertEquals(file, item.getTempFile());
        assertEquals(1, sourceReads.get());

        item.dispose();
        assertFalse(file.exists());
    }

    /**
     * A stream closed after the item was disposed deletes its temp file.
     */
    @Test
    public void testTempFileOfStreamClosedAfterDispose() throws IOException {
        byte[] content = new byte[1 << 20];
        new Random(3).nextBytes(content);
        Item item = newItem(content, new AtomicInteger());

        TikaInputStream tis = item.getTikaStream();
        File file = tis.getFile();
        assertTrue(file.exists());

        item.dispose();
        tis.close();
        assertFalse(file.exists());
    }

    private static Item newItem(byte[] content, AtomicInteger sourceReads) {
        Item item = new Item();
        item.setLength((long) content.length);
        item.setIdInDataSource("id");
        item.setInputStreamFactory(new SeekableInputStreamFactory(null) {
            @Override
            public SeekableInputStream getSeekableInputStream(String identifier) throws IOException {
                sourceReads.incrementAndGet();
                return new SeekableFileInputStream(new SeekableInMemoryByteChannel(content));
            }
        });
        return item;
    }

}
