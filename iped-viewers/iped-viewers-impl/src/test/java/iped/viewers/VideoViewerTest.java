package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.util.AbstractList;

import javax.swing.SwingUtilities;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.viewers.components.MediaPlayerPanel;

/**
 * Tests that a video is not seen without the filters that were set.
 */
public class VideoViewerTest {

    private final VideoViewer viewer = new VideoViewer(null, null, null);
    // Its viewer of the image with the frames
    private ImageViewer frames;
    // One of the other players, which has the same filters
    private final MediaPlayerPanel player = new MediaPlayerPanel(null, true);
    private String filters = "none";

    @Before
    public void prepare() throws Exception {
        Field field = VideoViewer.class.getDeclaredField("framesViewer");
        field.setAccessible(true);
        frames = (ImageViewer) field.get(viewer);
        player.setFilterListener((gray, blur) -> filters = "gray " + gray + ", blur " + blur);
    }

    @After
    public void dispose() throws Exception {
        frames.applyHighlightFaces = false;
        SwingUtilities.invokeAndWait(() -> {
            MediaPlayerPanel.setFilters(false, false);
            player.dispose();
        });
    }

    /**
     * Whatever fails in the image with the frames when a filter is set, the players get
     * it.
     */
    @Test
    public void testFiltersIfImageFails() throws Exception {
        frames.originalImage = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        frames.image = frames.originalImage;
        frames.applyHighlightFaces = true;
        frames.facesLocations = new AbstractList<>() {
            @Override
            public String get(int index) {
                throw new IndexOutOfBoundsException();
            }

            @Override
            public int size() {
                throw new AssertionError("Expected by the test");
            }
        };
        assertThrows(InvocationTargetException.class,
                () -> SwingUtilities.invokeAndWait(() -> viewer.setBlurFilter(true)));
        assertEquals("gray false, blur true", getFilters());
        assertThrows(InvocationTargetException.class,
                () -> SwingUtilities.invokeAndWait(() -> viewer.setGrayFilter(true)));
        assertEquals("gray true, blur true", getFilters());
    }

    /**
     * Another viewer fails: this one, and those after it, get the filters.
     */
    @Test
    public void testFiltersIfAnotherViewerFails() throws Exception {
        ImageViewer failing = new ImageViewer() {
            @Override
            public void setBlurFilter(boolean enableBlur) {
                throw new IllegalStateException("Expected by the test");
            }

            @Override
            public void setGrayFilter(boolean enableGray) {
                throw new IllegalStateException("Expected by the test");
            }
        };
        ImageViewer last = new ImageViewer();
        MultiViewer viewers = new MultiViewer();
        viewers.addViewer(failing);
        viewers.addViewer(viewer);
        viewers.addViewer(last);
        SwingUtilities.invokeAndWait(() -> viewers.setBlurFilter(true));
        assertEquals("gray false, blur true", getFilters());
        assertTrue(last.applyBlurFilter);
        SwingUtilities.invokeAndWait(() -> viewers.setGrayFilter(true));
        assertEquals("gray true, blur true", getFilters());
        assertTrue(last.applyGrayScale);
    }

    private String getFilters() throws Exception {
        // After what was asked before
        SwingUtilities.invokeAndWait(() -> {
        });
        return filters;
    }
}
