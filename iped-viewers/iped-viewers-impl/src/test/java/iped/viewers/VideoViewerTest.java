package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.awt.event.ActionEvent;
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

    private static void press(ImageViewer viewer, String command) throws Exception {
        // The buttons do nothing without an image
        viewer.image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        viewer.originalImage = viewer.image;
        SwingUtilities.invokeAndWait(() -> viewer.actionPerformed(new ActionEvent(viewer, 0, command)));
    }

    /**
     * The filters set with the buttons of a viewer, or of a player, hold for all of
     * them: a video is not seen without those set in a picture, nor the reverse.
     */
    @Test
    public void testFiltersAreShared() throws Exception {
        ImageViewer images = new ImageViewer();
        ImageViewer tiffs = new TiffViewer();
        MultiViewer viewers = new MultiViewer();
        viewers.addViewer(images);
        viewers.addViewer(tiffs);
        viewers.addViewer(viewer);

        press(images, "blur-image");
        assertEquals("gray false, blur true", getFilters());
        assertTrue(images.applyBlurFilter && frames.applyBlurFilter && tiffs.applyBlurFilter);

        press(frames, "gray-scale");
        assertEquals("gray true, blur true", getFilters());
        assertTrue(images.applyGrayScale && frames.applyGrayScale && tiffs.applyGrayScale);

        SwingUtilities.invokeAndWait(() -> MediaPlayerPanel.setFilters(true, false));
        assertEquals("gray true, blur false", getFilters());
        assertFalse(images.applyBlurFilter || frames.applyBlurFilter || tiffs.applyBlurFilter);
        assertTrue(images.applyGrayScale && frames.applyGrayScale && tiffs.applyGrayScale);
    }

    /**
     * The type of the photos of Canon cameras is a child of the one of QuickTime.
     */
    @Test
    public void testPhotosAreNotVideos() {
        assertFalse(viewer.isSupportedType("image/x-canon-cr3", true));
        assertTrue(viewer.isSupportedType("video/quicktime", true));
        assertTrue(new ImageViewer().isSupportedType("image/x-canon-cr3", true));
    }

    private String getFilters() throws Exception {
        // After what was asked before
        SwingUtilities.invokeAndWait(() -> {
        });
        return filters;
    }
}
