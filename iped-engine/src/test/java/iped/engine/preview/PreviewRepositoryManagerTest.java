package iped.engine.preview;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.data.Item;
import iped.engine.task.HashTask;
import iped.utils.HashValue;

public class PreviewRepositoryManagerTest {

    private static final String DB_FILE = "previews.mv.db";

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testReadOnlyWithoutDatabase() throws Exception {
        // cases without any preview do not have the database file
        File folder = tempFolder.newFolder();
        PreviewKey key = new PreviewKey(new byte[] { 1, 2, 3, 4 });

        PreviewRepositoryManager.configureReadOnly(folder);
        try {
            PreviewRepository repo = PreviewRepositoryManager.get(folder);
            assertFalse(repo.previewExists(key));
            assertFalse(repo.consumePreview(key, is -> {
            }));
            assertFalse(new File(folder, DB_FILE).exists());
        } finally {
            PreviewRepositoryManager.close(folder);
        }
    }

    @Test
    public void testDeletePreviewsOfOldItems() throws Exception {
        File folder = tempFolder.newFolder();
        PreviewRepositoryManager.configureWritable(folder);
        try {
            PreviewRepositoryManager.deletePreviewsOfOldItems(folder, 1);
            assertFalse(new File(folder, DB_FILE).exists());

            PreviewRepository repo = PreviewRepositoryManager.get(folder);
            byte[] md5 = new byte[16];
            Arrays.fill(md5, (byte) -1);
            PreviewKey[] keys = { new PreviewKey(3), new PreviewKey(300), new PreviewKey(301), new PreviewKey(70000), new PreviewKey(md5) };
            for (PreviewKey key : keys) {
                Item item = new Item();
                if (key.getBytes().length == Integer.BYTES) {
                    item.setId(ByteBuffer.wrap(key.getBytes()).getInt());
                } else {
                    item.setExtraAttribute(HashTask.HASH.MD5.toString(), new HashValue(md5).toString());
                }
                assertEquals(key, PreviewKey.create(item));
                repo.storeRawPreview(item, new ByteArrayInputStream(new byte[1]));
            }

            PreviewRepositoryManager.deletePreviewsOfOldItems(folder, 301);
            for (int i = 0; i < keys.length; i++) {
                assertEquals(i != 2 && i != 3, repo.previewExists(keys[i]));
            }
        } finally {
            PreviewRepositoryManager.close(folder);
        }
    }

    @Test
    public void testReadOnlyWithDatabase() throws Exception {
        File folder = tempFolder.newFolder();
        Item item = new Item();
        item.setId(7);
        PreviewKey key = PreviewKey.create(item);
        PreviewKey otherKey = new PreviewKey(new byte[] { 5, 6, 7, 8 });
        byte[] data = "preview".getBytes("UTF-8");

        PreviewRepositoryManager.configureWritable(folder);
        try {
            PreviewRepositoryManager.get(folder).storeRawPreview(item, new ByteArrayInputStream(data));
        } finally {
            PreviewRepositoryManager.close(folder);
        }
        assertTrue(new File(folder, DB_FILE).exists());

        PreviewRepositoryManager.configureReadOnly(folder);
        try {
            PreviewRepository repo = PreviewRepositoryManager.get(folder);
            assertTrue(repo.previewExists(key));
            assertFalse(repo.previewExists(otherKey));
            AtomicReference<String> read = new AtomicReference<>();
            assertTrue(repo.consumePreview(key, is -> read.set(new String(is.readAllBytes(), "UTF-8"))));
            assertTrue("preview".equals(read.get()));
        } finally {
            PreviewRepositoryManager.close(folder);
        }
    }
}
