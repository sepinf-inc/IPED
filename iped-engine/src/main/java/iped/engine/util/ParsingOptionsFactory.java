package iped.engine.util;

import org.apache.tika.parser.ParseContext;

import iped.engine.config.ConfigurationManager;
import iped.engine.config.OCRConfig;
import iped.engine.config.ParsingTaskConfig;
import iped.parsers.misc.PDFTextOptions;
import iped.parsers.standard.RawStringOptions;

/**
 * Builds the options that parsers take from the {@link ParseContext} out of the
 * IPED configuration. Every context created to parse an item with the IPED
 * parsers must receive them with {@link #addTo(ParseContext)}, otherwise the
 * parsers use their default options.
 */
public final class ParsingOptionsFactory {

    private ParsingOptionsFactory() {
    }

    /**
     * Adds to the context the options of the loaded configuration.
     */
    public static void addTo(ParseContext context) {
        addTo(context, ConfigurationManager.get());
    }

    /**
     * Adds to the context the options of the given configuration. Without a loaded
     * configuration nothing is added and the parsers use their default options.
     */
    public static void addTo(ParseContext context, ConfigurationManager configurationManager) {
        if (configurationManager == null) {
            return;
        }
        ParsingTaskConfig parsingConfig = configurationManager.findObject(ParsingTaskConfig.class);
        if (parsingConfig == null) {
            return;
        }
        OCRConfig ocrConfig = configurationManager.findObject(OCRConfig.class);
        context.set(RawStringOptions.class, rawStringOptions(parsingConfig));
        context.set(PDFTextOptions.class, pdfTextOptions(parsingConfig, ocrConfig));
    }

    public static RawStringOptions rawStringOptions(ParsingTaskConfig parsingConfig) {
        return new RawStringOptions(parsingConfig.getMinRawStringSize(), parsingConfig.getRawStrings());
    }

    public static PDFTextOptions pdfTextOptions(ParsingTaskConfig parsingConfig, OCRConfig ocrConfig) {
        // the OCR options are only taken from the configuration when OCR is enabled
        int maxCharsToOcr = ocrConfig != null && ocrConfig.isOCREnabled() ? ocrConfig.getMaxPdfTextSize2OCR()
                : PDFTextOptions.DEFAULT_MAX_CHARS_TO_OCR;
        return new PDFTextOptions(parsingConfig.isSortPDFChars(), parsingConfig.isProcessImagesInPDFs(),
                maxCharsToOcr);
    }
}
