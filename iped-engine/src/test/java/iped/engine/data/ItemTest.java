package iped.engine.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Random;

import javax.imageio.stream.ImageInputStream;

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
     * When a parser asks Tika for a file, it is deleted when the stream is closed,
     * but Tika still returns its path. The item must create another one.
     */
    @Test
    public void testTempFileAfterTheTikaFileWasDeleted() throws IOException {
        for (boolean inMemory : new boolean[] { true, false }) {
            for (boolean usedWhileParsing : new boolean[] { true, false }) {
                byte[] content = randomContent(50000);
                Item item = createItem(content);
                if (inMemory) {
                    item.cacheDataInMemory();
                }
                File tikaFile;
                try (TikaInputStream tis = item.getTikaStream()) {
                    tikaFile = tis.getFile();
                    if (usedWhileParsing) {
                        assertEquals(tikaFile, item.getTempFile());
                    }
                }
                assertFalse(tikaFile.exists());
                assertFalse(item.hasTmpFile());
                try (ImageInputStream iis = item.getImageInputStream()) {
                    byte[] read = new byte[content.length];
                    iis.readFully(read);
                    assertArrayEquals(content, read);
                }
                File tempFile = item.getTempFile();
                assertArrayEquals(content, Files.readAllBytes(tempFile.toPath()));
                item.dispose();
                assertFalse(tempFile.exists());
            }
        }
    }

    private static byte[] randomContent(int length) {
        byte[] content = new byte[length];
        new Random(1).nextBytes(content);
        return content;
    }

    private static Item createItem(byte[] content) {
        Item item = new Item();
        item.setLength((long) content.length);
        item.setIdInDataSource("id");
        item.setInputStreamFactory(new SeekableInputStreamFactory(null) {
            @Override
            public SeekableInputStream getSeekableInputStream(String identifier) throws IOException {
                return new SeekableFileInputStream(new SeekableInMemoryByteChannel(content));
            }
        });
        return item;
    }

}
