package iped.engine.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.apache.tika.parser.ParseContext;
import org.junit.Test;

import iped.engine.config.OCRConfig;
import iped.engine.config.OCRTestFixtures;
import iped.engine.config.ParsingTaskConfig;
import iped.parsers.misc.PDFTextOptions;
import iped.parsers.standard.RawStringOptions;
import iped.parsers.standard.RawStringParser;
import iped.utils.UTF8Properties;

public class ParsingOptionsFactoryTest {

    private static ParsingTaskConfig parsingConfig(String... keysAndValues) {
        UTF8Properties properties = new UTF8Properties();
        // 'auto' would need the OCR configuration
        properties.setProperty(ParsingTaskConfig.NUM_EXTERNAL_PARSERS, "2");
        for (int i = 0; i < keysAndValues.length; i += 2) {
            properties.setProperty(keysAndValues[i], keysAndValues[i + 1]);
        }
        ParsingTaskConfig config = new ParsingTaskConfig();
        config.processProperties(properties);
        return config;
    }

    private static OCRConfig ocrConfig(String enabled, String maxPdfTextSize) {
        UTF8Properties properties = OCRTestFixtures.properties(enabled);
        properties.setProperty("maxPDFTextSize2OCR", maxPdfTextSize);
        OCRConfig config = new OCRConfig();
        config.processProperties(properties);
        return config;
    }

    @Test
    public void testDefaultConfigurationGivesDefaultOptions() {
        ParsingTaskConfig config = parsingConfig();
        assertEquals(RawStringOptions.DEFAULT, ParsingOptionsFactory.rawStringOptions(config));
        assertEquals(PDFTextOptions.DEFAULT, ParsingOptionsFactory.pdfTextOptions(config, ocrConfig("false", "100")));
    }

    @Test
    public void testRawStringOptionsFromConfiguration() {
        ParsingTaskConfig config = parsingConfig("minRawStringSize", "6", "rawStrings", RawStringParser.ALL);
        assertEquals(new RawStringOptions(6, true), ParsingOptionsFactory.rawStringOptions(config));

        config = parsingConfig("minRawStringSize", "3", "rawStrings", RawStringParser.LATIN1);
        assertEquals(new RawStringOptions(3, false), ParsingOptionsFactory.rawStringOptions(config));
    }

    @Test
    public void testPdfTextOptionsFromConfiguration() {
        ParsingTaskConfig config = parsingConfig("sortPDFChars", "true", "processImagesInPDFs", "true");
        assertEquals(new PDFTextOptions(true, true, 250),
                ParsingOptionsFactory.pdfTextOptions(config, ocrConfig("true", "250")));

        // as before, the OCR options are only taken when OCR is enabled
        assertEquals(new PDFTextOptions(true, true, 100),
                ParsingOptionsFactory.pdfTextOptions(config, ocrConfig("false", "250")));
    }

    @Test
    public void testNothingIsAddedWithoutConfiguration() {
        ParseContext context = new ParseContext();
        ParsingOptionsFactory.addTo(context, null);
        assertNull(context.get(RawStringOptions.class));
        assertNull(context.get(PDFTextOptions.class));
    }
}
