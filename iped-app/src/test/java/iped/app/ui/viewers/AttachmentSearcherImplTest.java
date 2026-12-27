package iped.app.ui.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import java.io.File;

import org.junit.Test;

import iped.data.IItem;
import iped.engine.data.Item;
import iped.utils.FileInputStreamFactory;

public class AttachmentSearcherImplTest {

    private static Item item(boolean content) {
        Item item = new Item();
        if (content) {
            item.setInputStreamFactory(
                    new FileInputStreamFactory(new File(System.getProperty("java.io.tmpdir")).toPath()));
            item.setIdInDataSource("video.mp4");
        }
        return item;
    }

    private static IItem first(IItem... items) {
        return AttachmentSearcherImpl.firstWithContent(items.length, i -> items[i]);
    }

    /**
     * Copies of a file, some of them in a report with only the thumbs.
     */
    @Test
    public void testFirstWithContent() {
        Item exported = item(true);
        Item notExported = item(false);
        assertNull(first());
        assertSame(exported, first(exported, item(true)));
        assertSame(exported, first(notExported, item(false), exported, item(true)));
        assertSame(notExported, first(notExported, item(false)));

        // One that could not be loaded
        assertSame(exported, first(null, notExported, exported));
    }

    /**
     * No more items than needed are loaded.
     */
    @Test
    public void testItemsLoaded() {
        Item exported = item(true);
        assertSame(exported, AttachmentSearcherImpl.firstWithContent(3, i -> {
            if (i > 1) {
                fail();
            }
            return i == 1 ? exported : item(false);
        }));

        int[] loaded = new int[1];
        AttachmentSearcherImpl.firstWithContent(1_000_000, i -> {
            loaded[0]++;
            return item(false);
        });
        assertEquals(AttachmentSearcherImpl.MAX_COPIES, loaded[0]);
    }
}
