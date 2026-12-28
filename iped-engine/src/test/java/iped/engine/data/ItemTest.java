package iped.engine.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.stream.ImageInputStream;

import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.tika.io.TikaInputStream;
import org.junit.Test;

import iped.engine.config.TempFileTaskConfig;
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
        byte[] content = randomContent(32 << 20);
        Item item = createItem(content);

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

    /**
     * The temp file of a closed stream is deleted with the item also when the item
     * had another temp file before, that was lost.
     */
    @Test
    public void testTempFileOfStreamAfterLostTempFile() throws IOException {
        byte[] content = new byte[1 << 20];
        new Random(5).nextBytes(content);
        Item item = newItem(content, new AtomicInteger());

        File lost = item.getTempFile();
        assertTrue(lost.delete());

        File file;
        try (TikaInputStream tis = item.getTikaStream()) {
            file = tis.getFile();
        }
        assertTrue(file.exists());
        assertEquals(file, item.getTempFile());

        item.dispose();
        assertFalse(file.exists());
    }

    /**
     * An item sent back to the processing queue keeps its temp file, be it the one
     * of the item or the one of a stream that is still open.
     */
    @Test
    public void testTempFileIsKeptWhenReEnqueued() throws IOException {
        // no minimum of free space
        Item.setFreeTempSpaceToKeepFiles(0, 0, 0);
        try {
            checkTempFileWhenReEnqueued(true);
        } finally {
            resetFreeTempSpaceToKeepFiles();
        }
    }

    /**
     * Without the configured free space in the temp folder, the temp file of an
     * item sent back to the processing queue is deleted.
     */
    @Test
    public void testTempFileIsDeletedWhenReEnqueuedWithoutFreeSpace() throws IOException {
        // more free space than any volume has
        Item.setFreeTempSpaceToKeepFiles(Long.MAX_VALUE, 0, 0);
        try {
            checkTempFileWhenReEnqueued(false);
        } finally {
            resetFreeTempSpaceToKeepFiles();
        }
    }

    private static void resetFreeTempSpaceToKeepFiles() {
        Item.setFreeTempSpaceToKeepFiles(TempFileTaskConfig.DEFAULT_MIN_FREE_SPACE, TempFileTaskConfig.DEFAULT_MIN_FREE_PERCENT,
                TempFileTaskConfig.DEFAULT_FREE_SPACE_CHECK_INTERVAL);
    }

    private static void checkTempFileWhenReEnqueued(boolean kept) throws IOException {
        byte[] content = new byte[1 << 20];
        new Random(4).nextBytes(content);
        AtomicInteger sourceReads = new AtomicInteger();

        // temp file of the item
        Item item = newItem(content, sourceReads);
        File file = item.getTempFile();
        item.disposeToReEnqueue();
        assertEquals(kept, file.exists());
        item.disposeToReEnqueue();
        assertEquals(kept, file.exists());
        try (TikaInputStream tis = item.getTikaStream()) {
            if (kept) {
                assertEquals(file, tis.getFile());
            }
            assertArrayEquals(content, tis.readAllBytes());
        }
        assertEquals(kept ? 1 : 2, sourceReads.get());
        item.dispose();
        assertFalse(file.exists());

        // temp file of a stream left open, as after the detection of the type
        sourceReads.set(0);
        item = newItem(content, sourceReads);
        file = item.getTikaStream().getFile();
        item.disposeToReEnqueue();
        assertEquals(kept, file.exists());
        if (kept) {
            assertEquals(file, item.getTempFile());
        }
        try (SeekableInputStream sis = item.getSeekableInputStream()) {
            assertArrayEquals(content, sis.readAllBytes());
        }
        assertEquals(kept ? 1 : 2, sourceReads.get());
        item.dispose();
        assertFalse(file.exists());
    }

    /**
     * When a parser asks Tika for a file, Tika still returns its path after the
     * stream is closed. The file is kept as the temp file of the item if the stream
     * read the whole item from its source. Otherwise it was deleted, and the item
     * must create another one.
     */
    @Test
    public void testTempFileAfterTheTikaStreamWasClosed() throws IOException {
        // { item in memory, item with a known length }
        boolean[][] cases = { { true, true }, { false, true }, { false, false } };
        for (boolean[] c : cases) {
            boolean inMemory = c[0], knownLength = c[1];
            // without the length, it is not known if the file has the whole item
            boolean kept = !inMemory && knownLength;
            for (boolean usedWhileParsing : new boolean[] { true, false }) {
                byte[] content = randomContent(50000);
                Item item = createItem(content);
                if (inMemory) {
                    item.cacheDataInMemory();
                }
                if (!knownLength) {
                    item.setLength(null);
                }
                File tikaFile;
                try (TikaInputStream tis = item.getTikaStream()) {
                    tikaFile = tis.getFile();
                    if (usedWhileParsing) {
                        assertEquals(tikaFile, item.getTempFile());
                    }
                }
                assertEquals(kept, tikaFile.exists());
                assertEquals(kept, item.hasTmpFile());
                try (ImageInputStream iis = item.getImageInputStream()) {
                    byte[] read = new byte[content.length];
                    iis.readFully(read);
                    assertArrayEquals(content, read);
                }
                File tempFile = item.getTempFile();
                assertEquals(kept, tikaFile.equals(tempFile));
                assertArrayEquals(content, Files.readAllBytes(tempFile.toPath()));
                item.dispose();
                assertFalse(tempFile.exists());
                assertFalse(tikaFile.exists());
            }
        }
    }

    private static byte[] randomContent(int length) {
        byte[] content = new byte[length];
        new Random(1).nextBytes(content);
        return content;
    }

    private static Item createItem(byte[] content) {
        return newItem(content, new AtomicInteger());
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
