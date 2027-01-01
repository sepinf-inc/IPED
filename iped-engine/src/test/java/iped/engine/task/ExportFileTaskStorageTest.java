package iped.engine.task;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import javax.imageio.ImageIO;

import org.apache.commons.codec.digest.DigestUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.configuration.Configurable;
import iped.data.IItem;
import iped.engine.config.ConfigurationManager;
import iped.engine.data.CaseData;
import iped.engine.data.Item;
import iped.exception.IPEDException;
import iped.utils.tika.SyncMetadata;

/**
 * SQLite rolls back the whole transaction when the disk is full, so the items
 * already inserted and not committed yet are lost, not only the current one. The
 * processing must not go on as if they were stored.
 */
public class ExportFileTaskStorageTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    /** Hash of an item of the first storage */
    private static final String HASH = "00000000000000000000000000000000";

    private final Random random = new Random(3046);

    private File output;
    private ExportFileTask task;

    @Before
    public void setUp() throws Exception {
        output = folder.newFolder("iped");
        task = new ExportFileTask();
        task.output = output;
    }

    @After
    public void tearDown() throws Exception {
        for (int i = 0; i < 16; i++) {
            connection(i).close();
        }
    }

    private Connection connection(int storage) {
        return ExportFileTask.getSQLiteStorageCon(output, new byte[] { (byte) (storage << 4) });
    }

    /** Content that does not compress, stored in the first storage */
    private byte[] content(int size) {
        byte[] bytes = new byte[size];
        do {
            random.nextBytes(bytes);
        } while (DigestUtils.md5(bytes)[0] >> 4 != 0);
        return bytes;
    }

    private Item insert(byte[] content) throws Exception {
        Item item = new Item();
        task.insertIntoStorage(item, content, content.length);
        return item;
    }

    private Item extract(InputStream stream) throws Exception {
        ConfigurationManager.createInstance(null);
        task.caseData = new CaseData();
        Item item = new Item();
        item.setMetadata(new SyncMetadata());
        task.extractFile(stream, item, null);
        return item;
    }

    /** Like an entry of a ZIP with password, or the damaged part of a file */
    private static InputStream unreadable() {
        return new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("unreadable");
            }
        };
    }

    private static byte[] read(Item item) throws Exception {
        try (InputStream is = item.getSeekableInputStream()) {
            return is.readAllBytes();
        }
    }

    /** Item.setThumb() only accepts valid images */
    private byte[] noiseImage() throws Exception {
        BufferedImage img = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < 256 * 256; i++) {
            img.setRGB(i % 256, i / 256, random.nextInt());
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    /** Uses only the methods that access the storages */
    private ThumbTask thumbTask() {
        ThumbTask thumbTask = new ThumbTask() {
            @Override
            public List<Configurable<?>> getConfigurables() {
                return Collections.emptyList();
            }

            @Override
            public void init(ConfigurationManager configurationManager) {
            }

            @Override
            public void finish() {
            }

            @Override
            protected void process(IItem evidence) {
            }
        };
        thumbTask.output = output;
        return thumbTask;
    }

    /** Simulates a full disk, the error is the same SQLITE_FULL */
    private void setMaxPages(int pages) throws Exception {
        try (Statement st = connection(0).createStatement()) {
            st.execute("PRAGMA max_page_count=" + pages);
        }
    }

    @Test
    public void testStoredItemsAreRead() throws Exception {
        byte[] a = content(10_000);
        byte[] b = content(10_000);
        Item itemA = insert(a);
        ExportFileTask.commitStorage(output);
        Item itemB = insert(b);
        ExportFileTask.commitStorage(output);
        assertArrayEquals(a, read(itemA));
        assertArrayEquals(b, read(itemB));
    }

    @Test
    public void testUnreadableContentIsNotAnEmptyFile() throws Exception {
        assertNull(extract(unreadable()).getLength());
        assertEquals(Long.valueOf(0), extract(InputStream.nullInputStream()).getLength());
    }

    @Test
    public void testReadablePartOfADamagedFileIsKept() throws Exception {
        byte[] start = content(10_000);
        Item item = extract(new SequenceInputStream(new ByteArrayInputStream(start), unreadable()));
        assertArrayEquals(start, read(item));
    }

    @Test
    public void testDiskFullIsAFatalError() throws Exception {
        insert(content(10_000));
        ExportFileTask.commitStorage(output);
        setMaxPages(20);
        IPEDException e = assertThrows(IPEDException.class, () -> insert(content(200_000)));
        assertTrue(e.getMessage(), e.getMessage().contains("Not enough space"));
    }

    @Test
    public void testDiskFullStoringThumb() throws Exception {
        connection(0);
        ExportFileTask.commitStorage(output);
        setMaxPages(20);
        ThumbTask thumbTask = thumbTask();
        Item item = new Item();
        item.setHash(HASH);
        item.setThumb(noiseImage());
        assertTrue(item.getThumb().length > 100_000);
        assertThrows(IPEDException.class, () -> thumbTask.saveThumb(item, null));
        // same connection and transaction of the contents
        assertThrows(IPEDException.class, () -> ExportFileTask.commitStorage(output));
    }

    @Test
    public void testItemsLostInRollbackAreNotCommitted() throws Exception {
        insert(content(10_000));
        ExportFileTask.commitStorage(output);

        insert(content(10_000)); // not committed yet
        setMaxPages(20);
        assertThrows(Exception.class, () -> insert(content(200_000)));
        // the rollback released space, or the user did it: smaller items fit again
        try {
            insert(content(1_000));
        } catch (IPEDException e) {
            // no more items are accepted
        }
        // the index must not be committed with items whose content was lost
        assertThrows(Exception.class, () -> ExportFileTask.commitStorage(output));
    }

    @Test
    public void testFirstErrorIsNotHiddenByMissingTable() throws Exception {
        connection(0);
        setMaxPages(20);
        assertThrows(Exception.class, () -> insert(content(200_000)));
        // was "no such table: t1", see #3046
        IPEDException e = assertThrows(IPEDException.class, () -> insert(content(1_000)));
        assertTrue(e.getMessage(), e.getMessage().contains("Not enough space"));
    }

    @Test
    public void testFirstErrorIsNotHiddenReadingThumb() throws Exception {
        connection(0);
        setMaxPages(20);
        assertThrows(Exception.class, () -> insert(content(200_000)));
        Item item = new Item();
        item.setHash(HASH);
        // was "no such table: thumbs"
        IPEDException e = assertThrows(IPEDException.class, () -> thumbTask().hasThumb(item, null));
        assertTrue(e.getMessage(), e.getMessage().contains("Not enough space"));
    }
}
