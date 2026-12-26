package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

import iped.viewers.mplayer.VideoShader.Picture;

/**
 * Tests that a frame is known in what is seen on the screen.
 */
public class FrameCheckTest {

    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final Picture PICTURE = new Picture(WIDTH, HEIGHT, 16 / 9.0, 8, false);

    /**
     * Segments of the digits from 0 to 9, from the upper one clockwise and then the
     * one in the middle: x, y, width and height.
     */
    private static final int[] DIGITS = { 0x3F, 0x06, 0x5B, 0x4F, 0x66, 0x6D, 0x7D, 0x07, 0x7F, 0x6F };
    private static final int[][] SEGMENTS = { { 0, 0, 10, 2 }, { 8, 0, 2, 9 }, { 8, 8, 2, 9 }, { 0, 15, 10, 2 },
            { 0, 8, 2, 9 }, { 0, 0, 2, 9 }, { 0, 8, 10, 2 } };

    /**
     * @return the planes of a frame of a camera that does not move, with a digit of
     *         a clock of 10x17 pixels near its corner.
     */
    private static byte[] createData(int digit) {
        byte[] data = new byte[WIDTH * HEIGHT * 3 / 2];
        Random random = new Random(3);
        for (int y = 0; y < HEIGHT; y += 16) {
            for (int x = 0; x < WIDTH; x += 16) {
                fill(data, x, y, 16, 16, 60 + random.nextInt(60));
            }
        }
        Arrays.fill(data, WIDTH * HEIGHT, data.length, (byte) 128);
        for (int i = 0; i < SEGMENTS.length; i++) {
            if ((DIGITS[digit] >> i & 1) != 0) {
                fill(data, WIDTH - 16 + SEGMENTS[i][0], HEIGHT - 22 + SEGMENTS[i][1], SEGMENTS[i][2], SEGMENTS[i][3],
                        200);
            }
        }
        return data;
    }

    private static void fill(byte[] data, int left, int top, int width, int height, int value) {
        for (int y = top; y < top + height; y++) {
            Arrays.fill(data, y * WIDTH + left, y * WIDTH + left + width, (byte) value);
        }
    }

    private static FrameImage createFrame(byte[] data, int rotation, boolean exact) {
        return new FrameImage(data, WIDTH, HEIGHT, PICTURE, VideoColors.UNKNOWN, rotation, false, exact);
    }

    /**
     * @return the screen where the player draws a frame.
     */
    private static BufferedImage draw(FrameImage frame, int width, int height, double zoom, double x, double y) {
        BufferedImage screen = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        screen.setRGB(0, 0, width, height, frame.draw(width, height, zoom, x, y), 0, width);
        return screen;
    }

    /**
     * @return the same picture, moved.
     */
    private static BufferedImage move(BufferedImage screen, int x, int y) {
        BufferedImage moved = new BufferedImage(screen.getWidth(), screen.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = moved.createGraphics();
        g.drawImage(screen, x, y, null);
        g.dispose();
        return moved;
    }

    /**
     * Just the last digit of a clock is another one: also when only one of its
     * segments is, and when it has just 6x10 pixels on the screen.
     */
    @Test
    public void testClock() {
        FrameImage[] frames = new FrameImage[10];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = createFrame(createData(i), 0, true);
        }
        // Just the corner where it is, as in a window of 800x450
        for (int shown = 0; shown < 10; shown++) {
            BufferedImage screen = draw(frames[shown], 80, 45, 10, 0.95, 0.95);
            for (int i = 0; i < 10; i++) {
                double difference = frames[i].getDifference(screen, 10, 0.95, 0.95);
                assertEquals(i + " and " + shown + ": " + difference, i == shown,
                        frames[i].isSeen(screen, 10, 0.95, 0.95));
            }
        }
        // All the picture
        for (int width : new int[] { 800, 1500 }) {
            BufferedImage screen = draw(frames[8], width, width / 2, 1, 0.5, 0.5);
            assertTrue(frames[8].isSeen(screen, 1, 0.5, 0.5));
            assertFalse(frames[9].isSeen(screen, 1, 0.5, 0.5));
            assertFalse(frames[0].isSeen(screen, 1, 0.5, 0.5));
        }
    }

    /**
     * What is captured of a scaled screen may be a pixel aside.
     */
    @Test
    public void testMoved() {
        FrameImage frame = createFrame(createData(3), 0, true);
        FrameImage other = createFrame(createData(9), 0, true);
        BufferedImage screen = draw(frame, 960, 540, 1, 0.5, 0.5);
        for (int x = -1; x <= 1; x++) {
            assertTrue(frame.isSeen(move(screen, x, -x), 1, 0.5, 0.5));
            assertFalse(other.isSeen(move(screen, x, -x), 1, 0.5, 0.5));
        }
        assertFalse(frame.isSeen(move(screen, 3, 0), 1, 0.5, 0.5));
    }

    /**
     * Just what is seen is compared, turned as it was.
     */
    @Test
    public void testZoom() {
        FrameImage frame = createFrame(createData(3), 1, true);
        FrameImage other = createFrame(createData(9), 1, true);
        // Turned to the right: the digit is at the left and bottom
        BufferedImage corner = draw(frame, 300, 400, 4, 0.125, 0.875);
        assertTrue(frame.isSeen(corner, 4, 0.125, 0.875));
        assertFalse(other.isSeen(corner, 4, 0.125, 0.875));
        BufferedImage elsewhere = draw(frame, 300, 400, 4, 0.875, 0.875);
        assertTrue(other.isSeen(elsewhere, 4, 0.875, 0.875));
        assertFalse(frame.isSeen(elsewhere, 4, 0.125, 0.875));
        assertFalse(createFrame(createData(3), 0, true).isSeen(corner, 4, 0.125, 0.875));
    }

    /**
     * The colors of a copy may have less details, but not very different means.
     */
    @Test
    public void testColors() {
        FrameImage frame = createFrame(createData(3), 0, true);
        BufferedImage screen = draw(frame, 640, 360, 1, 0.5, 0.5);
        for (int[] change : new int[][] { { 20, -20 }, { 15, 15 }, { 40, 40 } }) {
            BufferedImage changed = move(screen, 0, 0);
            for (int y = 0; y < 360; y++) {
                for (int x = 0; x < 640; x++) {
                    // As bright as it was: more red and less green
                    int more = change[x % 2];
                    int rgb = changed.getRGB(x, y);
                    changed.setRGB(x, y, rgb + (more << 16) - (Math.round(more * 0.2126f / 0.7152f) << 8));
                }
            }
            assertEquals(change[0] < 40, frame.isSeen(changed, 1, 0.5, 0.5));
        }
    }

    /**
     * Another program may reduce the picture and convert its colors in a slightly
     * different way.
     */
    @Test
    public void testNotExact() {
        BufferedImage screen = draw(createFrame(createData(3), 0, true), 640, 360, 1, 0.5, 0.5);
        for (int x = 0; x < 640; x++) {
            for (int y = 0; y < 360; y++) {
                Color color = new Color(screen.getRGB(x, y));
                screen.setRGB(x, y,
                        new Color(color.getRed() + 10, color.getGreen() + 10, color.getBlue() + 10).getRGB());
            }
        }
        assertFalse(createFrame(createData(3), 0, true).isSeen(screen, 1, 0.5, 0.5));
        assertTrue(createFrame(createData(3), 0, false).isSeen(screen, 1, 0.5, 0.5));
        assertFalse(createFrame(createData(1), 0, false).isSeen(screen, 1, 0.5, 0.5));
    }

    /**
     * The edges of the picture are at the center of a pixel: it may be black or not.
     */
    @Test
    public void testEdges() {
        byte[] data = new byte[WIDTH * HEIGHT * 3 / 2];
        Random random = new Random(3);
        for (int x = 0; x < WIDTH; x += 8) {
            // Another picture if it is moved
            fill(data, x, 0, 8, HEIGHT, 60 + random.nextInt(120));
        }
        Arrays.fill(data, WIDTH * HEIGHT, data.length, (byte) 128);
        // As wide as 480 pixels, from 80.5 to 560.5
        FrameImage frame = createFrame(data, 0, true);
        BufferedImage screen = draw(frame, 641, 270, 1, 0.5, 0.5);
        for (int[] edges : new int[][] { { 0, 0xFFFFFF }, { 0xFFFFFF, 0 }, { 0, 0 } }) {
            for (int y = 0; y < 270; y++) {
                screen.setRGB(80, y, edges[0]);
                screen.setRGB(560, y, edges[1]);
            }
            assertEquals(0, frame.getDifference(screen, 1, 0.5, 0.5), 0);
        }
    }

    /**
     * Something is over the video.
     */
    @Test
    public void testCovered() {
        FrameImage frame = createFrame(createData(3), 0, true);
        BufferedImage screen = draw(frame, 640, 360, 1, 0.5, 0.5);
        assertEquals(0, frame.getDifference(screen, 1, 0.5, 0.5), 0);
        Graphics2D g = screen.createGraphics();
        g.fillRect(500, 200, 40, 20);
        g.dispose();
        assertFalse(frame.isSeen(screen, 1, 0.5, 0.5));
        // Nothing to compare
        assertFalse(frame.isSeen(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), 1, 0.5, 0.5));
    }
}
