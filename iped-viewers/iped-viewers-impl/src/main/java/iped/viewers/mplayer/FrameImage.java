package iped.viewers.mplayer;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.stream.IntStream;

import iped.viewers.api.MediaPlayer;
import iped.viewers.mplayer.VideoShader.Picture;

/**
 * A frame given by MPlayer, converted to an image with the same colors as
 * {@link VideoShader}. The frame has 8 bits, and its colors half of its width
 * and height.
 */
final class FrameImage implements MediaPlayer.Frame {

    /**
     * The pixels are square if there is less difference between their width and
     * height: it is because the shape of the picture was rounded.
     */
    private static final double SQUARE = 0.01;

    /**
     * Most pixels of an image that is enlarged, 2 times those of an 8K video. A file
     * may tell that a picture is shown 100 times wider than high: then its pixels
     * are given as they are.
     */
    private static final long MAX_ENLARGED = 1 << 26;

    /**
     * Greatest difference with what is on the screen (see {@link FrameCheck}), if it
     * is drawn by the program of {@link VideoShader}, and if it is reduced or
     * enlarged and converted in another way.
     */
    static final double MAX_DIFFERENCE = 4;
    static final double MAX_DIFFERENCE_FILTERS = 20;

    /**
     * If the center of a pixel is this near to the edge of the picture, in pixels,
     * the rounding of the graphics card decides if it is of it.
     */
    private static final double EDGE = 0.02;

    /**
     * A pixel that is not known: the others are opaque.
     */
    static final int UNKNOWN = 0;
    private static final int OPAQUE = 0xFF000000;

    private final byte[] data;
    private final int dataWidth;
    private final int dataHeight;
    private final Picture picture;
    // Of the planes of the colors: MPlayer leaves out what is more than the half
    private final int colorWidth;
    private final int colorHeight;
    private final VideoColors colors;
    private final int rotation;
    private final boolean gray;
    private final boolean exact;
    private final double[][] matrix;
    private final double[] weights;
    private final double[] curve = VideoShader.getCurve();

    /**
     * @param data
     *            the planes, one after another.
     * @param dataWidth
     *            of the first plane: it may have more columns and rows than the
     *            picture, at its right and bottom.
     * @param rotation
     *            in clockwise quarter turns.
     * @param exact
     *            if the video is shown with the program of {@link VideoShader}.
     */
    FrameImage(byte[] data, int dataWidth, int dataHeight, Picture picture, VideoColors colors, int rotation,
            boolean gray, boolean exact) {
        this.data = data;
        this.dataWidth = dataWidth;
        this.dataHeight = dataHeight;
        this.picture = picture;
        colorWidth = Math.max(1, picture.width() / 2);
        colorHeight = Math.max(1, picture.height() / 2);
        this.colors = colors.complete(picture.width(), picture.height());
        this.rotation = Math.floorMod(rotation, 4);
        this.gray = gray;
        this.exact = exact;
        matrix = VideoShader.getMatrix(this.colors, 8);
        weights = VideoShader.getLumaWeights(this.colors.matrix());
    }

    @Override
    public boolean isSeen(BufferedImage screen, double zoom, double centerX, double centerY) {
        return getDifference(screen, zoom, centerX, centerY) <= (exact ? MAX_DIFFERENCE : MAX_DIFFERENCE_FILTERS);
    }

    double getDifference(BufferedImage screen, double zoom, double centerX, double centerY) {
        return FrameCheck.getDifference(draw(screen.getWidth(), screen.getHeight(), zoom, centerX, centerY), screen,
                colors.isHdr() ? VideoShader.getLumaWeights(VideoColors.BT709) : weights);
    }

    /**
     * Does what the program of {@link VideoShader} does.
     *
     * @return the pixels drawn in a window, or {@link #UNKNOWN}.
     */
    int[] draw(int width, int height, double zoom, double centerX, double centerY) {
        boolean turned = rotation % 2 != 0;
        double relation = (turned ? 1 / picture.shape() : picture.shape()) * height / width;
        if (Math.abs(relation - 1) < 1.0 / width + 1.0 / height) {
            relation = 1;
        }
        double fitX = Math.max(1 / relation, 1) / zoom;
        double fitY = Math.max(relation, 1) / zoom;
        double pixelX = turned ? fitY / height : fitX / width;
        double pixelY = turned ? fitX / width : fitY / height;
        int points = VideoShader.getPoints(picture);
        int size = dataWidth * dataHeight;
        int[] pixels = new int[width * height];
        IntStream.range(0, height).parallel().forEach(row -> {
            double[] rgb = new double[3];
            double windowY = ((row + 0.5) / height - 0.5) * fitY + centerY - 0.5;
            for (int column = 0; column < width; column++) {
                double windowX = ((column + 0.5) / width - 0.5) * fitX + centerX - 0.5;
                double out = Math.max((Math.abs(windowX) - 0.5) * width / fitX,
                        (Math.abs(windowY) - 0.5) * height / fitY);
                if (out > -EDGE) {
                    // Black around the picture
                    pixels[row * width + column] = out > EDGE ? OPAQUE : UNKNOWN;
                    continue;
                }
                double x = 0.5
                        + (rotation == 0 ? windowX : rotation == 1 ? windowY : rotation == 2 ? -windowX : -windowY);
                double y = 0.5
                        + (rotation == 0 ? windowY : rotation == 1 ? -windowX : rotation == 2 ? -windowY : windowX);
                convert(getMean(0, dataWidth, picture.width(), picture.height(), x, y, pixelX, pixelY, points),
                        getMean(size, dataWidth / 2, colorWidth, colorHeight, x, y, pixelX, pixelY, points / 2),
                        getMean(size + size / 4, dataWidth / 2, colorWidth, colorHeight, x, y, pixelX, pixelY,
                                points / 2),
                        rgb);
                pixels[row * width + column] = OPAQUE | toPixel(rgb);
            }
        });
        return pixels;
    }

    /**
     * @param x
     *            point of the picture, from 0 to 1.
     * @param pixelX
     *            size of a pixel of the window in the picture.
     * @param points
     *            in a row and in a column, of which the pixel is the mean.
     * @return the value of a plane that is seen in a pixel of the window.
     */
    private double getMean(int offset, int stride, int width, int height, double x, double y, double pixelX,
            double pixelY, int points) {
        x *= width;
        y *= height;
        if (points == 1) {
            return getValue(offset, stride, width, height, x, y);
        }
        double sizeX = Math.max(0, Math.min(2 * pixelX * width - 2, pixelX * width));
        double sizeY = Math.max(0, Math.min(2 * pixelY * height - 2, pixelY * height));
        double sum = 0;
        for (int i = 0; i < points * points; i++) {
            sum += getValue(offset, stride, width, height, x + ((i % points + 0.5) / points - 0.5) * sizeX,
                    y + ((i / points + 0.5) / points - 0.5) * sizeY);
        }
        return sum / (points * points);
    }

    private static int toPixel(double[] rgb) {
        int pixel = 0;
        for (int i = 0; i < 3; i++) {
            pixel = pixel << 8 | (int) (rgb[i] * 255 + 0.5);
        }
        return pixel;
    }

    /**
     * @return the frame with all its pixels, enlarged in one direction if they are
     *         not square.
     */
    @Override
    public BufferedImage getImage() {
        double ratio = picture.shape() * picture.height() / picture.width();
        if (Math.abs(ratio - 1) < SQUARE) {
            ratio = 1;
        }
        if (Math.max(ratio, 1 / ratio) * picture.width() * picture.height() > MAX_ENLARGED) {
            ratio = 1;
        }
        int width = Math.max(picture.width(), (int) Math.round(picture.width() * ratio));
        int height = Math.max(picture.height(), (int) Math.round(picture.height() / ratio));
        boolean turned = rotation % 2 != 0;
        BufferedImage image = new BufferedImage(turned ? height : width, turned ? width : height,
                BufferedImage.TYPE_INT_RGB);
        int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        IntStream.range(0, height).parallel().forEach(y -> {
            double sourceY = (y + 0.5) * picture.height() / height;
            double[] rgb = new double[3];
            for (int x = 0; x < width; x++) {
                read((x + 0.5) * picture.width() / width, sourceY, rgb);
                int index;
                switch (rotation) {
                    case 1:
                        index = x * height + height - 1 - y;
                        break;
                    case 2:
                        index = (height - 1 - y) * width + width - 1 - x;
                        break;
                    case 3:
                        index = (width - 1 - x) * height + y;
                        break;
                    default:
                        index = y * width + x;
                }
                pixels[index] = toPixel(rgb);
            }
        });
        return image;
    }

    /**
     * Reads the color of a point.
     *
     * @param x
     *            from 0 to the width of the picture.
     * @param rgb
     *            where to write it, from 0 to 1.
     */
    private void read(double x, double y, double[] rgb) {
        int size = dataWidth * dataHeight;
        double brightness = getValue(0, dataWidth, picture.width(), picture.height(), x, y);
        double u = getValue(size, dataWidth / 2, colorWidth, colorHeight, x / 2, y / 2);
        double v = getValue(size + size / 4, dataWidth / 2, colorWidth, colorHeight, x / 2, y / 2);
        convert(brightness, u, v, rgb);
    }

    /**
     * Converts the values of the planes to the color that is shown.
     */
    private void convert(double brightness, double u, double v, double[] rgb) {
        for (int i = 0; i < 3; i++) {
            rgb[i] = clamp(brightness * matrix[0][i] + u * matrix[1][i] + v * matrix[2][i] + matrix[3][i]);
        }
        if (colors.isHdr()) {
            toSdr(rgb);
        }
        if (gray) {
            double[] w = colors.isHdr() ? VideoShader.getLumaWeights(VideoColors.BT709) : weights;
            double value = clamp(rgb[0] * w[0] + rgb[1] * w[1] + rgb[2] * w[2]);
            rgb[0] = value;
            rgb[1] = value;
            rgb[2] = value;
        }
    }

    /**
     * @return the value of a plane at a point, from 0 to 1: the mean of the pixels
     *         around it. Out of the plane, those of its edges are seen.
     */
    private double getValue(int offset, int stride, int width, int height, double x, double y) {
        x = Math.max(0, Math.min(width, x)) - 0.5;
        y = Math.max(0, Math.min(height, y)) - 0.5;
        int left = (int) Math.floor(x);
        int top = (int) Math.floor(y);
        double partX = x - left;
        double partY = y - top;
        int x0 = Math.max(0, left);
        int x1 = Math.min(width - 1, left + 1);
        int row0 = offset + Math.max(0, top) * stride;
        int row1 = offset + Math.min(height - 1, top + 1) * stride;
        double value0 = (data[row0 + x0] & 0xFF) * (1 - partX) + (data[row0 + x1] & 0xFF) * partX;
        double value1 = (data[row1 + x0] & 0xFF) * (1 - partX) + (data[row1 + x1] & 0xFF) * partX;
        return (value0 * (1 - partY) + value1 * partY) / 255;
    }

    /**
     * Converts a color of an HDR video. See addPq(), addHlg() and addSdr() of
     * {@link VideoShader}.
     */
    private void toSdr(double[] rgb) {
        if (colors.transfer() == VideoColors.PQ) {
            for (int i = 0; i < 3; i++) {
                double e = Math.pow(rgb[i], 1 / 78.84375);
                rgb[i] = Math.pow(Math.max(0, e - 0.8359375) / (18.8515625 - 18.6875 * e), 1 / 0.1593017578125)
                        * VideoShader.MAX_PQ / VideoShader.WHITE;
            }
        } else {
            for (int i = 0; i < 3; i++) {
                rgb[i] = rgb[i] <= 0.5 ? rgb[i] * rgb[i] / 3
                        : (Math.exp((rgb[i] - 0.55991073) / 0.17883277) + 0.28466892) / 12;
            }
            double light = rgb[0] * weights[0] + rgb[1] * weights[1] + rgb[2] * weights[2];
            double gain = Math.pow(Math.max(light, 0.000001), 0.2) * VideoShader.MAX_HLG / VideoShader.WHITE;
            for (int i = 0; i < 3; i++) {
                rgb[i] *= gain;
            }
        }
        double[] sdr = new double[3];
        for (int i = 0; i < 3; i++) {
            double[] row = VideoShader.BT2020_TO_BT709[i];
            sdr[i] = rgb[0] * row[0] + rgb[1] * row[1] + rgb[2] * row[2];
        }
        double brightest = Math.max(sdr[0], Math.max(sdr[1], sdr[2]));
        double part = brightest <= VideoShader.KNEE ? 1
                : (brightest + curve[0]) / (brightest + curve[1]) * curve[2] / brightest;
        for (int i = 0; i < 3; i++) {
            rgb[i] = Math.pow(clamp(sdr[i] * part), 1 / VideoShader.GAMMA);
        }
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }
}
