package iped.parsers.ocr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.util.BitSet;
import java.util.List;
import java.util.Properties;

import javax.imageio.ImageIO;

import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.SystemUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.misc.PDFTextParser;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.OCROutputFolder;
import iped.parsers.util.PDFToImage;
import iped.parsers.util.TestTools;
import iped.utils.ExternalImageConverter;

public class OCRParserTest {
    private static String OCR_OUTPUT_FOLDER_NAME = "ocr_output";
    private static Logger LOGGER = LoggerFactory.getLogger(OCRParser.class);
    private static Properties savedProperties;

    @Rule
    public TestName testName = new TestName();

    @BeforeClass
    public static void setUpTool() throws IOException {
        // Saved to be restored after the tests, so the properties set here (e.g. OCR
        // enabled) do not leak to other test classes running in the same JVM
        savedProperties = (Properties) System.getProperties().clone();

        if (SystemUtils.IS_OS_WINDOWS) {
            System.setProperty(OCRParser.TOOL_PATH_PROP, TestTools.dir("tesseract"));
        }

        // Checks if tesseract is present to then enable OCR parsing property
        try {
            String tesseractPath = System.getProperty(OCRParser.TOOL_PATH_PROP, "") + "tesseract";
            List<String> tessInfo = OCRParser.checkVersionInfo(tesseractPath, "-v");
            System.out.println("Detected tesseract version " + tessInfo.get(0));
            System.setProperty(OCRParser.ENABLE_PROP, "true");
        } catch (IOException | InterruptedException e) {
            LOGGER.error("Skipping tesseract tests...");
            e.printStackTrace();
        }
    }

    @AfterClass
    public static void tearDownTool() throws IOException {
        try {
            FileUtils.deleteDirectory(new File(OCR_OUTPUT_FOLDER_NAME));
        } finally {
            System.setProperties(savedProperties);
        }
    }


    @Test
    public void testOCRParserPNG() throws IOException, SAXException, TikaException, SQLException {
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        ItemInfo itemInfo = new ItemInfo(0, testName.getMethodName(), null, null, testName.getMethodName(), false);
        context.set(ItemInfo.class, itemInfo);
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, "image/png");
        context.set(OCROutputFolder.class, new OCROutputFolder(new File(OCR_OUTPUT_FOLDER_NAME)));
        System.setProperty(OCRParser.LANGUAGE_PROP, "por");

        String hts = "";
        try (OCRParser parser = new OCRParser();
            TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/test_OCR.png"))) {
            assumeTrue(parser.isEnabled());

            parser.parse(stream, handler, metadata, context);
            hts = handler.toString();

            assertTrue(hts.contains("Oi, tudo bem?"));
            assertTrue(hts.contains("Tudo certo, o que estamos fazendo"));
            assertTrue(hts.contains("aqui?"));
            assertTrue(hts.contains("Isso é um print para testar o"));
            assertTrue(hts.contains("OCRParser"));
            assertTrue(hts.contains("2:51 PM"));
            assertTrue(hts.toLowerCase().contains("boa sorte galera"));

        } catch (Throwable e) {
            System.out.println(hts);
            throw e;
        }
    }

    private void assertPDFParsing() throws IOException, SAXException, TikaException, SQLException {
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        ItemInfo itemInfo = new ItemInfo(0, testName.getMethodName(), null, null, testName.getMethodName(), false);
        context.set(ItemInfo.class, itemInfo);
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, "application/pdf");
        context.set(OCROutputFolder.class, new OCROutputFolder(new File(OCR_OUTPUT_FOLDER_NAME)));
        System.setProperty(OCRParser.LANGUAGE_PROP, "por");
        
        String hts = "";
        try (OCRParser parser = new OCRParser();
            TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/test_OCR.pdf"))) {
            assumeTrue(parser.isEnabled());
            
            parser.parse(stream, handler, metadata, context);
            hts = handler.toString();

            assertTrue(hts.contains("RISC-V UNICICLO"));
            assertTrue(hts.contains("Instruction [31-0]"));
            assertTrue(hts.contains("MemtoReg"));
            assertTrue(hts.contains("Lógico-Aritméticas com imediato:"));
            assertTrue(hts.contains("and s6, s5, s4"));
            assertTrue(hts.contains("00000048 005324b3"));
            assertTrue(hts.contains("as memórias de instruções e dados."));

        } catch (Throwable e) {
            System.out.println(hts);
            throw e;
        }
    }

    @Test
    public void testOCRParserPDF() throws IOException, SAXException, TikaException, SQLException {
        assertPDFParsing();
        // convert pdf using icepdf
        System.setProperty(PDFToImage.PDFLIB_PROP, "icepdf");
        FileUtils.deleteDirectory(new File(OCR_OUTPUT_FOLDER_NAME));
        assertPDFParsing();
        // convert pdf externally (fails because the classpath when testing lacks the necessary jars)
        // System.setProperty(PDFToImage.EXTERNAL_CONV_PROP, "true");
        // FileUtils.deleteDirectory(new File(OCR_OUTPUT_FOLDER_NAME));
        // assertPDFParsing();
    }

    private static void addTextPage(PDDocument doc, PDRectangle size, String text) throws IOException {
        PDPage page = new PDPage(size);
        doc.addPage(page);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
            cs.beginText();
            cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 36);
            cs.newLineAtOffset(40, size.getHeight() - 60);
            cs.showText(text);
            cs.endText();
        }
    }

    @Test
    public void testOCRParserPDFSkipsPageRejectedByTesseract()
            throws IOException, SAXException, TikaException, SQLException {
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        ItemInfo itemInfo = new ItemInfo(0, testName.getMethodName(), null, null, testName.getMethodName(), false);
        context.set(ItemInfo.class, itemInfo);
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, "application/pdf");
        context.set(OCROutputFolder.class, new OCROutputFolder(new File(OCR_OUTPUT_FOLDER_NAME)));
        System.setProperty(OCRParser.LANGUAGE_PROP, "eng");

        // page 2 is 14400pt wide (PDF max): at 250 dpi it renders 50000px wide,
        // above the 32767px limit, so tesseract exits with "Image too large"
        File pdf = File.createTempFile("iped-ocr-huge-page", ".pdf");
        try (PDDocument doc = new PDDocument()) {
            addTextPage(doc, PDRectangle.LETTER, "FIRST PAGE TEXT");
            addTextPage(doc, new PDRectangle(14400, 100), "HUGE PAGE TEXT");
            addTextPage(doc, PDRectangle.LETTER, "THIRD PAGE TEXT");
            doc.save(pdf);
        }
        // generated pdf is smaller than the default ocr.minFileSize
        System.setProperty(OCRParser.MIN_SIZE_PROP, "0");

        String hts = "";
        try (OCRParser parser = new OCRParser();
            TikaInputStream stream = TikaInputStream.get(new FileInputStream(pdf))) {
            assumeTrue(parser.isEnabled());

            parser.parse(stream, handler, metadata, context);
            hts = handler.toString();

            assertTrue(hts.contains("FIRST PAGE TEXT"));
            assertTrue(hts.contains("THIRD PAGE TEXT"));

        } catch (Throwable e) {
            System.out.println(hts);
            throw e;
        } finally {
            System.clearProperty(OCRParser.MIN_SIZE_PROP);
            pdf.delete();
            FileUtils.deleteDirectory(new File(OCR_OUTPUT_FOLDER_NAME));
        }
    }

    
    @Test
    public void testOCRParserTIFF() throws IOException, SAXException, TikaException, SQLException {
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        ItemInfo itemInfo = new ItemInfo(0, testName.getMethodName(), null, null, testName.getMethodName(), false);
        context.set(ItemInfo.class, itemInfo);
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, "image/tiff");
        context.set(OCROutputFolder.class, new OCROutputFolder(new File(OCR_OUTPUT_FOLDER_NAME)));
        System.setProperty(OCRParser.LANGUAGE_PROP, "eng");

        String hts = "";
        try (OCRParser parser = new OCRParser();
            TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/test_OCR.tiff"))) {
            assumeTrue(parser.isEnabled());

            parser.parse(stream, handler, metadata, context);
            hts = handler.toString();

            assertTrue(hts.contains("Literature must rest always on a principle"));
            assertTrue(hts.contains("times and places are one; the stuff he deals with"));
            assertTrue(hts.contains("extract from THE ENGLISH RENAISSANCE"));
            assertTrue(hts.contains("The Quick Brown"));
            assertTrue(hts.contains("Fox Jumps Over"));
            assertTrue(hts.contains("The Lazy Dog."));
            assertTrue(hts.contains("abcdefghijklmnopq"));
            assertTrue(hts.contains("01234567890 01234567890"));

            // test ocr-results.db copying
            File ocrCopyDir = new File(OCR_OUTPUT_FOLDER_NAME + "/text_copy");
            File ocrResultsDir = new File(OCR_OUTPUT_FOLDER_NAME);
            OCRParser.copyOcrResults(testName.getMethodName(), ocrResultsDir, ocrCopyDir);
            File ocrCopy = new File(ocrCopyDir.getAbsolutePath() + "/text/ocr-results.db");
            File ocrResults = new File(ocrResultsDir.getAbsolutePath() + "/text/ocr-results.db");
            assertTrue(ocrCopy.exists() && ocrResults.exists());
            boolean copySucceeded = FileUtils.contentEquals(ocrCopy, ocrResults);
            assertTrue(copySucceeded);

        } catch (Throwable e) {
            System.out.println(hts);
            throw e;
        }
    }

    @Test
    public void testOCRParserPSD() throws IOException, SAXException, TikaException, SQLException {
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        ItemInfo itemInfo = new ItemInfo(0, testName.getMethodName(), null, null, testName.getMethodName(), false);
        context.set(ItemInfo.class, itemInfo);
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, "image/vnd.adobe.photoshop");
        context.set(OCROutputFolder.class, new OCROutputFolder(new File(OCR_OUTPUT_FOLDER_NAME)));
        System.setProperty(OCRParser.LANGUAGE_PROP, "eng");

        String hts = "";
        try (OCRParser parser = new OCRParser();
            TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/test_OCR.psd"))) {
            assumeTrue(parser.isEnabled());

            setUpImageMagick();
            String magickDir = System.getProperty(ExternalImageConverter.winToolPathPrefixProp, "");
            assumeTrue(isImageMagickInstalled(magickDir));

            parser.parse(stream, handler, metadata, context);
            hts = handler.toString();

            assertTrue(hts.contains("Parsing non-standard file format"));
            assertTrue(hts.contains("SAMPLE TEXT"));
            assertTrue(hts.contains("Centered Text"));

        } catch (Throwable e) {
            System.out.println(hts);
            throw e;
        }
    }

    @Test
    public void testOCRParserSVG() throws IOException, SAXException, TikaException, SQLException, InterruptedException {
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        ItemInfo itemInfo = new ItemInfo(0, testName.getMethodName(), null, null, testName.getMethodName(), false);
        context.set(ItemInfo.class, itemInfo);
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, "image/svg+xml");
        context.set(OCROutputFolder.class, new OCROutputFolder(new File(OCR_OUTPUT_FOLDER_NAME)));
        System.setProperty(OCRParser.LANGUAGE_PROP, "eng");

        String hts = "";
        try (OCRParser parser = new OCRParser();
            TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/test_OCR.svg"))) {
            assumeTrue(parser.isEnabled());

            setUpImageMagick();
            String magickDir = System.getProperty(ExternalImageConverter.winToolPathPrefixProp, "");
            assumeTrue(isImageMagickInstalled(magickDir));

            parser.parse(stream, handler, metadata, context);
            hts = handler.toString();

            assertTrue(hts.contains("The Quick Brown"));
            assertTrue(hts.contains("Fox Jumps Over"));
            assertTrue(hts.contains("The Lazy Dog"));
            assertTrue(hts.contains("0123456789"));

        } catch (Throwable e) {
            System.out.println(hts);
            throw e;
        }
    }


    private void setUpImageMagick() throws IOException {
        if (System.getProperty(ExternalImageConverter.enabledProp, "").isEmpty()) {
            System.setProperty(ExternalImageConverter.enabledProp, "true");
            if (SystemUtils.IS_OS_WINDOWS) {
                TestTools.dir("imagemagick");
                System.setProperty(ExternalImageConverter.winToolPathPrefixProp, TestTools.ROOT);
            }
        }
    }

    private boolean isImageMagickInstalled(String magickDir) {
        magickDir += SystemUtils.IS_OS_WINDOWS ? "/tools/imagemagick/magick" : "magick";

        try {
            Process process;
            int result = -1;
            try {
                process = Runtime.getRuntime().exec(magickDir + " -version");
                result = process.waitFor();
            } catch (IOException e) {
                if (!SystemUtils.IS_OS_WINDOWS) {
                    // try with older command
                    process = Runtime.getRuntime().exec("convert -version");
                    result = process.waitFor();
                }
            }
            if (result != 0) {
                throw new IOException("Returned error code " + result);
            }
        } catch (IOException | InterruptedException e) {
            LOGGER.error("Skipping imagemagick tests... " + e.toString());
            return false;
        }
        return true;
    }

    private ParseContext pdfContext(Metadata metadata) {
        ParseContext context = new ParseContext();
        ItemInfo itemInfo = new ItemInfo(0, testName.getMethodName(), null, null, testName.getMethodName(), false);
        context.set(ItemInfo.class, itemInfo);
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, "application/pdf");
        context.set(OCROutputFolder.class, new OCROutputFolder(new File(OCR_OUTPUT_FOLDER_NAME)));
        System.setProperty(OCRParser.LANGUAGE_PROP, "eng");
        // generated pdfs are smaller than the default ocr.minFileSize
        System.setProperty(OCRParser.MIN_SIZE_PROP, "0");
        return context;
    }

    private static int count(String text, String word) {
        return text.split(word, -1).length - 1;
    }

    @Test
    public void testOCRParserPDFOnlySelectedPages() throws IOException, SAXException, TikaException, SQLException {
        File pdf = File.createTempFile("iped-ocr-pages", ".pdf");
        try (PDDocument doc = new PDDocument()) {
            addTextPage(doc, PDRectangle.LETTER, "FIRST PAGE TEXT");
            addTextPage(doc, PDRectangle.LETTER, "SECOND PAGE TEXT");
            addTextPage(doc, PDRectangle.LETTER, "THIRD PAGE TEXT");
            doc.save(pdf);
        }
        // the parser reads its options when it is created
        pdfContext(new Metadata());
        try (OCRParser parser = new OCRParser()) {
            assumeTrue(parser.isEnabled());

            BitSet pages = new BitSet();
            pages.set(0);
            pages.set(2);
            Metadata metadata = new Metadata();
            ParseContext context = pdfContext(metadata);
            context.set(OCRPages.class, new OCRPages(pages));
            ContentHandler handler = new BodyContentHandler();
            try (TikaInputStream stream = TikaInputStream.get(pdf.toPath())) {
                parser.parse(stream, handler, metadata, context);
            }
            String text = handler.toString();
            assertTrue(text, text.contains("FIRST PAGE TEXT"));
            assertFalse(text, text.contains("SECOND PAGE TEXT"));
            assertTrue(text, text.contains("THIRD PAGE TEXT"));

            // the stored result of some pages is not used for another set of pages
            pages.clear();
            pages.set(1);
            metadata = new Metadata();
            context = pdfContext(metadata);
            context.set(OCRPages.class, new OCRPages(pages));
            handler = new BodyContentHandler();
            try (TikaInputStream stream = TikaInputStream.get(pdf.toPath())) {
                parser.parse(stream, handler, metadata, context);
            }
            text = handler.toString();
            assertFalse(text, text.contains("FIRST PAGE TEXT"));
            assertTrue(text, text.contains("SECOND PAGE TEXT"));

            // nor for the whole document
            metadata = new Metadata();
            context = pdfContext(metadata);
            handler = new BodyContentHandler();
            try (TikaInputStream stream = TikaInputStream.get(pdf.toPath())) {
                parser.parse(stream, handler, metadata, context);
            }
            text = handler.toString();
            assertTrue(text, text.contains("FIRST PAGE TEXT"));
            assertTrue(text, text.contains("SECOND PAGE TEXT"));
            assertTrue(text, text.contains("THIRD PAGE TEXT"));

        } finally {
            System.clearProperty(OCRParser.MIN_SIZE_PROP);
            pdf.delete();
            FileUtils.deleteDirectory(new File(OCR_OUTPUT_FOLDER_NAME));
        }
    }

    @Test
    public void testPDFWithTextAndFewCharsPages() throws IOException, SAXException, TikaException, SQLException {
        // page 1 has more characters than the limit, pages 2 and 3 have less
        String filler = " and many more words to stay above the limit of characters of a page with text";
        File pdf = File.createTempFile("iped-ocr-mixed", ".pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 9);
                cs.setLeading(12);
                cs.newLineAtOffset(40, 700);
                cs.showText("ALPHA" + filler);
                cs.newLine();
                cs.showText(filler);
                cs.endText();
            }
            addTextPage(doc, PDRectangle.LETTER, "BRAVO");
            addTextPage(doc, PDRectangle.LETTER, "CHARLIE");
            doc.save(pdf);
        }
        Metadata metadata = new Metadata();
        ParseContext context = pdfContext(metadata);
        try (OCRParser enabled = new OCRParser()) {
            assumeTrue(enabled.isEnabled());

            ContentHandler handler = new BodyContentHandler();
            try (TikaInputStream stream = TikaInputStream.get(pdf.toPath())) {
                new PDFTextParser().parse(stream, handler, metadata, context);
            }
            String text = handler.toString();
            // the page with text is not submitted to OCR: its text appears once
            assertEquals(text, 1, count(text, "ALPHA"));
            // the other ones have the text of the PDF and the one of the OCR
            assertEquals(text, 2, count(text, "BRAVO"));
            assertEquals(text, 2, count(text, "CHARLIE"));
            assertTrue(Integer.parseInt(metadata.get(OCRParser.OCR_CHAR_COUNT)) > 0);

        } finally {
            System.clearProperty(OCRParser.MIN_SIZE_PROP);
            pdf.delete();
            FileUtils.deleteDirectory(new File(OCR_OUTPUT_FOLDER_NAME));
        }
    }

    private String readWord(int width, int height, int minImageSide) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, width, height);
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        g.drawString(width == height ? "PDF" : "Pedido enviado", 2, height / 2 + 5);
        g.dispose();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);

        Metadata metadata = new Metadata();
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, "image/png");
        ParseContext context = new ParseContext();
        context.set(ItemInfo.class, new ItemInfo(0, "icon" + width + "x" + height + "-" + minImageSide, null, null, testName.getMethodName(), false));
        context.set(OCROutputFolder.class, new OCROutputFolder(new File(OCR_OUTPUT_FOLDER_NAME)));
        System.setProperty(OCRParser.LANGUAGE_PROP, "por");
        System.setProperty(OCRParser.MIN_SIZE_PROP, "0");
        System.setProperty(OCRParser.MIN_IMAGE_SIDE_PROP, String.valueOf(minImageSide));
        ContentHandler handler = new BodyContentHandler();
        try (OCRParser parser = new OCRParser(); TikaInputStream stream = TikaInputStream.get(png.toByteArray())) {
            assumeTrue(parser.isEnabled());
            parser.parse(stream, handler, metadata, context);
        } finally {
            System.clearProperty(OCRParser.MIN_SIZE_PROP);
            System.clearProperty(OCRParser.MIN_IMAGE_SIDE_PROP);
        }
        assertEquals(String.valueOf(handler.toString().length()), metadata.get(OCRParser.OCR_CHAR_COUNT));
        return handler.toString();
    }

    @Test
    public void testIconsAreSkippedOnlyIfConfigured() throws Exception {
        assertEquals("", readWord(32, 32, 40));
        assertTrue(readWord(32, 32, 0).contains("PDF"));
        // the limit is of the longest side
        assertTrue(readWord(40, 40, 40).contains("PDF"));
        assertTrue(readWord(120, 20, 40).contains("Pedido enviado"));
    }
}
