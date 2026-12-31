package iped.viewers.mplayer;

import java.awt.image.BufferedImage;
import java.util.stream.IntStream;

/**
 * Compares what is on the screen with what a player should have drawn there.
 * Small blocks are compared, as just a digit of a clock may be different.
 */
final class FrameCheck {

    /**
     * Size of the blocks, in pixels.
     */
    private static final int BLOCK = 8;

    /**
     * How far a block may be from its place, in pixels: what is captured of a scaled
     * screen may begin in the middle of a pixel.
     */
    private static final int MOVED = 1;

    /**
     * How many times the mean red, green and blue of a block may differ more than
     * its brightness: frames may have colors with less details than those of the
     * screen.
     */
    private static final double COLORS = 8;

    private final int[] expected;
    private final int[] screen;
    private final int width;
    // Of red, green and blue in the brightness
    private final double[] weights;

    private FrameCheck(int[] expected, BufferedImage screen, double[] weights) {
        width = screen.getWidth();
        this.expected = expected;
        this.screen = screen.getRGB(0, 0, width, screen.getHeight(), null, 0, width);
        this.weights = weights;
    }

    /**
     * @param expected
     *            the pixels that should be on the screen, or
     *            {@link FrameImage#UNKNOWN}.
     * @param weights
     *            how much red, green and blue are in the brightness.
     * @return the mean difference of the pixels of a block, from 0 to 255, of the
     *         one where it is the greatest, or infinite if they are too small.
     */
    static double getDifference(int[] expected, BufferedImage screen, double[] weights) {
        FrameCheck check = new FrameCheck(expected, screen, weights);
        return getBlocks(screen.getHeight()).parallel()
                .mapToDouble(y -> getBlocks(screen.getWidth()).mapToDouble(x -> check.getDifference(x, y)).max()
                        .orElse(Double.POSITIVE_INFINITY))
                .max().orElse(Double.POSITIVE_INFINITY);
    }

    /**
     * @return where the blocks of a row or column begin. The last one is at its end,
     *         also over another.
     */
    private static IntStream getBlocks(int size) {
        int last = size - MOVED - BLOCK;
        return last < MOVED ? IntStream.empty()
                : IntStream.rangeClosed(0, (last - MOVED + BLOCK - 1) / BLOCK)
                        .map(i -> Math.min(last, MOVED + i * BLOCK));
    }

    private double getDifference(int left, int top) {
        double least = Double.POSITIVE_INFINITY;
        for (int y = -MOVED; y <= MOVED; y++) {
            for (int x = -MOVED; x <= MOVED; x++) {
                least = Math.min(least, getDifference(left, top, x, y));
            }
        }
        return least;
    }

    private double getDifference(int left, int top, int movedX, int movedY) {
        double difference = 0;
        int red = 0;
        int green = 0;
        int blue = 0;
        for (int y = top; y < top + BLOCK; y++) {
            for (int x = left; x < left + BLOCK; x++) {
                int a = expected[y * width + x];
                if (a == FrameImage.UNKNOWN) {
                    continue;
                }
                int b = screen[(y + movedY) * width + x + movedX];
                int r = (a >> 16 & 0xFF) - (b >> 16 & 0xFF);
                int g = (a >> 8 & 0xFF) - (b >> 8 & 0xFF);
                int l = (a & 0xFF) - (b & 0xFF);
                red += r;
                green += g;
                blue += l;
                difference += Math.abs(r * weights[0] + g * weights[1] + l * weights[2]);
            }
        }
        int color = Math.max(Math.abs(red), Math.max(Math.abs(green), Math.abs(blue)));
        return Math.max(difference, color / COLORS) / (BLOCK * BLOCK);
    }
}
