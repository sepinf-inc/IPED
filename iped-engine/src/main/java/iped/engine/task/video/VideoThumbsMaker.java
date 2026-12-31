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

import iped.data.IItem;
import iped.io.SeekableInputStream;
import iped.utils.IOUtil;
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

    /**
     * Reads in a row that give no bytes, from a stream with a problem, taken as an
     * error.
     */
    private static final int MAX_EMPTY_READS = 1000;

    private Boolean videoThumbsOriginalDimension = false;
    private int maxDimensionSize = 1024;
    private int compression = 50;
    private String numFramesEquation;
    private ScriptEngine scriptEngine;
    private int timeoutProcess = 45000;
    private int timeoutInfo = 15000;
    private boolean verbose = false;
    private boolean keepFrames = false;

    /**
     * Makes the thumbs of an item from its file, if it has one, else from its
     * content, which the helper process reads through this one: a temporary copy
     * would copy the whole video, of which only some parts are read. If one was
     * already made to read the item, e.g. from a UFDR file, it becomes the one of
     * the item, to be deleted with it.
     */
    public VideoProcessResult createThumbs(IItem item, List<VideoThumbsOutputConfig> outs) throws Exception {
        if (!IOUtil.hasFile(item) && !item.hasTmpFile()) {
            try (SeekableInputStream in = item.getSeekableInputStream()) {
                if (IOUtil.getTemporaryFile(in) == null) {
                    return createThumbs(in, in.size(), item.getName(), outs);
                }
            }
        }
        return createThumbs(item.getTempFile(), outs);
    }

    /**
     * Extracts frames of a video and makes an image with them for each output.
     */
    public VideoProcessResult createThumbs(File in, List<VideoThumbsOutputConfig> outs) throws Exception {
        return createThumbs(in, null, in.getName(), outs);
    }

    /**
     * Extracts frames of a video that is not a file and makes an image with them
     * for each output. The helper process reads the video through this one, only
     * the parts it needs: no temporary copy of the whole video is made.
     *
     * @param size
     *            of the video, in bytes.
     * @param name
     *            of the video, which helps detecting its format.
     */
    public VideoProcessResult createThumbs(SeekableInputStream in, long size, String name,
            List<VideoThumbsOutputConfig> outs) throws Exception {
        return createThumbs(null, getReader(in, size), name, outs);
    }

    /**
     * @return a reader of the stream for the helper process.
     */
    static FFmpegLibs.Reader getReader(SeekableInputStream in, long size) {
        return new FFmpegLibs.Reader() {

            @Override
            public long size() {
                return size;
            }

            @Override
            public int read(long position, byte[] buffer, int length) throws IOException {
                if (position >= size) {
                    return -1;
                }
                if (in.position() != position) {
                    in.seek(position);
                }
                int total = 0;
                int empty = 0;
                while (total < length) {
                    int n = in.read(buffer, total, length - total);
                    if (n < 0) {
                        break;
                    }
                    if (n > 0) {
                        empty = 0;
                    } else if (++empty >= MAX_EMPTY_READS) {
                        throw new IOException("Nothing was read at " + (position + total));
                    }
                    total += n;
                }
                return total > 0 ? total : -1;
            }
        };
    }

    // The video is a file or read through a reader
    private VideoProcessResult createThumbs(File file, FFmpegLibs.Reader reader, String name,
            List<VideoThumbsOutputConfig> outs) throws Exception {

        long start = System.currentTimeMillis();
        VideoProcessResult result = new VideoProcessResult();
        // What the logs show of the video
        Object in = file != null ? file : name;

        int maxThumbs = 0;
        int maxSize = 0;
        for (VideoThumbsOutputConfig config : outs) {
            maxThumbs = Math.max(maxThumbs, config.getColumns() * config.getRows());
            maxSize = Math.max(maxSize, config.getThumbSize());
        }
        int cells = maxThumbs;

        List<BufferedImage> images = new ArrayList<>();
        List<byte[]> frames = new ArrayList<>();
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
        try {
            FFmpegVideo.Info info = file != null ? helper.open(file, timeoutInfo)
                    : helper.open(reader, name, timeoutInfo);
            if (info == null) {
                reusable = true;
                result.setTimeout(helper.isOpenTimeout());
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
                    frames.add(toJpeg(resize(image, subitem.width, subitem.height)));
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
            if (helper.getReadError() != null) {
                logger.warn("{} could not be read to its end to make its thumbs: {}", in,
                        helper.getReadError().toString());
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
            FFmpegHelper.release(helper, reusable);
        }

        if (images.isEmpty()) {
            return result;
        }
        if (transposed) {
            transpose(result.getDimension());
        }
        result.setFrames(frames);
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
        if (config.getOutFile() != null) {
            ImageUtil.saveJpegWithMetadata(img, config.getOutFile(), comment, compression);
        } else if (result.getPreviewJpeg() == null) {
            // No file to write it to: kept in memory
            result.setPreviewJpeg(ImageUtil.getJpegWithMetadata(img, comment, compression));
        }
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

    public void setVerbose(boolean verbose) {
        this.verbose = verbose;
    }
}
