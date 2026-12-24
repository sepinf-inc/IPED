package iped.engine.task.video;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import javax.script.ScriptException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.utils.ImageUtil;

/**
 * Classe principal de geração de imagens com cenas extraídas de vídeos. Utiliza
 * as bibliotecas do FFmpeg, em processos auxiliares (ver {@link FFmpegHelper}),
 * para a extração de frames e na sequência monta uma imagem única no layout
 * especificado de linhas e colunas.
 *
 * @author Wladimir Leite
 */
public class VideoThumbsMaker {

    private static final Logger logger = LoggerFactory.getLogger(VideoThumbsMaker.class);

    private Boolean videoThumbsOriginalDimension = false;
    private int maxDimensionSize = 1024;
    private int compression = 50;
    private String numFramesEquation;
    private ScriptEngine scriptEngine;
    private int timeoutProcess = 45000;
    private int timeoutInfo = 15000;
    private boolean verbose = false;
    private boolean keepFrames = false;
    private long maxFramesInMemory = VideoProcessResult.MAX_FRAMES_IN_MEMORY;
    // The helper in use, killed if the processing is interrupted
    private volatile FFmpegHelper current;

    /**
     * Extracts frames of a video and makes an image with them for each output.
     * The result must be closed: it may hold frames in temporary files.
     */
    public VideoProcessResult createThumbs(File in, List<VideoThumbsOutputConfig> outs) throws Exception {
        VideoProcessResult result = new VideoProcessResult(maxFramesInMemory);
        try {
            return createThumbs(in, outs, result);
        } catch (Throwable e) {
            // The frames written so far are deleted
            result.close();
            throw e;
        }
    }

    private VideoProcessResult createThumbs(File in, List<VideoThumbsOutputConfig> outs, VideoProcessResult result)
            throws Exception {

        long start = System.currentTimeMillis();
        int maxThumbs = 0;
        int maxSize = 0;
        for (VideoThumbsOutputConfig config : outs) {
            maxThumbs = Math.max(maxThumbs, config.getColumns() * config.getRows());
            maxSize = Math.max(maxSize, config.getThumbSize());
        }
        int cells = maxThumbs;

        List<BufferedImage> images = new ArrayList<>();
        boolean transposed = false;
        FFmpegHelper helper;
        try {
            helper = FFmpegHelper.acquire();
        } catch (IOException e) {
            // Logged by FFmpegHelper, which gives up after a few failures
            logger.debug("No FFmpeg helper for {}: {}", in, e.toString());
            return result;
        }
        boolean reusable = false;
        current = helper;
        try {
            FFmpegVideo.Info info = helper.open(in, timeoutInfo);
            if (info == null) {
                reusable = true;
                return result;
            }
            info.copyTo(result);
            Dimension dimension = result.getDimension();
            if (dimension == null) {
                helper.close();
                reusable = true;
                return result;
            }

            if (numFramesEquation != null) {
                maxThumbs = Math.max(maxThumbs, getNumFramesFromJSEquation(result.getVideoDuration() / 1000) + 1);
            }
            Dimension targetDimension = videoThumbsOriginalDimension ? dimension
                    : getTargetDimension(maxSize, dimension);
            // The frames are rotated as the video asks for before they are scaled
            transposed = Math.abs(result.getRotation()) % 180 == 90;
            Dimension shown = transposed ? new Dimension(dimension.height, dimension.width) : dimension;
            int width = transposed ? targetDimension.height : targetDimension.width;
            int height = transposed ? targetDimension.width : targetDimension.height;
            Dimension cell = getCellSize(maxSize, shown);
            Dimension subitem = keepFrames ? getSubitemSize(maxSize, shown) : null;
            // With many frames (numFramesEquation), the grid needs only some
            int step = Math.max(1, maxThumbs / (2 * Math.max(1, cells)));
            int[] count = { 0 };

            FFmpegVideo.ExtractResult extract = helper.extract(maxThumbs, width, height, timeoutProcess, image -> {
                if (subitem != null) {
                    // Kept in files when they are many (numFramesEquation)
                    result.addFrame(toJpeg(resize(image, subitem.width, subitem.height)));
                }
                if (count[0]++ % step != 0) {
                    return;
                }
                // Only the size the grid needs is kept
                if (image.getWidth() > cell.width || image.getHeight() > cell.height) {
                    image = resize(image, Math.min(image.getWidth(), cell.width),
                            Math.min(image.getHeight(), cell.height));
                }
                images.add(image);
            });
            reusable = true;
            result.setExtractResult(extract);
            result.setTimeout(extract.timeout);
            if (verbose) {
                logger.info("Video thumbs of {}: {}", in, extract);
            }
            if (extract.error != null) {
                // Frames of broken videos: the others are kept
                logger.debug("Error extracting the frames of {}: {}", in, extract.error);
            }

        } catch (FFmpegHelper.HelperTimeoutException e) {
            result.setTimeout(true);
            logger.warn("{} ({})", e.getMessage(), in);

        } catch (FFmpegHelper.HelperCrashException e) {
            logger.warn("{} while making the thumbs of {}", e.getMessage(), in);

        } finally {
            current = null;
            FFmpegHelper.release(helper, reusable);
        }

        if (images.isEmpty()) {
            return result;
        }
        if (transposed) {
            transpose(result.getDimension());
        }
        for (VideoThumbsOutputConfig config : outs) {
            generateGridImage(config, images, result.getDimension(), result);
        }

        result.setTimeout(false);
        result.setSuccess(true);
        result.setProcessingTime(System.currentTimeMillis() - start);
        return result;
    }

    private void transpose(Dimension d) {
        int aux = d.height;
        d.height = d.width;
        d.width = aux;
    }

    private Dimension getTargetDimension(int maxSize, Dimension srcDimension) {
        double zoom = maxSize / (double) Math.max(1, Math.max(srcDimension.height, srcDimension.width));
        int w = (int) Math.round(srcDimension.width * zoom);
        int h = (int) Math.round(srcDimension.height * zoom);
        return new Dimension(Math.max(1, w), Math.max(1, h));
    }

    /**
     * @return the size of the frames in the grid image, see generateGridImage.
     */
    private Dimension getCellSize(int size, Dimension dimension) {
        int w, h;
        if (dimension.width >= dimension.height) {
            w = size;
            h = dimension.height * w / dimension.width;
        } else {
            h = size;
            w = dimension.width * h / dimension.height;
        }
        return new Dimension(Math.max(1, Math.min(w, maxDimensionSize)), Math.max(1, Math.min(h, maxDimensionSize)));
    }

    /**
     * @return the size of the frames kept as subitems.
     */
    private Dimension getSubitemSize(int size, Dimension dimension) {
        if (videoThumbsOriginalDimension) {
            return new Dimension(Math.max(1, Math.min(dimension.width, maxDimensionSize)),
                    Math.max(1, Math.min(dimension.height, maxDimensionSize)));
        }
        return getCellSize(size, dimension);
    }

    private static BufferedImage resize(BufferedImage image, int width, int height) {
        if (image.getWidth() == width && image.getHeight() == height) {
            return image;
        }
        BufferedImage resized = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
        Graphics2D g2 = resized.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.drawImage(image, 0, 0, width, height, null);
        g2.dispose();
        return resized;
    }

    private byte[] toJpeg(BufferedImage image) throws IOException {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageUtil.writeCompressedJPG(image, jpeg, compression);
        return jpeg.toByteArray();
    }

    private void generateGridImage(VideoThumbsOutputConfig config, List<BufferedImage> images, Dimension dimension,
            VideoProcessResult result) throws IOException {

        images = new ArrayList<>(images);
        if (images.size() > config.getRows() * config.getColumns()) {
            images.remove(0);
        }
        if (images.size() > config.getRows() * config.getColumns()) {
            images.remove(images.size() - 1);
        }
        double rate = images.size() * 0.999 / (config.getRows() * config.getColumns());
        int border = config.getBorder();
        // setting dimension for gallery thumbs
        Dimension cell = getCellSize(config.getThumbSize(), dimension);
        int w = cell.width;
        int h = cell.height;

        BufferedImage img = new BufferedImage(2 + config.getColumns() * (w + border) + border,
                2 + config.getRows() * (h + border) + border, BufferedImage.TYPE_INT_BGR);
        Graphics2D g2 = (Graphics2D) img.getGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        g2.setColor(new Color(222, 222, 222));
        g2.fillRect(0, 0, img.getWidth(), img.getHeight());
        g2.setColor(new Color(22, 22, 22));
        g2.drawRect(0, 0, img.getWidth() - 1, img.getHeight() - 1);

        double pos = rate * 0.4;
        for (int i = 0; i < config.getRows(); i++) {
            int y = 1 + i * (h + border) + border;
            for (int j = 0; j < config.getColumns(); j++) {
                int x = 1 + j * (w + border) + border;
                BufferedImage in = images.get(Math.min(images.size() - 1, (int) pos));
                g2.drawImage(in, x, y, w, h, null);
                pos += rate;
            }
        }
        g2.dispose();
        String comment = "Frames=" + config.getRows() + "x" + config.getColumns();
        ImageUtil.saveJpegWithMetadata(img, config.getOutFile(), comment, compression);
        if (result.getPreview() == null) {
            result.setPreview(img, comment);
        }
    }

    private int getNumFramesFromJSEquation(long duration) {
        if (scriptEngine == null) {
            ScriptEngineManager manager = new ScriptEngineManager();
            scriptEngine = manager.getEngineByExtension("js"); // $NON-NLS-1$
        }
        scriptEngine.put("duration", duration);
        try {
            Object result = scriptEngine.eval(numFramesEquation);
            return ((Number) result).intValue();

        } catch (ScriptException e) {
            throw new RuntimeException(e);
        }
    }

    public void setNumFramesEquation(String numFramesEquation) {
        this.numFramesEquation = numFramesEquation;
    }

    public void setVideoThumbsOriginalDimension(Boolean videoThumbsOriginalDimension) {
        this.videoThumbsOriginalDimension = videoThumbsOriginalDimension;
    }

    public void setMaxDimensionSize(int maxDimensionSize) {
        this.maxDimensionSize = maxDimensionSize;
    }

    public void setCompression(int compression) {
        this.compression = compression;
    }

    public Boolean getVideoThumbsOriginalDimension() {
        return videoThumbsOriginalDimension;
    }

    public void setTimeoutProcess(int timeoutProcess) {
        this.timeoutProcess = timeoutProcess;
    }

    public void setTimeoutInfo(int timeoutInfo) {
        this.timeoutInfo = timeoutInfo;
    }

    /**
     * @param keepFrames
     *            if the frames are kept in the result, as JPEG images, to be added
     *            as subitems.
     */
    public void setKeepFrames(boolean keepFrames) {
        this.keepFrames = keepFrames;
    }

    /**
     * @param bytes
     *            of the frames kept held in memory, beyond which they go to files.
     *            For tests.
     */
    void setMaxFramesInMemory(long bytes) {
        this.maxFramesInMemory = bytes;
    }

    public void setVerbose(boolean verbose) {
        this.verbose = verbose;
    }

    /**
     * Stops the video being processed, if any: the processing is interrupted.
     */
    public void interrupt() {
        FFmpegHelper helper = current;
        if (helper != null) {
            helper.abort();
        }
    }
}
