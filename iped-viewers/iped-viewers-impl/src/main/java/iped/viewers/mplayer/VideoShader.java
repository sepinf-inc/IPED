package iped.viewers.mplayer;

import java.util.Locale;

/**
 * Writes the program with which the graphics card draws the video, in the
 * language of the OpenGL extension ARB_fragment_program, which is the one that
 * the OpenGL output of MPlayer takes (its option customprog) and that all the
 * cards support.
 * <p>
 * It is run for each pixel of the window: it finds the point of the picture
 * that goes there (with its shape, rotation and zoom), reads it from the
 * textures with the planes of the picture, converts its colors to those of the
 * screen, and removes them or blurs the picture if wanted.
 */
final class VideoShader {

    /**
     * The picture that MPlayer gives to the output.
     *
     * @param width
     *            in pixels.
     * @param height
     *            in pixels.
     * @param shape
     *            its width divided by its height, as it must be shown, which may be
     *            another one than that of its pixels.
     * @param bits
     *            of each sample.
     * @param flipped
     *            if its first row is the one at the bottom.
     */
    record Picture(int width, int height, double shape, int bits, boolean flipped) {
    }

    /**
     * How the picture is shown.
     *
     * @param rotation
     *            in clockwise quarter turns.
     * @param zoom
     *            how many times it is enlarged, from 1.
     * @param centerX
     *            point of the picture, as it is shown, at the center of the window,
     *            from 0 to 1.
     * @param centerY
     *            see centerX.
     */
    record View(int rotation, boolean gray, boolean blur, double zoom, double centerX, double centerY) {

        static final View NORMAL = new View(0, false, false, 1, 0.5, 0.5);

        View withRotation(int value) {
            return new View(Math.floorMod(value, 4), gray, blur, zoom, centerX, centerY);
        }
    }

    /**
     * Shows nothing.
     */
    static final String BLACK = "!!ARBfp1.0\nMOV result.color, {0, 0, 0, 1};\nEND\n";

    /**
     * A blurred picture is made of points at this distance from each other, in
     * relation to its longest side, as if it was so small: no details are left.
     */
    private static final double BLUR_STEP = 1 / 64.0;

    /**
     * Points in a row, and in a column, of which each pixel is a mean when blurred.
     */
    private static final int BLUR_POINTS = 6;

    /**
     * Brightness, in nits, of the white of a video that is not HDR (ITU-R BT.2408).
     */
    static final double WHITE = 203;

    /**
     * Brightest white that an HDR video may have, in nits.
     */
    static final double MAX_PQ = 10000;

    /**
     * Brightest white of the screen for which HLG videos are converted, in nits.
     */
    static final double MAX_HLG = 1000;

    /**
     * Part of the brightness of the screen up to which the HDR videos are shown as
     * they are. What is brighter is compressed in the rest of it.
     */
    static final double KNEE = 0.5;

    /**
     * Gamma of the screens for which the videos that are not HDR are made (ITU-R
     * BT.1886).
     */
    static final double GAMMA = 2.4;

    /**
     * Converts the colors of BT.2020, red, green and blue, to those of BT.709.
     */
    static final double[][] BT2020_TO_BT709 = { { 1.660491, -0.587641, -0.072850 },
            { -0.124550, 1.132900, -0.008349 }, { -0.018151, -0.100579, 1.118730 } };

    private final Picture picture;
    private final VideoColors colors;
    private final View view;
    private final StringBuilder text = new StringBuilder();

    private VideoShader(Picture picture, VideoColors colors, View view) {
        this.picture = picture;
        this.colors = colors.complete(picture.width, picture.height);
        this.view = view;
    }

    static String write(Picture picture, VideoColors colors, View view) {
        VideoShader shader = new VideoShader(picture, colors, view);
        shader.writeProgram();
        return shader.text.toString();
    }

    private void add(String line) {
        text.append(line).append('\n');
    }

    /**
     * Adds an instruction for each color: * is replaced by it.
     */
    private void addForEachColor(String instruction) {
        for (String color : new String[] { "r", "g", "b" }) {
            add(instruction.replace("*", color));
        }
    }

    /**
     * @return a constant vector: one number for its four components, two for x and
     *         y, three for the colors, or four. The others are 0.
     */
    private static String vector(double... values) {
        StringBuilder result = new StringBuilder("{");
        for (int i = 0; i < 4; i++) {
            double value = values.length == 1 ? values[0] : i < values.length ? values[i] : 0;
            result.append(i == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%.9f", value));
        }
        return result.append('}').toString();
    }

    private void writeProgram() {
        add("!!ARBfp1.0");
        add("OPTION ARB_precision_hint_nicest;");
        add("PARAM one = " + vector(1) + ";");
        add("PARAM half = " + vector(0.5, 0.5) + ";");
        add("TEMP window, fit, pixel, pos, inside, yuv, rgb, a, b, c;");
        addPosition();
        if (view.blur) {
            addBlurredPicture();
        } else {
            addPicture();
        }
        addColors();
        // Black around the picture
        add("CMP result.color.rgb, inside.x, " + vector(0) + ", rgb;");
        add("MOV result.color.a, one;");
        add("END");
    }

    /**
     * Finds the point of the picture to be shown (pos, from 0 to 1) and the size of
     * a pixel of the window in it (pixel).
     */
    private void addPosition() {
        // MPlayer is told to draw the picture in all the window, whatever its shape:
        // where the pixel is in it, from 0 to 1, tells the point of the texture
        add("MOV window, fragment.texcoord[0];");
        if (picture.flipped) {
            add("SUB window.y, one, window;");
        }
        // The size of the window (a), by the distance in pixels to its left and bottom,
        // and that of a pixel in it
        add("SUB a.y, one, window;");
        add("RCP a.x, window.x;");
        add("RCP a.y, a.y;");
        add("MAD a, fragment.position, a, half;");
        add("FLR a, a;");
        add("RCP pixel.x, a.x;");
        add("RCP pixel.y, a.y;");
        // Shape of the picture divided by that of the window (b.x): it is as wide or as
        // high as the window. It covers all of it if just about a pixel would be left
        // around it
        boolean turned = view.rotation % 2 != 0;
        add("MUL b.x, a.y, pixel.x;");
        add("MUL b.x, b.x, " + vector(turned ? 1 / picture.shape : picture.shape) + ";");
        add("SUB b.y, b.x, one;");
        add("ABS b.y, b.y;");
        add("SUB b.y, b.y, pixel.x;");
        add("SUB b.y, b.y, pixel.y;");
        add("CMP b.x, b.y, one, b.x;");
        // The size of the window in the picture
        add("RCP b.y, b.x;");
        add("MAX fit.x, b.y, one;");
        add("MAX fit.y, b.x, one;");
        add("MOV fit.zw, one;");
        add("MUL fit, fit, " + vector(1 / view.zoom, 1 / view.zoom) + ";");
        add("MUL pixel.xy, pixel, fit;");
        // The point of the picture, from its center
        add("SUB window, window, half;");
        add("MAD pos, window, fit, " + vector(view.centerX - 0.5, view.centerY - 0.5) + ";");
        add("ABS a, pos;");
        add("SUB a, half, a;");
        add("MIN inside.x, a.x, a.y;");
        switch (view.rotation) {
            case 1:
                add("SWZ pos, pos, y, -x, 0, 0;");
                break;
            case 2:
                add("SWZ pos, pos, -x, -y, 0, 0;");
                break;
            case 3:
                add("SWZ pos, pos, -y, x, 0, 0;");
                break;
            default:
        }
        if (turned) {
            add("SWZ pixel, pixel, y, x, 0, 0;");
        }
        if (picture.flipped) {
            add("MOV pos.y, -pos.y;");
        }
        add("ADD pos, pos, half;");
    }

    /**
     * Reads the picture (yuv). When it is reduced, the pixels of the window are
     * the mean of several points, not to lose thin lines and small letters.
     */
    private void addPicture() {
        int points = getPoints(picture);
        addMean("yuv.r", 0, points, 1);
        // The planes of the colors usually have half of the size
        addMean("yuv.g", 1, points / 2, 2);
        addMean("yuv.b", 2, points / 2, 2);
    }

    /**
     * @return how many points in a row, and in a column, are read for each pixel.
     */
    static int getPoints(Picture picture) {
        return Math.max(2, Math.min(4, (Math.max(picture.width, picture.height) + 639) / 640));
    }

    /**
     * @param size
     *            of the pixels of the texture, in pixels of the picture.
     */
    private void addMean(String result, int texture, int points, int size) {
        if (points == 1) {
            add("TEX " + result + ", pos, texture[" + texture + "], 2D;");
            return;
        }
        // The points are in all the pixel of the window if it has at least 2 pixels of
        // the picture, and at its center if it has just one, which is not to be blurred
        add("MAD c, pixel, " + vector(2) + ", " + vector(-2.0 * size / picture.width, -2.0 * size / picture.height)
                + ";");
        add("MIN c, c, pixel;");
        add("MAX c, c, " + vector(0) + ";");
        add("MOV b, " + vector(0) + ";");
        for (int y = 0; y < points; y++) {
            for (int x = 0; x < points; x++) {
                add("MAD a, c, " + vector((x + 0.5) / points - 0.5, (y + 0.5) / points - 0.5) + ", pos;");
                add("TEX a, a, texture[" + texture + "], 2D;");
                add("ADD b, b, a;");
            }
        }
        add("MUL " + result + ", b.r, " + vector(1.0 / (points * points)) + ";");
    }

    /**
     * Reads the picture (yuv) blurred: a mean of the nearest points of a grid. As
     * they do not depend on the pixel, only their weights do, it is smooth.
     */
    private void addBlurredPicture() {
        double stepX = picture.shape >= 1 ? BLUR_STEP : BLUR_STEP / picture.shape;
        double stepY = picture.shape >= 1 ? BLUR_STEP * picture.shape : BLUR_STEP;
        add("TEMP row, weightX, weightX2, weightY, weightY2;");
        // Distances to the points before and after it, in steps
        add("MAD a, pos, " + vector(1 / stepX, 1 / stepY) + ", " + vector(-0.5, -0.5) + ";");
        add("FLR b, a;");
        add("SUB c, a, b;");
        addWeights("weightX", "c.x", 0);
        addWeights("weightX2", "c.x", 4);
        addWeights("weightY", "c.y", 0);
        addWeights("weightY2", "c.y", 4);
        // The first point
        double first = 1.5 - BLUR_POINTS / 2;
        add("ADD b, b, " + vector(first, first) + ";");
        add("MUL b, b, " + vector(stepX, stepY) + ";");
        add("MOV yuv, " + vector(0) + ";");
        for (int y = 0; y < BLUR_POINTS; y++) {
            add("MOV row, " + vector(0) + ";");
            for (int x = 0; x < BLUR_POINTS; x++) {
                add("ADD a, b, " + vector(x * stepX, y * stepY) + ";");
                add("TEX c.r, a, texture[0], 2D;");
                add("TEX c.g, a, texture[1], 2D;");
                add("TEX c.b, a, texture[2], 2D;");
                add("MAD row.rgb, c, " + getWeight("weightX", x) + ", row;");
            }
            add("MAD yuv.rgb, row, " + getWeight("weightY", y) + ", yuv;");
        }
        // Divided by the sum of the weights
        add("ADD a, weightX, weightX2;");
        add("ADD b, weightY, weightY2;");
        add("DP4 a.x, a, one;");
        add("DP4 a.y, b, one;");
        add("MUL a.x, a.x, a.y;");
        add("RCP a.x, a.x;");
        add("MUL yuv.rgb, yuv, a.x;");
    }

    private static String getWeight(String name, int point) {
        return (point < 4 ? name : name + "2") + "." + "xyzw".charAt(point % 4);
    }

    /**
     * Finds the weights of four points of a row or column, which depend on their
     * distances: (1 - (distance / half)^2)^2.
     *
     * @param first
     *            the first of them.
     */
    private void addWeights(String result, String fraction, int first) {
        double half = BLUR_POINTS / 2.0;
        double[] distances = new double[4];
        double[] used = new double[4];
        for (int i = 0; i < 4; i++) {
            distances[i] = half - 1 - (first + i);
            used[i] = first + i < BLUR_POINTS ? 1 : 0;
        }
        add("ADD a, " + fraction + ", " + vector(distances) + ";");
        add("MUL a, a, " + vector(1 / half) + ";");
        add("MAD a, -a, a, one;");
        add("MUL a, a, a;");
        add("MUL " + result + ", a, " + vector(used) + ";");
    }

    /**
     * Converts the colors of the picture (yuv) to those of the screen (rgb).
     */
    private void addColors() {
        double[] weights = getLumaWeights(colors.matrix());
        double[][] matrix = getMatrix(colors, picture.bits);
        // The textures with more than 8 bits have the values in 16 bits
        double scale = picture.bits == 8 ? 1 : 65535.0 / ((1 << picture.bits) - 1);
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                matrix[i][j] *= scale;
            }
        }
        add("MAD rgb, yuv.r, " + vector(matrix[0]) + ", " + vector(matrix[3]) + ";");
        add("MAD rgb, yuv.g, " + vector(matrix[1]) + ", rgb;");
        add("MAD_SAT rgb, yuv.b, " + vector(matrix[2]) + ", rgb;");
        if (colors.isHdr()) {
            if (colors.transfer() == VideoColors.PQ) {
                addPq();
            } else {
                addHlg(weights);
            }
            addSdr();
            weights = getLumaWeights(VideoColors.BT709);
        }
        if (view.gray) {
            add("DP3 rgb, rgb, " + vector(weights) + ";");
        }
    }

    /**
     * @return how to convert a picture to red, green and blue, from 0 to 1: what
     *         they get of its three planes, whose values are from 0 to 1 too, and
     *         what is added to them.
     */
    static double[][] getMatrix(VideoColors colors, int bits) {
        double[] weights = getLumaWeights(colors.matrix());
        double red = weights[0];
        double green = weights[1];
        double blue = weights[2];
        double max = (1 << bits) - 1;
        double unit = 1 << (bits - 8);
        boolean full = colors.range() == VideoColors.FULL;
        double black = full ? 0 : 16 * unit / max;
        double y = full ? 1 : max / (219 * unit);
        double c = full ? 1 : max / (224 * unit);
        double[] u = { 0, -2 * (1 - blue) * blue / green * c, 2 * (1 - blue) * c };
        double[] v = { 2 * (1 - red) * c, -2 * (1 - red) * red / green * c, 0 };
        double[] offset = new double[3];
        for (int i = 0; i < 3; i++) {
            offset[i] = -black * y - 128 * unit / max * (u[i] + v[i]);
        }
        return new double[][] { { y, y, y }, u, v, offset };
    }

    /**
     * @return how much red, green and blue are in the brightness.
     */
    static double[] getLumaWeights(int matrix) {
        switch (matrix) {
            case VideoColors.BT709:
                return new double[] { 0.2126, 0.7152, 0.0722 };
            case VideoColors.FCC:
                return new double[] { 0.30, 0.59, 0.11 };
            case VideoColors.SMPTE240M:
                return new double[] { 0.212, 0.701, 0.087 };
            case VideoColors.BT2020:
            case VideoColors.BT2020 + 1:
                return new double[] { 0.2627, 0.6780, 0.0593 };
            default:
                return new double[] { 0.299, 0.587, 0.114 };
        }
    }

    /**
     * Converts rgb from the PQ curve (SMPTE ST 2084) to light, 1 being the white of
     * the screen.
     */
    private void addPq() {
        add("PARAM pq = " + vector(1 / 78.84375, 1 / 0.1593017578125) + ";");
        addForEachColor("POW a.*, rgb.*, pq.x;");
        add("SUB b, a, " + vector(0.8359375) + ";");
        add("MAX b, b, " + vector(0) + ";");
        add("MAD a, -a, " + vector(18.6875) + ", " + vector(18.8515625) + ";");
        addForEachColor("RCP a.*, a.*;");
        add("MUL b, b, a;");
        addForEachColor("POW rgb.*, b.*, pq.y;");
        add("MUL rgb, rgb, " + vector(MAX_PQ / WHITE) + ";");
    }

    /**
     * Converts rgb from the HLG curve (ITU-R BT.2100) to light, 1 being the white of
     * the screen.
     */
    private void addHlg(double[] weights) {
        // Up to 0.5: x^2 / 3
        add("MUL a, rgb, rgb;");
        add("MUL a, a, " + vector(1 / 3.0) + ";");
        // From it: (e^((x - 0.55991073) / 0.17883277) + 0.28466892) / 12
        double scale = 1 / (0.17883277 * Math.log(2));
        add("MAD b, rgb, " + vector(scale) + ", " + vector(-0.55991073 * scale) + ";");
        addForEachColor("EX2 b.*, b.*;");
        add("MAD b, b, " + vector(1 / 12.0) + ", " + vector(0.28466892 / 12) + ";");
        add("SUB c, " + vector(0.5) + ", rgb;");
        add("CMP rgb, c, b, a;");
        // From the light of the scene to that of the screen
        add("PARAM hlg = " + vector(0.2, MAX_HLG / WHITE, 0.000001) + ";");
        add("DP3 a.x, rgb, " + vector(weights) + ";");
        add("MAX a.x, a.x, hlg.z;");
        add("POW a.x, a.x, hlg.x;");
        add("MUL a.x, a.x, hlg.y;");
        add("MUL rgb, rgb, a.x;");
    }

    /**
     * Converts the light of an HDR video (rgb, 1 being the white of the screen) to
     * the colors of the screen. What is brighter than it can show is compressed, not
     * cut, so that its details are seen.
     */
    private void addSdr() {
        add("DP3 a.r, rgb, " + vector(BT2020_TO_BT709[0]) + ";");
        add("DP3 a.g, rgb, " + vector(BT2020_TO_BT709[1]) + ";");
        add("DP3 a.b, rgb, " + vector(BT2020_TO_BT709[2]) + ";");
        // The three colors are multiplied by the same number, not to change them, found
        // for the brightest one
        double[] curve = getCurve();
        add("PARAM curve = " + vector(curve[0], curve[1], -KNEE, curve[2]) + ";");
        add("PARAM sdr = " + vector(1 / GAMMA, 0.000001) + ";");
        add("MAX c.x, a.r, a.g;");
        add("MAX c.x, c.x, a.b;");
        add("MAX c.x, c.x, sdr.y;");
        add("ADD b, c.x, curve;");
        add("MUL b.y, b.y, c.x;");
        add("RCP b.y, b.y;");
        add("MUL b.x, b.x, b.y;");
        add("MUL b.x, b.x, curve.w;");
        add("CMP b.x, b.z, one, b.x;");
        add("MUL_SAT rgb, a, b.x;");
        addForEachColor("POW rgb.*, rgb.*, sdr.x;");
    }

    /**
     * @return numbers p, q and r of the curve that compresses the light x from the
     *         knee: it becomes (x + p) / (x + q) * r.
     */
    static double[] getCurve() {
        double max = MAX_PQ / WHITE;
        double p = -KNEE * KNEE * (max - 1) / (KNEE * KNEE - 2 * KNEE + max);
        double q = (KNEE * KNEE - 2 * KNEE * max + max) / (max - 1);
        double r = (q * q + 2 * q * KNEE + KNEE * KNEE) / (q - p);
        return new double[] { p, q, r };
    }
}
