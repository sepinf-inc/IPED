package iped.engine.config;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import iped.utils.UTF8Properties;

public class ImageThumbTaskConfig extends AbstractTaskPropertiesConfig {

    private static final long serialVersionUID = 1L;

    private static final String ENABLE_PROP = "enableImageThumbs"; //$NON-NLS-1$

    private static final String CONFIG_FILE = "ImageThumbsConfig.txt"; //$NON-NLS-1$

    public static final int DEFAULT_THUMB_SIZE = 256;

    private boolean enableExternalConv = true;
    private boolean useGraphicsMagick = false;
    private boolean extractThumb = true;
    private boolean logGalleryRendering = false;
    private int minTimeout = 20;
    private int timeoutPerMB = 2;
    private int thumbSize = DEFAULT_THUMB_SIZE;
    private int galleryThreads = 1;
    private int lowResDensity = 96;
    private int highResDensity = 250;
    private int maxMPixelsInMemory = 32;
    private int maxViewImageSize = 2400;
    private int compression = 60;
    private final Set<String> mimesToCreateView = new HashSet<String>();

    public boolean isEnableExternalConv() {
        return enableExternalConv;
    }

    public boolean isUseGraphicsMagick() {
        return useGraphicsMagick;
    }

    public boolean isExtractThumb() {
        return extractThumb;
    }

    public boolean isLogGalleryRendering() {
        return logGalleryRendering;
    }

    public int getMinTimeout() {
        return minTimeout;
    }

    public int getTimeoutPerMB() {
        return timeoutPerMB;
    }

    public int getThumbSize() {
        return thumbSize;
    }

    public void setThumbSize(int value) {
        this.thumbSize = value;
    }

    public int getGalleryThreads() {
        return galleryThreads;
    }

    public int getLowResDensity() {
        return lowResDensity;
    }

    public int getHighResDensity() {
        return highResDensity;
    }

    public int getMaxMPixelsInMemory() {
        return maxMPixelsInMemory;
    }

    public int getMaxViewImageSize() {
        return maxViewImageSize;
    }

    public int getCompression() {
        return compression;
    }

    public Set<String> getMimesToCreateView() {
        return Collections.unmodifiableSet(mimesToCreateView);
    }

    @Override
    public String getTaskEnableProperty() {
        return ENABLE_PROP;
    }

    @Override
    public String getTaskConfigFileName() {
        return CONFIG_FILE;
    }

    @Override
    public void processProperties(UTF8Properties properties) {

        String value = properties.getProperty("enableExternalConv"); //$NON-NLS-1$
        if (value != null) {
            enableExternalConv = Boolean.valueOf(value.trim());
        }

        value = properties.getProperty("externalConversionTool"); //$NON-NLS-1$
        if (value != null && value.trim().equals("graphicsmagick")) {
            useGraphicsMagick = true;
        } else {
            useGraphicsMagick = false;
        }

        minTimeout = properties.getIntProperty("imgConvTimeout", minTimeout);
        timeoutPerMB = properties.getIntProperty("imgConvTimeoutPerMB", timeoutPerMB);
        galleryThreads = properties.getIntProperty("galleryThreads", Runtime.getRuntime().availableProcessors(), "default");

        thumbSize = properties.getIntProperty("imgThumbSize",thumbSize);

        value = properties.getProperty("extractThumb"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            extractThumb = Boolean.valueOf(value.trim());
        }

        value = properties.getProperty("logGalleryRendering"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            logGalleryRendering = Boolean.valueOf(value.trim());
        }

        lowResDensity = properties.getIntProperty("lowResDensity", lowResDensity);
        highResDensity = properties.getIntProperty("highResDensity", highResDensity);
        maxMPixelsInMemory = properties.getIntProperty("maxMPixelsInMemory", maxMPixelsInMemory);
        compression = properties.getIntProperty("compression", compression);

        value = properties.getProperty("mimesToCreateView");
        if (value != null) {
            String[] mimes = value.split(";");
            for (String mime : mimes) {
                mimesToCreateView.add(mime.trim());
            }
        }

        maxViewImageSize = properties.getIntProperty("maxViewImageSize", maxViewImageSize);
    }
}
