package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

import iped.viewers.mplayer.FragmentProgram.Plane;
import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * Tests that the image of a frame is the one that the program of
 * {@link VideoShader} draws in a window of the same size.
 */
public class FrameImageTest {

    private static final VideoColors SDR = new VideoColors(1, 1, VideoColors.BT709, VideoColors.LIMITED);
    private static final VideoColors PQ = new VideoColors(9, VideoColors.PQ, VideoColors.BT2020, VideoColors.LIMITED);

    /**
     * @param dataWidth
     *            with the columns that are not of the picture.
     * @return the planes of a picture where each pixel is another color.
     */
    private static byte[] createData(int dataWidth, int dataHeight, int width, int height) {
        byte[] data = new byte[dataWidth * dataHeight * 3 / 2];
        new Random(5).nextBytes(data);
        if (dataWidth != width || dataHeight != height) {
            // The planes of the colors are shown a bit enlarged. What is not of the picture has
            // another color
            for (int i = dataWidth * dataHeight; i < data.length; i++) {
                int index = (i - dataWidth * dataHeight) % (dataWidth * dataHeight / 4);
                boolean inside = index % (dataWidth / 2) < width / 2 && index / (dataWidth / 2) < height / 2;
                data[i] = (byte) (inside ? 90 : 200);
            }
        }
        return data;
    }

    private static Plane[] getPlanes(byte[] data, int dataWidth, int dataHeight, int width, int height) {
        Plane[] planes = new Plane[3];
        int size = dataWidth * dataHeight;
        for (int i = 0; i < 3; i++) {
            int stride = i == 0 ? dataWidth : dataWidth / 2;
            int offset = i == 0 ? 0 : size + (i - 1) * size / 4;
            // As MPlayer does with odd sizes
            int planeWidth = i == 0 ? width : width / 2;
            int planeHeight = i == 0 ? height : height / 2;
            double[] values = new double[planeWidth * planeHeight];
            for (int y = 0; y < planeHeight; y++) {
                for (int x = 0; x < planeWidth; x++) {
                    values[y * planeWidth + x] = (data[offset + y * stride + x] & 0xFF) / 255.0;
                }
            }
            planes[i] = new Plane(planeWidth, planeHeight, values);
        }
        return planes;
    }

    private static void check(int width, int height, double shape, VideoColors colors, int rotation, boolean gray,
            int imageWidth, int imageHeight) {
        int dataWidth = width + width % 2;
        int dataHeight = height + height % 2;
        byte[] data = createData(dataWidth, dataHeight, width, height);
        Picture picture = new Picture(width, height, shape, 8, false);
        BufferedImage image = new FrameImage(data, dataWidth, dataHeight, picture, colors, rotation, gray, true)
                .getImage();
        assertEquals(imageWidth, image.getWidth());
        assertEquals(imageHeight, image.getHeight());
        FragmentProgram program = new FragmentProgram(
                VideoShader.write(picture, colors, new View(rotation, gray, false, 1, 0.5, 0.5)));
        Plane[] planes = getPlanes(data, dataWidth, dataHeight, width, height);
        for (int y = 0; y < imageHeight; y++) {
            for (int x = 0; x < imageWidth; x++) {
                double[] drawn = program.draw(x + 0.5, y + 0.5, imageWidth, imageHeight, false, planes);
                int rgb = image.getRGB(x, y);
                for (int i = 0; i < 3; i++) {
                    int value = rgb >> 16 - 8 * i & 0xFF;
                    assertTrue("Rotation " + rotation + " at " + x + "," + y + ": " + Arrays.toString(drawn) + " "
                            + Integer.toHexString(rgb),
                            Math.abs(value - drawn[i]) < 0.7);
                }
            }
        }
    }

    /**
     * Compares what the image tells that is drawn in a window with what the program
     * draws there.
     */
    private static void checkDrawn(int width, int height, double shape, VideoColors colors, View view, int windowWidth,
            int windowHeight) {
        int dataWidth = width + width % 2;
        int dataHeight = height + height % 2;
        byte[] data = createData(dataWidth, dataHeight, width, height);
        Picture picture = new Picture(width, height, shape, 8, false);
        int[] pixels = new FrameImage(data, dataWidth, dataHeight, picture, colors, view.rotation(), view.gray(), true)
                .draw(windowWidth, windowHeight, view.zoom(), view.centerX(), view.centerY());
        assertEquals(windowWidth * windowHeight, pixels.length);
        int unknown = 0;
        FragmentProgram program = new FragmentProgram(VideoShader.write(picture, colors, view));
        Plane[] planes = getPlanes(data, dataWidth, dataHeight, width, height);
        for (int y = 0; y < windowHeight; y++) {
            for (int x = 0; x < windowWidth; x++) {
                double[] drawn = program.draw(x + 0.5, y + 0.5, windowWidth, windowHeight, false, planes);
                int rgb = pixels[y * windowWidth + x];
                if (rgb == FrameImage.UNKNOWN) {
                    unknown++;
                    continue;
                }
                for (int i = 0; i < 3; i++) {
                    assertEquals(view + " at " + x + "," + y, drawn[i], rgb >> 16 - 8 * i & 0xFF, 0.8);
                }
            }
        }
        // At most those at two opposite edges
        assertTrue(unknown + "", unknown <= 2 * Math.max(windowWidth, windowHeight));
    }

    /**
     * Reduced, enlarged, with bands around it, turned, and just a part of it.
     */
    @Test
    public void testDrawn() {
        int[][] windows = { { 64, 48 }, { 20, 15 }, { 25, 40 }, { 90, 30 }, { 150, 111 }, { 63, 48 } };
        for (int[] window : windows) {
            for (int rotation = 0; rotation < 4; rotation++) {
                checkDrawn(64, 48, 64 / 48.0, SDR, new View(rotation, false, false, 1, 0.5, 0.5), window[0], window[1]);
                checkDrawn(64, 48, 64 / 48.0, SDR, new View(rotation, false, false, 3, 0.3, 0.6), window[0], window[1]);
            }
            checkDrawn(33, 25, 1.7, SDR, new View(1, true, false, 1, 0.5, 0.5), window[0], window[1]);
            checkDrawn(64, 48, 64 / 48.0, PQ, new View(0, false, false, 1, 0.5, 0.5), window[0], window[1]);
        }
        // More points for each pixel
        checkDrawn(2000, 12, 60, SDR, new View(0, false, false, 1, 0.5, 0.5), 300, 5);
        checkDrawn(2000, 12, 60, SDR, new View(0, false, false, 1, 0.5, 0.5), 1300, 22);
    }

    @Test
    public void testRotation() {
        check(16, 8, 2, SDR, 0, false, 16, 8);
        check(16, 8, 2, SDR, 1, false, 8, 16);
        check(16, 8, 2, SDR, 2, false, 16, 8);
        check(16, 8, 2, SDR, 3, false, 8, 16);
    }

    @Test
    public void testColors() {
        check(16, 8, 2, new VideoColors(6, 6, VideoColors.BT601, VideoColors.FULL), 0, false, 16, 8);
        // By its size
        check(16, 8, 2, VideoColors.UNKNOWN, 0, false, 16, 8);
        check(16, 8, 2, SDR, 0, true, 16, 8);
        check(32, 32, 1, PQ, 0, false, 32, 32);
        check(16, 8, 2, PQ, 3, true, 8, 16);
        check(32, 32, 1, new VideoColors(9, VideoColors.HLG, VideoColors.BT2020, VideoColors.LIMITED), 0, false, 32,
                32);
    }

    /**
     * Big pictures shown with their size are not blurred either.
     */
    @Test
    public void testBig() {
        check(1000, 6, 1000 / 6.0, SDR, 0, false, 1000, 6);
        check(2000, 4, 500, SDR, 0, false, 2000, 4);
    }

    /**
     * Pixels that are not square: none of them is lost.
     */
    @Test
    public void testShape() {
        check(16, 8, 3, SDR, 0, false, 24, 8);
        check(16, 8, 3, SDR, 1, false, 8, 24);
        check(16, 8, 1.6, SDR, 0, false, 16, 10);
    }

    /**
     * A file may tell any shape: the image must not take all the memory.
     */
    @Test
    public void testExtremeShape() {
        byte[] data = createData(2000, 2000, 2000, 2000);
        for (double shape : new double[] { 100, 0.01 }) {
            BufferedImage image = new FrameImage(data, 2000, 2000, new Picture(2000, 2000, shape, 8, false), SDR,
                    0, false, true).getImage();
            assertEquals(2000, image.getWidth());
            assertEquals(2000, image.getHeight());
        }
        check(16, 16, 100, SDR, 0, false, 1600, 16);
    }

    /**
     * The shape of the picture was rounded: its pixels are given as they are.
     */
    @Test
    public void testRoundedShape() {
        byte[] data = createData(848, 480, 848, 480);
        Picture exact = new Picture(848, 480, 848 / 480.0, 8, false);
        Picture rounded = new Picture(848, 480, 854 / 480.0, 8, false);
        BufferedImage image = new FrameImage(data, 848, 480, rounded, SDR, 0, false, true).getImage();
        assertEquals(848, image.getWidth());
        assertEquals(480, image.getHeight());
        assertArrayEquals(new FrameImage(data, 848, 480, exact, SDR, 0, false, true).getImage().getRGB(0, 0, 848, 480,
                null,
                0, 848),
                image.getRGB(0, 0, 848, 480, null, 0, 848));
    }

    /**
     * MPlayer can only write an even number of rows and columns.
     */
    @Test
    public void testOdd() {
        check(15, 7, 15 / 7.0, SDR, 0, false, 15, 7);
    }
}
