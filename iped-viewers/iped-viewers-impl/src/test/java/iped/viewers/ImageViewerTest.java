package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.utils.FileContentSource;

/**
 * Tests that an image is not seen without the filters that were set, also if it
 * is being loaded or something fails.
 */
public class ImageViewerTest {

    private static final Color YELLOW = new Color(250, 240, 10);
    private static final Color RED = new Color(250, 10, 20);

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    /**
     * @return an image with a black half and another one of a color.
     */
    private IStreamSource image(Color color) throws IOException {
        return image(color, "png");
    }

    private IStreamSource image(Color color, String format) throws IOException {
        BufferedImage image = new BufferedImage(600, 400, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(color);
        g.fillRect(300, 0, 300, 400);
        g.dispose();
        File file = folder.newFile();
        assertTrue(ImageIO.write(image, format, file));
        return new FileContentSource(file);
    }

    /**
     * An image of which one of the streams that are opened is not given at once.
     */
    private static final class SlowSource implements IStreamSource {
        private final IStreamSource source;
        private final int slow;
        private int opened;
        final CountDownLatch asked = new CountDownLatch(1);
        final CountDownLatch given = new CountDownLatch(1);

        SlowSource(IStreamSource source, int slow) {
            this.source = source;
            this.slow = slow;
        }

        @Override
        public SeekableInputStream getSeekableInputStream() throws IOException {
            if (++opened == slow) {
                asked.countDown();
                await(given);
            }
            return source.getSeekableInputStream();
        }

        @Override
        public SeekableByteChannel getSeekableByteChannel() throws IOException {
            return source.getSeekableByteChannel();
        }

        @Override
        public File getTempFile() throws IOException {
            return source.getTempFile();
        }
    }

    /**
     * Where the faces are, for something to happen when they are drawn in the image.
     */
    private static List<String> faces(Runnable action) {
        return new AbstractList<>() {
            @Override
            public String get(int index) {
                throw new IndexOutOfBoundsException();
            }

            @Override
            public int size() {
                action.run();
                return 0;
            }
        };
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void load(ImageViewer viewer, IStreamSource source) {
        Thread loader = new Thread(() -> viewer.loadFile(source, null));
        loader.start();
        try {
            loader.join(10000);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        assertTrue(!loader.isAlive());
    }

    /**
     * @return what is seen after all that was asked until now was done.
     */
    private static String getSeen(ImageViewer viewer) throws Exception {
        String[] seen = new String[1];
        for (int i = 0; i < 2; i++) {
            SwingUtilities.invokeAndWait(() -> seen[0] = describe(viewer.imagePanel.getImage()));
        }
        return seen[0];
    }

    private static String describe(BufferedImage image) {
        if (image == null) {
            return "nothing";
        }
        int y = image.getHeight() / 2;
        int step = 0;
        for (int x = 1; x < image.getWidth(); x++) {
            step = Math.max(step, Math.abs(new Color(image.getRGB(x, y)).getRed()
                    - new Color(image.getRGB(x - 1, y)).getRed()));
        }
        Color color = new Color(image.getRGB(image.getWidth() - 1, y));
        String name = color.getRed() == color.getBlue() ? "gray" : color.getGreen() > 100 ? "yellow" : "red";
        return (step < 100 ? "blurred " : "sharp ") + name;
    }

    /**
     * Whatever is being read when a filter is set, the image is shown with it.
     */
    @Test
    public void testFiltersWhileLoading() throws Exception {
        IStreamSource image = image(YELLOW);
        int streams = 0;
        for (boolean blur : new boolean[] { true, false }) {
            for (int slow = 1;; slow++) {
                ImageViewer viewer = new ImageViewer();
                SlowSource source = new SlowSource(image, slow);
                Thread loader = new Thread(() -> viewer.loadFile(source, null));
                loader.start();
                while (loader.isAlive() && !source.asked.await(5, TimeUnit.MILLISECONDS)) {
                    // Until it is asked, or all was read
                }
                if (source.asked.getCount() > 0) {
                    break;
                }
                streams = Math.max(streams, slow);
                SwingUtilities.invokeAndWait(() -> {
                    if (blur) {
                        viewer.setBlurFilter(true);
                    } else {
                        viewer.setGrayFilter(true);
                    }
                });
                // Not until all of it was read
                assertEquals("Stream " + slow, "nothing", getSeen(viewer));
                source.given.countDown();
                loader.join();
                assertEquals("Stream " + slow, blur ? "blurred yellow" : "sharp gray", getSeen(viewer));
            }
        }
        // Its size, the image, its orientation and its comment
        assertEquals(4, streams);
    }

    /**
     * The image was made without the blur, but it is not seen: the blur was switched on
     * before.
     */
    @Test
    public void testNotSeenWithoutBlur() throws Exception {
        ImageViewer viewer = new ImageViewer();
        IStreamSource image = image(YELLOW);
        CountDownLatch busy = new CountDownLatch(1);
        List<String> seen = new ArrayList<>();
        SwingUtilities.invokeLater(() -> await(busy));
        SwingUtilities.invokeLater(() -> viewer.setBlurFilter(true));
        load(viewer, image);
        SwingUtilities.invokeLater(() -> seen.add(describe(viewer.imagePanel.getImage())));
        busy.countDown();
        assertEquals("blurred yellow", getSeen(viewer));
        assertEquals(List.of("nothing"), seen);
    }

    /**
     * They are loaded in another way, with the filters that are set before.
     */
    @Test
    public void testTiffImages() throws Exception {
        // The pages are made for the screen
        assumeFalse(GraphicsEnvironment.isHeadless());
        IStreamSource image = image(YELLOW, "tiff");
        for (boolean blur : new boolean[] { false, true }) {
            for (boolean gray : new boolean[] { false, true }) {
                TiffViewer viewer = new TiffViewer();
                SwingUtilities.invokeAndWait(() -> {
                    viewer.setBlurFilter(blur);
                    viewer.setGrayFilter(gray);
                });
                viewer.loadFile(image, null);
                for (int i = 0; i < 1000 && viewer.imagePanel.getImage() == null; i++) {
                    Thread.sleep(10);
                }
                assertEquals((blur ? "blurred " : "sharp ") + (gray ? "gray" : "yellow"), getSeen(viewer));
            }
        }
    }

    /**
     * While an image is made again with a filter, another one is loaded.
     */
    @Test
    public void testAnotherLoadedMeanwhile() throws Exception {
        ImageViewer viewer = new ImageViewer();
        load(viewer, image(YELLOW));
        assertEquals("sharp yellow", getSeen(viewer));
        IStreamSource next = image(RED);
        viewer.applyHighlightFaces = true;
        viewer.facesLocations = faces(() -> load(viewer, next));
        SwingUtilities.invokeAndWait(() -> viewer.setBlurFilter(true));
        assertEquals("blurred red", getSeen(viewer));
    }

    /**
     * An image that can't be shown with the filters is not seen, and the other viewers
     * get them.
     */
    @Test
    public void testFailure() throws Exception {
        ImageViewer viewer = new ImageViewer();
        ImageViewer other = new ImageViewer();
        MultiViewer viewers = new MultiViewer();
        viewers.addViewer(viewer);
        viewers.addViewer(other);
        load(viewer, image(YELLOW));
        assertEquals("sharp yellow", getSeen(viewer));
        viewer.applyHighlightFaces = true;
        viewer.facesLocations = faces(() -> {
            throw new IllegalStateException("Expected by the test");
        });
        SwingUtilities.invokeAndWait(() -> viewers.setBlurFilter(true));
        assertEquals("nothing", getSeen(viewer));
        SwingUtilities.invokeAndWait(() -> viewers.setGrayFilter(true));
        viewer.facesLocations = null;
        load(other, image(RED));
        assertEquals("blurred gray", getSeen(other));
        SwingUtilities.invokeAndWait(() -> viewers.setGrayFilter(false));
        assertEquals("blurred yellow", getSeen(viewer));
    }
}
