package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_display_rotation_get;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_TRC_ARIB_STD_B67;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_TRC_LINEAR;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_TRC_SMPTE2084;
import static iped.engine.task.video.FFmpegHeaders.AV_PIX_FMT_BGR0;

import java.io.Closeable;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import iped.engine.task.video.FFmpegApi.AVFrame;
import iped.engine.task.video.FFmpegApi.AVRational;

/**
 * Makes the pictures that the media player shows from the decoded frames: crops
 * and rotates them as the file asks for, scales them down to where they are
 * shown, and converts them to packed BGR with a byte of padding, the layout of
 * the images of Java with integer pixels.
 */
final class PlayerVideoFilter implements Closeable {

    /**
     * Size that blurred pictures are reduced to, as they need no details, and
     * radius of the blur in relation to it: those of the image viewer.
     */
    private static final int BLUR_SIZE = 512;
    private static final double BLUR_INTENSITY = 0.02;

    /**
     * Filters that convert the colors of HDR videos, as those of many phones, to
     * those of usual screens. Without them they look dark and faded. Also for the
     * frames of linear light, as those of the ProRes RAW decoder since FFmpeg 9,
     * which would look almost black.
     * <p>
     * They come after the frame was reduced, with a scale filter of their own: one
     * that does both converts all the pixels of the original frame, which is too
     * slow for 4K. The format between both keeps the colors of all the pixels of
     * the reduced frame, and enough bits for the dark ones.
     */
    private static final String FROM_HDR = ",format=yuv444p16|gbrp16,scale=out_primaries=bt709:out_transfer=bt709:out_range=pc";

    /**
     * How the frames are shown.
     *
     * @param maxWidth
     *            most pixels of a row. Smaller frames are not enlarged.
     * @param maxHeight
     *            most rows.
     * @param rotation
     *            asked by the user, in clockwise quarter turns, after that of the
     *            file.
     */
    record View(int maxWidth, int maxHeight, int rotation, boolean gray, boolean blur) {
    }

    private final String cropFilter;
    private final AVRational timeBase;
    private final AVRational sampleAspectRatio;
    private final int threads;
    private PlayerFilterGraph graph;
    // What the graph was built for
    private View view;
    private int[] matrix;
    private int format;
    private int width;
    private int height;
    private int colorSpace;
    private int colorRange;
    private int colorTransfer;
    private double aspect;

    /**
     * @param cropFilter
     *            that crops the frames as the file asks for, followed by a comma,
     *            or an empty string.
     * @param timeBase
     *            of the frames.
     * @param sampleAspectRatio
     *            of the stream, which prevails over that of the frames. Its
     *            numerator is 0 if it is not known.
     */
    PlayerVideoFilter(String cropFilter, AVRational timeBase, AVRational sampleAspectRatio, int threads) {
        this.cropFilter = cropFilter;
        this.timeBase = timeBase;
        this.sampleAspectRatio = sampleAspectRatio;
        this.threads = threads;
    }

    /**
     * @param frame
     *            decoded, prepared by {@link FFmpegVideo#prepareFrame}. It can be
     *            used again after it.
     * @param matrix
     *            display matrix of the frame, or null.
     * @param picture
     *            where the picture is given.
     * @return false if there is none.
     */
    boolean apply(AVFrame frame, int[] matrix, View view, AVFrame picture) throws IOException {
        if (graph == null || !view.equals(this.view) || !Arrays.equals(matrix, this.matrix) || format != frame.format()
                || width != frame.width() || height != frame.height() || colorSpace != frame.colorspace()
                || colorRange != frame.color_range() || colorTransfer != frame.color_trc()
                || aspect != getAspect(frame)) {
            close();
            this.view = view;
            this.matrix = matrix;
            format = frame.format();
            width = frame.width();
            height = frame.height();
            colorSpace = frame.colorspace();
            colorRange = frame.color_range();
            colorTransfer = frame.color_trc();
            aspect = getAspect(frame);
            build();
        }
        boolean ok = false;
        try {
            graph.add(frame);
            if (!graph.get(picture)) {
                return false;
            }
            if (picture.format() != AV_PIX_FMT_BGR0) {
                throw new IOException("Unexpected picture format " + picture.format());
            }
            ok = true;
            return true;
        } finally {
            if (!ok) {
                // Built again for the next frame
                close();
            }
        }
    }

    /**
     * @return the width of a pixel in relation to its height. That of the frames may
     *         change, e.g. when a TV program starts.
     */
    private double getAspect(AVFrame frame) {
        AVRational ratio = sampleAspectRatio.num() != 0 ? sampleAspectRatio : frame.sample_aspect_ratio();
        return ratio.num() > 0 && ratio.den() > 0 ? ratio.num() / (double) ratio.den() : 1;
    }

    private void build() throws IOException {
        Map<String, String> options = new HashMap<>();
        options.put("width", String.valueOf(width));
        options.put("height", String.valueOf(height));
        options.put("pix_fmt", String.valueOf(format));
        options.put("time_base", timeBase.num() + "/" + timeBase.den());
        options.put("colorspace", String.valueOf(colorSpace));
        options.put("range", String.valueOf(colorRange));

        // The size it is shown with, before rotating it
        double shownWidth = width * aspect;
        double shownHeight = height;
        boolean transposed = (getQuarterTurns(matrix) + view.rotation()) % 2 != 0;
        int maxWidth = transposed ? view.maxHeight() : view.maxWidth();
        int maxHeight = transposed ? view.maxWidth() : view.maxHeight();
        if (view.blur()) {
            maxWidth = Math.min(maxWidth, BLUR_SIZE);
            maxHeight = Math.min(maxHeight, BLUR_SIZE);
        }
        double scale = Math.min(1, Math.min(maxWidth / shownWidth, maxHeight / shownHeight));
        int scaledWidth = (int) Math.max(1, Math.round(shownWidth * scale));
        int scaledHeight = (int) Math.max(1, Math.round(shownHeight * scale));

        StringBuilder filters = new StringBuilder(cropFilter);
        filters.append("scale=").append(scaledWidth).append(':').append(scaledHeight);
        if (colorTransfer == AVCOL_TRC_SMPTE2084 || colorTransfer == AVCOL_TRC_ARIB_STD_B67
                || colorTransfer == AVCOL_TRC_LINEAR) {
            filters.append(FROM_HDR);
        }
        if (view.gray()) {
            filters.append(",format=gray");
        }
        if (view.blur()) {
            int radius = (int) Math.ceil(BLUR_INTENSITY * (scaledWidth + scaledHeight) / 2);
            filters.append(view.gray() ? "" : ",format=gbrp").append(",avgblur=sizeX=").append(Math.max(1, radius));
        }
        filters.append(",format=bgr0");
        // Rotated last, when it has the fewest pixels
        String rotation = FFmpegVideo.getRotationFilters(matrix);
        if (!rotation.isEmpty()) {
            filters.append(',').append(rotation, 0, rotation.length() - 1);
        }
        switch (view.rotation() & 3) {
            case 1:
                filters.append(",transpose=clock");
                break;
            case 2:
                filters.append(",hflip,vflip");
                break;
            case 3:
                filters.append(",transpose=cclock");
                break;
            default:
                break;
        }
        graph = new PlayerFilterGraph(true, options, filters.toString(), threads);
    }

    /**
     * @return the clockwise rotation that a display matrix asks for, in quarter
     *         turns from 0 to 3.
     */
    static int getQuarterTurns(int[] matrix) {
        if (matrix == null) {
            return 0;
        }
        double angle = av_display_rotation_get(matrix);
        // It is counterclockwise
        return Double.isNaN(angle) ? 0 : (int) Math.round(-angle / 90) & 3;
    }

    @Override
    public void close() {
        if (graph != null) {
            graph.close();
            graph = null;
        }
    }
}
