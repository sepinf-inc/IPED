package iped.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import org.junit.Test;

/**
 * Tests which frame of a video is at each point of the image with its frames.
 */
public class ImageUtilFramesTest {

    private static final int FRAME_WIDTH = 40;
    private static final int FRAME_HEIGHT = 30;

    /**
     * An image like those made for the videos, whose frames tell their number in
     * their color.
     */
    private static BufferedImage createImage(int rows, int cols) {
        BufferedImage image = new BufferedImage(4 + cols * (FRAME_WIDTH + 2), 4 + rows * (FRAME_HEIGHT + 2),
                BufferedImage.TYPE_INT_BGR);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        for (int i = 0; i < rows * cols; i++) {
            g.setColor(new Color(i, 0, 0));
            g.fillRect(3 + i % cols * (FRAME_WIDTH + 2), 3 + i / cols * (FRAME_HEIGHT + 2), FRAME_WIDTH, FRAME_HEIGHT);
        }
        g.dispose();
        return image;
    }

    private static Dimension size(BufferedImage image) {
        return new Dimension(image.getWidth(), image.getHeight());
    }

    private static int check(BufferedImage original, String comment, BufferedImage shown, int total) {
        int checked = 0;
        for (int y = 0; y < shown.getHeight(); y += 3) {
            for (int x = 0; x < shown.getWidth(); x += 3) {
                int rgb = shown.getRGB(x, y);
                if ((rgb & 0xffff) != 0) {
                    // Between the frames
                    continue;
                }
                int frame = (rgb >> 16) & 0xff;
                double position = ImageUtil.getFramePosition(size(original), comment, size(shown), x, y);
                assertEquals("at " + x + "," + y, (frame + 0.5) / total, position, 1e-9);
                checked++;
            }
        }
        return checked;
    }

    @Test
    public void testFramePosition() {
        BufferedImage image = createImage(5, 4);
        assertTrue(check(image, "Frames=5x4", image, 20) > 1000);
        assertEquals(-1, ImageUtil.getFramePosition(size(image), "Frames=5x4", size(image), 0, 0), 0);
        assertEquals(-1, ImageUtil.getFramePosition(size(image), "Frames=5x4", size(image), -5, 10), 0);
        assertEquals(-1, ImageUtil.getFramePosition(size(image), null, size(image), 20, 20), 0);
        assertEquals(-1, ImageUtil.getFramePosition(size(image), "Frames=0x4", size(image), 20, 20), 0);
        assertEquals(-1, ImageUtil.getFramePosition(size(image), "other comment", size(image), 20, 20), 0);
    }

    @Test
    public void testRearrangedFrames() {
        BufferedImage image = createImage(5, 4);
        int rearranged = 0;
        for (int[] area : new int[][] { { 2000, 200 }, { 200, 2000 }, { 800, 600 }, { 1000, 400 }, { 300, 900 } }) {
            BufferedImage fit = ImageUtil.getBestFramesFit(image, "Frames=5x4", area[0], area[1]);
            if (!size(fit).equals(size(image))) {
                rearranged++;
            }
            assertTrue(check(image, "Frames=5x4", fit, 20) > 500);
        }
        assertTrue(rearranged >= 3);
    }
}
