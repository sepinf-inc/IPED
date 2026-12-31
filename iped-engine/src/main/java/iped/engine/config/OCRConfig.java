package iped.engine.config;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.Path;

import iped.utils.UTF8Properties;

public class OCRConfig extends AbstractPropertiesConfigurable {

    private static final long serialVersionUID = 1L;

    private static final String CONFIG_FILE0 = "IPEDConfig.txt"; //$NON-NLS-1$
    public static final String CONFIG_FILE = "conf/OCRConfig.txt"; //$NON-NLS-1$

    private Boolean enableOCR;
    private boolean skipKnownFiles;
    private String ocrLanguage;
    private long minFileSize2OCR;
    private long maxFileSize2OCR;
    private int minImageSide2OCR;
    private int pageSegMode;
    private int pdfToImgResolution;
    private String pdfToImgLib;
    private String externalPdfToImgConv;
    private String externalConvMaxMem;
    private int externalConvMaxWorkers;
    private int externalConvIdleTimeout = 60;
    private int maxPdfTextSize2OCR;
    private float maxPdfUnmappedChars2OCR = 10;
    private String processNonStandard;
    private int maxConvImageSize;

    public static final DirectoryStream.Filter<Path> filter = new Filter<Path>() {
        @Override
        public boolean accept(Path entry) throws IOException {
            return entry.endsWith(CONFIG_FILE0) || entry.endsWith(CONFIG_FILE);
        }
    };

    @Override
    public Filter<Path> getResourceLookupFilter() {
        return filter;
    }

    @Override
    public void processConfig(Path resource) throws IOException {
        UTF8Properties loaded = new UTF8Properties();
        loaded.load(resource.toFile());
        if (resource.endsWith(CONFIG_FILE) && loaded.containsKey("enableOCR")) { //$NON-NLS-1$
            throw new IOException("Deprecated enableOCR entry in " + resource
                    + ". Remove enableOCR from OCRConfig.txt and configure it in IPEDConfig.txt.");
        }
        properties.putAll(loaded);
        processProperties(properties);
    }

    @Override
    public void processProperties(UTF8Properties properties) {

        String value = properties.getProperty("enableOCR");
        if (value != null && !value.trim().isEmpty()) {
            enableOCR = Boolean.valueOf(value.trim());
        } else if (enableOCR == null) {
            enableOCR = false;
        }

        value = properties.getProperty("OCRLanguage"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            ocrLanguage = value.trim();
        }

        skipKnownFiles = properties.getBooleanProperty("skipKnownFiles", skipKnownFiles);
        minFileSize2OCR = properties.getLongProperty("minFileSize2OCR", minFileSize2OCR);
        maxFileSize2OCR = properties.getLongProperty("maxFileSize2OCR", maxFileSize2OCR);
        minImageSide2OCR = properties.getIntProperty("minImageSide2OCR", minImageSide2OCR);
        pageSegMode = properties.getIntProperty("pageSegMode", pageSegMode);
        pdfToImgResolution = properties.getIntProperty("pdfToImgResolution", pdfToImgResolution);

        value = properties.getProperty("pdfToImgLib"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            pdfToImgLib = value.trim();
        }

        value = properties.getProperty("externalPdfToImgConv"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            externalPdfToImgConv = value.trim();
        }

        value = properties.getProperty("externalConvMaxMem"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            externalConvMaxMem = value.trim();
        }

        externalConvMaxWorkers = properties.getIntProperty("externalConvMaxWorkers", 0, "default");
        externalConvIdleTimeout = properties.getIntProperty("externalConvIdleTimeout", externalConvIdleTimeout);

        maxPdfTextSize2OCR = properties.getIntProperty("maxPDFTextSize2OCR", maxPdfTextSize2OCR);

        value = properties.getProperty("maxPDFUnmappedChars2OCR");
        if (value != null && !value.trim().isEmpty()) {
            maxPdfUnmappedChars2OCR = Float.parseFloat(value.trim());
        }

        value = properties.getProperty("processNonStandard");
        if (value != null && !value.trim().isEmpty()) {
            processNonStandard = value.trim();
        }

        maxConvImageSize = properties.getIntProperty("maxConvImageSize", maxConvImageSize);
    }

    public Boolean isOCREnabled() {
        return enableOCR;
    }

    public Boolean isSkipKnownFiles() {
        return skipKnownFiles;
    }

    public String getOcrLanguage() {
        return ocrLanguage;
    }

    public long getMinFileSize2OCR() {
        return minFileSize2OCR;
    }

    public long getMaxFileSize2OCR() {
        return maxFileSize2OCR;
    }

    /**
     * @return the minimum length in pixels of the longest side of the images, or 0
     *         if images of any dimension are read
     */
    public int getMinImageSide2OCR() {
        return minImageSide2OCR;
    }

    public int getPageSegMode() {
        return pageSegMode;
    }

    public int getPdfToImgResolution() {
        return pdfToImgResolution;
    }

    public String getPdfToImgLib() {
        return pdfToImgLib;
    }

    public String getExternalPdfToImgConv() {
        return externalPdfToImgConv;
    }

    public String getExternalConvMaxMem() {
        return externalConvMaxMem;
    }

    /**
     * @return the maximum number of external conversion workers, or 0 for the
     *         default
     */
    public int getExternalConvMaxWorkers() {
        return externalConvMaxWorkers;
    }

    public int getExternalConvIdleTimeout() {
        return externalConvIdleTimeout;
    }

    public int getMaxPdfTextSize2OCR() {
        return maxPdfTextSize2OCR;
    }

    public float getMaxPdfUnmappedChars2OCR() {
        return maxPdfUnmappedChars2OCR;
    }

    public String getProcessNonStandard() {
        return processNonStandard;
    }

    public int getMaxConvImageSize() {
        return maxConvImageSize;
    }

}
