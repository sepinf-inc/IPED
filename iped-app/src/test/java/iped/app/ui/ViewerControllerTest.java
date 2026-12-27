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
}
