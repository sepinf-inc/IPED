package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

import iped.viewers.mplayer.FragmentProgram.Plane;
import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * Tests what the programs written draw, by running them without a graphics card.
 */
public class VideoShaderTest {

    private static final int WIDTH = 64;
    private static final int HEIGHT = 32;

    private static final VideoColors SDR = new VideoColors(1, 1, VideoColors.BT709, VideoColors.LIMITED);

    private static final Plane[] WHITE = plain(235, 128, 128, 255);

    /**
     * @return planes of 8 bits with the same color, of a picture 2 to 1.
     */
    private static Plane[] plain(double y, double u, double v, double max) {
        Plane[] planes = new Plane[3];
        double[] values = { y, u, v };
        for (int i = 0; i < 3; i++) {
            int width = i == 0 ? WIDTH : WIDTH / 2;
            int height = i == 0 ? HEIGHT : HEIGHT / 2;
            double[] data = new double[width * height];
            Arrays.fill(data, values[i] / max);
            planes[i] = new Plane(width, height, data);
        }
        return planes;
    }

    /**
     * @return a picture without colors where red, green and blue are the position,
     *         from 0 to 255.
     */
    private static Plane[] ramp(boolean horizontal) {
        Plane[] planes = plain(0, 128, 128, 255);
        double[] data = planes[0].values();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double position = horizontal ? (x + 0.5) / WIDTH : (y + 0.5) / HEIGHT;
                data[y * WIDTH + x] = (16 + 219 * position) / 255;
            }
        }
        return planes;
    }

    private static Picture picture(int bits) {
        return new Picture(WIDTH, HEIGHT, 2, bits, false);
    }

    /**
     * Draws a pixel of a window of 400x400, where the picture is 400x200, or 200x400
     * when turned.
     *
     * @param x
     *            from 0 to 1.
     */
    private static double[] draw(Picture picture, VideoColors colors, View view, double x, double y, Plane... planes) {
        return new FragmentProgram(VideoShader.write(picture, colors, view)).draw(x * 400, y * 400, 400, 400,
                picture.flipped(), planes);
    }

    private static void assertColor(double red, double green, double blue, double[] color, double delta) {
        assertArrayEquals(new double[] { red, green, blue }, color, delta);
    }

    @Test
    public void testPosition() {
        View view = View.NORMAL;
        // At the middle of the window, from its left to its right
        assertColor(64, 64, 64, draw(picture(8), SDR, view, 0.25, 0.5, ramp(true)), 1);
        assertColor(191, 191, 191, draw(picture(8), SDR, view, 0.75, 0.5, ramp(true)), 1);
        // From 1/4 to 3/4 of its height
        assertColor(64, 64, 64, draw(picture(8), SDR, view, 0.5, 0.375, ramp(false)), 1);
        assertColor(191, 191, 191, draw(picture(8), SDR, view, 0.5, 0.625, ramp(false)), 1);
        // Black over it and under it
        assertColor(0, 0, 0, draw(picture(8), SDR, view, 0.5, 0.24, WHITE), 0);
        assertColor(0, 0, 0, draw(picture(8), SDR, view, 0.5, 0.76, WHITE), 0);
        assertColor(255, 255, 255, draw(picture(8), SDR, view, 0.001, 0.26, WHITE), 0.5);
    }

    /**
     * The picture is as big as it fits in the window, up to its corners.
     */
    @Test
    public void testSize() {
        Picture wide = new Picture(1920, 1080, 16 / 9.0, 8, false);
        for (int[] size : new int[][] { { 640, 360 }, { 641, 361 }, { 333, 187 }, { 1000, 563 }, { 3840, 2160 } }) {
            int width = size[0];
            int height = size[1];
            for (int rotation = 0; rotation < 4; rotation++) {
                FragmentProgram program = new FragmentProgram(
                        VideoShader.write(wide, SDR, View.NORMAL.withRotation(rotation)));
                boolean turned = rotation % 2 != 0;
                int windowWidth = turned ? height : width;
                int windowHeight = turned ? width : height;
                // The middle of its edges, and its corners when it is all the window
                double[][] points = { { windowWidth / 2 + 0.5, 0.7 }, { windowWidth / 2 + 0.5, windowHeight - 0.7 },
                        { 0.7, windowHeight / 2 + 0.5 }, { windowWidth - 0.7, windowHeight / 2 + 0.5 } };
                if (width * 9 == height * 16) {
                    points = new double[][] { { 0.5, 0.5 }, { 0.5, windowHeight - 0.5 }, { windowWidth - 0.5, 0.5 },
                            { windowWidth - 0.5, windowHeight - 0.5 } };
                }
                for (double[] point : points) {
                    assertEquals(windowWidth + "x" + windowHeight + " " + Arrays.toString(point), 255,
                            program.draw(point[0], point[1], windowWidth, windowHeight, false, WHITE)[0], 0.5);
                }
                // And its place in a wider window
                assertEquals(0, program.draw(98.5, 100.5, windowWidth + 200, windowHeight, false, WHITE)[0], 0);
                assertEquals(255, program.draw(101.5, 100.5, windowWidth + 200, windowHeight, false, WHITE)[0], 0.5);
            }
        }
    }

    /**
     * With its pixels at the center of a wider window, and in all of one that is
     * almost as wide as it: no black line is left at its sides.
     */
    @Test
    public void testBands() {
        FragmentProgram program = new FragmentProgram(VideoShader.write(picture(8), SDR, View.NORMAL));
        for (int x = 0; x < 96; x++) {
            double wanted = x < 16 || x >= 80 ? 0 : 255 * (x - 16 + 0.5) / 64;
            assertEquals("Column " + x, wanted, program.draw(x + 0.5, 10.5, 96, 32, false, ramp(true))[0], 0.6);
        }
        Picture wide = new Picture(1920, 1080, 16 / 9.0, 8, false);
        program = new FragmentProgram(VideoShader.write(wide, SDR, View.NORMAL));
        assertEquals(255, program.draw(0.5, 300.5, 1280, 719, false, WHITE)[0], 0.5);
        assertEquals(255, program.draw(1279.5, 300.5, 1280, 719, false, WHITE)[0], 0.5);
        assertEquals(255, program.draw(300.5, 0.5, 1280, 721, false, WHITE)[0], 0.5);
        // Two rows are left at each side of this one
        assertEquals(0, program.draw(300.5, 0.5, 1280, 725, false, WHITE)[0], 0);
        assertEquals(255, program.draw(300.5, 3.5, 1280, 725, false, WHITE)[0], 0.5);
    }

    /**
     * Clockwise.
     */
    @Test
    public void testRotation() {
        View view = View.NORMAL.withRotation(1);
        // It is higher than wide: what was at the left is at the top
        assertColor(0, 0, 0, draw(picture(8), SDR, view, 0.24, 0.5, WHITE), 0);
        assertColor(64, 64, 64, draw(picture(8), SDR, view, 0.5, 0.25, ramp(true)), 1);
        assertColor(64, 64, 64, draw(picture(8), SDR, view, 0.625, 0.5, ramp(false)), 1);
        view = View.NORMAL.withRotation(2);
        assertColor(64, 64, 64, draw(picture(8), SDR, view, 0.75, 0.5, ramp(true)), 1);
        assertColor(64, 64, 64, draw(picture(8), SDR, view, 0.5, 0.625, ramp(false)), 1);
        view = View.NORMAL.withRotation(-1);
        assertColor(64, 64, 64, draw(picture(8), SDR, view, 0.5, 0.75, ramp(true)), 1);
        assertColor(64, 64, 64, draw(picture(8), SDR, view, 0.375, 0.5, ramp(false)), 1);
    }

    /**
     * The first row given is the one at the bottom, also when it is turned.
     */
    @Test
    public void testFlipped() {
        Picture flipped = new Picture(WIDTH, HEIGHT, 2, 8, true);
        assertColor(64, 64, 64, draw(flipped, SDR, View.NORMAL, 0.5, 0.625, ramp(false)), 1);
        assertColor(64, 64, 64, draw(flipped, SDR, View.NORMAL, 0.25, 0.5, ramp(true)), 1);
        View turned = View.NORMAL.withRotation(1);
        assertColor(64, 64, 64, draw(flipped, SDR, turned, 0.5, 0.25, ramp(true)), 1);
        assertColor(64, 64, 64, draw(flipped, SDR, turned, 0.375, 0.5, ramp(false)), 1);
    }

    @Test
    public void testZoom() {
        // The point at 3/4 of its width at the center of the window
        View view = new View(0, false, false, 4, 0.75, 0.5);
        assertColor(191, 191, 191, draw(picture(8), SDR, view, 0.5, 0.5, ramp(true)), 1);
        // The window has 1/4 of its width, and all the window is covered
        assertColor(255 * 0.65, 255 * 0.65, 255 * 0.65, draw(picture(8), SDR, view, 0.1, 0.1, ramp(true)), 1);
        // The center is of the picture as it is shown, turned
        view = new View(1, false, false, 4, 0.5, 0.75);
        assertColor(191, 191, 191, draw(picture(8), SDR, view, 0.5, 0.5, ramp(true)), 1);
        view = new View(1, false, false, 4, 0.25, 0.5);
        assertColor(191, 191, 191, draw(picture(8), SDR, view, 0.5, 0.5, ramp(false)), 1);
    }

    /**
     * Pure red, as each standard codes it.
     */
    @Test
    public void testColors() {
        VideoColors bt601 = new VideoColors(6, 6, VideoColors.BT601, VideoColors.LIMITED);
        VideoColors bt2020 = new VideoColors(9, 14, VideoColors.BT2020, VideoColors.LIMITED);
        VideoColors jpeg = new VideoColors(2, 2, VideoColors.BT601, VideoColors.FULL);
        assertColor(255, 0, 0, center(picture(8), bt601, 81, 90, 240, 255), 1.5);
        assertColor(255, 0, 0, center(picture(8), SDR, 63, 102, 240, 255), 1.5);
        assertColor(255, 0, 0, center(picture(8), bt2020, 74, 97, 240, 255), 2);
        assertColor(255, 0, 0, center(picture(8), jpeg, 76, 85, 255.5, 255), 1.5);
        assertColor(0, 0, 255, center(picture(8), SDR, 32, 240, 118, 255), 1.5);
        // Black is 16 or 0, and white 235 or 255
        assertColor(0, 0, 0, center(picture(8), SDR, 16, 128, 128, 255), 0.5);
        assertColor(255, 255, 255, center(picture(8), SDR, 235, 128, 128, 255), 0.5);
        assertColor(16, 16, 16, center(picture(8), jpeg, 16, 128, 128, 255), 0.5);
        assertColor(235, 235, 235, center(picture(8), jpeg, 235, 128, 128, 255), 0.5);
        // With more bits the values are in the lowest ones of 16
        assertColor(255, 0, 0, center(picture(10), SDR, 250, 409, 960, 65535), 1.5);
        assertColor(255, 0, 0, center(picture(12), SDR, 1002, 1637, 3840, 65535), 1.5);
        assertColor(255, 255, 255, center(picture(16), SDR, 235 * 256, 32768, 32768, 65535), 1);
        // Not known: by the size of the picture
        assertColor(255, 0, 0, center(picture(8), VideoColors.UNKNOWN, 81, 90, 240, 255), 1.5);
        Picture hd = new Picture(1920, 1080, 2, 8, false);
        assertColor(255, 0, 0, center(hd, VideoColors.UNKNOWN, 63, 102, 240, 255), 1.5);
    }

    private static double[] center(Picture picture, VideoColors colors, double y, double u, double v, double max) {
        return draw(picture, colors, View.NORMAL, 0.5, 0.5, plain(y, u, v, max));
    }

    /**
     * Light of an HDR video, in nits, as PQ of 10 bits.
     */
    private static double pq(double nits) {
        double y = Math.pow(nits / 10000, 0.1593017578125);
        double e = Math.pow((0.8359375 + 18.8515625 * y) / (1 + 18.6875 * y), 78.84375);
        return 64 + 876 * e;
    }

    @Test
    public void testPq() {
        VideoColors hdr = new VideoColors(9, VideoColors.PQ, VideoColors.BT2020, VideoColors.LIMITED);
        assertColor(0, 0, 0, center(picture(10), hdr, 64, 512, 512, 65535), 0.5);
        // Up to 100 nits as it is, with the white of a normal video at 203
        for (double nits : new double[] { 1, 10, 50, 100 }) {
            double wanted = 255 * Math.pow(nits / 203, 1 / 2.4);
            assertColor(wanted, wanted, wanted, center(picture(10), hdr, pq(nits), 512, 512, 65535), 0.5);
        }
        // Then nothing is cut: what is brighter is brighter, up to the white
        double last = 0;
        for (double nits : new double[] { 150, 203, 400, 1000, 4000, 10000 }) {
            double[] color = center(picture(10), hdr, pq(nits), 512, 512, 65535);
            assertTrue(nits + " " + color[0], color[0] > last + 0.4);
            assertEquals(color[0], color[2], 0.5);
            last = color[0];
            if (nits == 203) {
                assertEquals(226, last, 1);
            }
        }
        assertEquals(255, last, 0.5);
    }

    @Test
    public void testHlg() {
        VideoColors hdr = new VideoColors(9, VideoColors.HLG, VideoColors.BT2020, VideoColors.LIMITED);
        assertColor(0, 0, 0, center(picture(10), hdr, 64, 512, 512, 65535), 0.6);
        // The white of a normal video is 75% of the signal (ITU-R BT.2408), and there
        // the two halves of the curve were joined: at 50%
        assertColor(226, 226, 226, center(picture(10), hdr, 64 + 876 * 0.75, 512, 512, 65535), 1);
        double before = center(picture(10), hdr, 64 + 876 * 0.499, 512, 512, 65535)[0];
        double after = center(picture(10), hdr, 64 + 876 * 0.501, 512, 512, 65535)[0];
        assertTrue(after > before && after < before + 1);
        assertEquals(249, center(picture(10), hdr, 940, 512, 512, 65535)[0], 1);
    }

    /**
     * The colors of the HDR videos keep their hue: a strong red is red.
     */
    @Test
    public void testHdrColors() {
        VideoColors hdr = new VideoColors(9, VideoColors.PQ, VideoColors.BT2020, VideoColors.LIMITED);
        double[] red = center(picture(10), hdr, 300, 420, 760, 65535);
        assertTrue(Arrays.toString(red), red[0] > 150 && red[1] < 40 && red[2] < 60);
    }

    @Test
    public void testGray() {
        View gray = new View(0, true, false, 1, 0.5, 0.5);
        // The brightness of the picture
        double wanted = (63 - 16) * 255 / 219.0;
        assertColor(wanted, wanted, wanted, draw(picture(8), SDR, gray, 0.5, 0.5, plain(63, 102, 240, 255)), 1.5);
        VideoColors hdr = new VideoColors(9, VideoColors.PQ, VideoColors.BT2020, VideoColors.LIMITED);
        double[] color = draw(picture(10), hdr, gray, 0.5, 0.5, plain(300, 420, 760, 65535));
        assertEquals(color[0], color[1], 1e-6);
        assertEquals(color[0], color[2], 1e-6);
    }

    /**
     * Big pictures are reduced with the mean of their pixels, so that thin lines do
     * not vanish.
     */
    @Test
    public void testReduced() {
        int width = 1200;
        int height = 600;
        double[] data = new double[width * height];
        for (int i = 0; i < data.length; i++) {
            // One white column of each three
            data[i] = (i % 3 == 0 ? 235 : 16) / 255.0;
        }
        Plane[] planes = plain(0, 128, 128, 255);
        planes[0] = new Plane(width, height, data);
        FragmentProgram program = new FragmentProgram(
                VideoShader.write(new Picture(width, height, 2, 8, false), SDR, View.NORMAL));
        for (int x = 100; x < 110; x++) {
            // From two points to three pixels
            assertEquals(85, program.draw(x + 0.5, 200.5, 400, 400, false, planes)[0], 22);
        }
        width = 1920;
        height = 60;
        data = new double[width * height];
        for (int i = 0; i < data.length; i++) {
            data[i] = (i % 3 == 0 ? 235 : 16) / 255.0;
        }
        planes[0] = new Plane(width, height, data);
        program = new FragmentProgram(
                VideoShader.write(new Picture(width, height, 32, 8, false), SDR, View.NORMAL));
        for (int x = 100; x < 110; x++) {
            assertEquals(85, program.draw(x + 0.5, 200.5, 640, 401, false, planes)[0], 1);
        }
    }

    /**
     * No details are left, and there is no difference where there are none.
     */
    @Test
    public void testBlur() {
        View blur = new View(0, false, true, 1, 0.5, 0.5);
        for (int y = 26; y < 74; y += 7) {
            for (int x = 1; x < 100; x += 13) {
                assertColor(255, 0, 0, draw(picture(8), SDR, blur, x / 100.0, y / 100.0, plain(63, 102, 240, 255)), 1.5);
            }
        }
        // Big letters, of 1/16 of the picture: as good as gone
        int width = 640;
        int height = 320;
        double[] data = new double[width * height];
        for (int i = 0; i < data.length; i++) {
            data[i] = ((i % width / 10 + i / width / 10) % 2 == 0 ? 235 : 16) / 255.0;
        }
        Plane[] planes = plain(0, 128, 128, 255);
        planes[0] = new Plane(width, height, data);
        Picture picture = new Picture(width, height, 2, 8, false);
        FragmentProgram clear = new FragmentProgram(VideoShader.write(picture, SDR, View.NORMAL));
        FragmentProgram blurred = new FragmentProgram(VideoShader.write(picture, SDR, blur));
        double clearest = 0;
        double most = 0;
        double before = Double.NaN;
        for (int x = 40; x < 360; x++) {
            clearest = Math.max(clearest, clear.draw(x + 0.5, 200.5, 400, 400, false, planes)[0]);
            double value = blurred.draw(x + 0.5, 200.5, 400, 400, false, planes)[0];
            // It is smooth
            assertTrue(Double.isNaN(before) || Math.abs(value - before) < 3);
            before = value;
            most = Math.max(most, Math.abs(value - 127.5));
        }
        assertEquals(255, clearest, 1);
        assertTrue("Contrast left: " + most, most < 25);
    }

    @Test
    public void testBlack() {
        assertColor(0, 0, 0, new FragmentProgram(VideoShader.BLACK).draw(10, 10, 100, 100, false, ramp(true)), 0);
    }
}
