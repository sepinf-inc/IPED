package iped.engine.config;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.Path;

import iped.engine.util.SizeParser;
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
    private int pageSegMode;
    private int pdfToImgResolution;
    private String pdfToImgLib;
    private String externalPdfToImgConv;
    private String externalConvMaxMem;
    private int maxPdfTextSize2OCR;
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

        String value = properties.getProperty("enableOCR"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            enableOCR = Boolean.valueOf(value.trim());
        } else if (enableOCR == null) {
            enableOCR = false;
        }

        value = properties.getProperty("OCRLanguage"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            ocrLanguage = value.trim();
        }

        value = properties.getProperty("skipKnownFiles"); //$NON-NLS-1$
        if (value != null && !value.isBlank()) {
            skipKnownFiles = Boolean.valueOf(value.trim());
        }

        value = properties.getProperty("minFileSize2OCR"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            minFileSize2OCR = SizeParser.parseLong(value);
        }

        value = properties.getProperty("maxFileSize2OCR"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            maxFileSize2OCR = SizeParser.parseLong(value);
        }

        value = properties.getProperty("pageSegMode"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            pageSegMode = SizeParser.parseInt(value);
        }

        value = properties.getProperty("pdfToImgResolution"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            pdfToImgResolution = SizeParser.parseInt(value);
        }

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

        value = properties.getProperty("maxPDFTextSize2OCR"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty()) {
            maxPdfTextSize2OCR = SizeParser.parseInt(value);
        }

        value = properties.getProperty("processNonStandard");
        if (value != null && !value.trim().isEmpty()) {
            processNonStandard = value.trim();
        }

        value = properties.getProperty("maxConvImageSize");
        if (value != null && !value.trim().isEmpty()) {
            maxConvImageSize = SizeParser.parseInt(value);
        }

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

    public int getMaxPdfTextSize2OCR() {
        return maxPdfTextSize2OCR;
    }

    public String getProcessNonStandard() {
        return processNonStandard;
    }

    public int getMaxConvImageSize() {
        return maxConvImageSize;
    }

}
