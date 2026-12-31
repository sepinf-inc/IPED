package iped.app.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

import iped.engine.data.Item;
import iped.engine.preview.PreviewInputStreamFactory;
import iped.utils.FileInputStreamFactory;

public class ViewerControllerTest {

    /**
     * What is given in place of the content of the items of a report with only the
     * thumbs, see IndexItem.getItem().
     */
    @Test
    public void testHasContent() {
        File folder = new File(System.getProperty("java.io.tmpdir")).getAbsoluteFile();
        File frames = new File(folder, "frames.jpg");
        Item item = new Item();
        item.setInputStreamFactory(new FileInputStreamFactory(folder.toPath()));
        item.setIdInDataSource("video.mp4");
        item.setViewFile(frames);
        assertTrue(ViewerController.hasContent(item));

        // The file with the frames
        item.setInputStreamFactory(new FileInputStreamFactory(frames.toPath()));
        item.setIdInDataSource("");
        assertFalse(ViewerController.hasContent(item));

        // The frames in the database
        item.setViewFile(null);
        item.setInputStreamFactory(new PreviewInputStreamFactory(folder.toURI()));
        assertFalse(ViewerController.hasContent(item));

        // Nothing
        item.setInputStreamFactory(null);
        item.setIdInDataSource(null);
        assertFalse(ViewerController.hasContent(item));
    }

    private static Item item(int id, String path, File source, String idInDataSource) {
        Item item = new Item();
        item.setId(id);
        item.setPath(path);
        if (source != null) {
            item.setInputStreamFactory(new FileInputStreamFactory(source.toPath()));
        }
        item.setIdInDataSource(idInDataSource);
        return item;
    }

    /**
     * Two reports of a case opened together: they have the same evidence, and each
     * one numbers its items.
     */
    @Test
    public void testIsSameItem() {
        File folder = new File(System.getProperty("java.io.tmpdir")).getAbsoluteFile();
        File first = new File(folder, "report1");
        File second = new File(folder, "report2");
        Item item = item(60, "phone/a.mp4", second, "a.mp4");
        assertTrue(ViewerController.isSameItem(item(60, "phone/a.mp4", second, "a.mp4"), item));
        assertFalse(ViewerController.isSameItem(item(60, "phone/b.flv", first, "b.flv"), item));
        assertFalse(ViewerController.isSameItem(item(60, "phone/a.mp4", first, "a.mp4"), item));
        assertFalse(ViewerController.isSameItem(item(61, "phone/a.mp4", second, "a.mp4"), item));

        // Not exported in one of them
        Item missing = item(60, "phone/a.mp4", null, null);
        assertFalse(ViewerController.isSameItem(missing, item));
        assertFalse(ViewerController.isSameItem(item, missing));
        assertTrue(ViewerController.isSameItem(item(60, "phone/a.mp4", null, null), missing));
    }
}
