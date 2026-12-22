package iped.engine.data;

import static org.junit.Assert.assertArrayEquals;

import java.io.IOException;
import java.util.Random;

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

}
