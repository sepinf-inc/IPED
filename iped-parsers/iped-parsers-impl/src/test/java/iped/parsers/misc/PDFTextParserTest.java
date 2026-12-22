package iped.parsers.misc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.BitSet;

import javax.imageio.ImageIO;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.PDF;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import iped.parsers.util.ComputeThumb;
import iped.properties.ExtraProperties;
import junit.framework.TestCase;

public class PDFTextParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testPDFOCRTextParsing() throws IOException, SAXException, TikaException {

        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new DefaultHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_pdfProtected.pdf")) {
            parser.parse(stream, handler, metadata, context);
        }

    }

    @Test
    public void testPDFOCRTextParsingICE() throws IOException, SAXException, TikaException {

        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new DefaultHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        parser.setUseIcePDF(true);
        try (TikaInputStream stream = getStream("test-files/test_pdfProtected.pdf")) {
            parser.parse(stream, handler, metadata, context);

            assertEquals("PScript5.dll Version 5.2", metadata.getValues(TikaCoreProperties.CREATOR)[1]);
            assertEquals("Acrobat Distiller 7.0.5 (Windows)", metadata.get(TikaCoreProperties.CREATOR_TOOL));
            assertEquals("Speeches by Andrew G Haldane", metadata.get(TikaCoreProperties.SUBJECT));
            assertEquals("The Bank of England", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("April 28, 2009 10:06:56 (UTC +01:00)", metadata.get(TikaCoreProperties.CREATED));
            assertEquals(
                    "Rethinking the Financial Network, Speech by Andrew G Haldane, Executive Director, Financial Stability delivered at the Financial Student Association, Amsterdam on 28 April 2009",
                    metadata.get(TikaCoreProperties.TITLE));
            assertEquals(PDFTextParser.PDF_TYPE.toString(), metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals(PDFTextParser.PDF_TYPE.toString(), metadata.get(HttpHeaders.CONTENT_TYPE));
        }

    }

    @SuppressWarnings("static-access")
    @Test
    public void testPDFOCRTextEmbbedMetadata() throws IOException, SAXException, TikaException {

        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new DefaultHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_pdfProtected.pdf")) {
            parser.parse(stream, handler, metadata, context);

            assertEquals(
                    "Rethinking the Financial Network, Speech by Andrew G Haldane,"
                            + " Executive Director, Financial Stability delivered at the Financial"
                            + " Student Association, Amsterdam on 28 April 2009",
                    metadata.get(TikaCoreProperties.TITLE));
            assertEquals("Speeches by Andrew G Haldane", metadata.get(TikaCoreProperties.SUBJECT));
            assertEquals("The Bank of England", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("PScript5.dll Version 5.2", metadata.get(TikaCoreProperties.CREATOR_TOOL));
            assertEquals("Speeches by Andrew G Haldane", metadata.get(TikaCoreProperties.DESCRIPTION));
        }

    }

    @Test
    public void testPDFOCRTextEmbbedHandler() throws IOException, SAXException, TikaException {

        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_pdfProtected.pdf")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();
            assertTrue(hts.contains("RETHINKING THE FINANCIAL NETWORK"));
            assertTrue(hts.contains("This paper considers the financial system as a complex adaptive system."));
            assertTrue(hts.contains("In recent years the pace of change and innovation in financial markets and"));
            assertTrue(hts.contains("• Whose diversity was gradually eroded by institutions’"));
        }
    }

    @Test
    public void testPDFOCRTextParsingResumes() throws IOException, SAXException, TikaException {

        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new DefaultHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_pdfResumes.pdf")) {
            parser.parse(stream, handler, metadata, context);
        }

    }

    @Test
    public void testPDFOCRTextResumesEmbbedHandler() throws IOException, SAXException, TikaException {

        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_pdfResumes.pdf")) {
            parser.parse(stream, handler, metadata, context);

            // PDFBox 3 keeps the tabs of the document
            String hts = handler.toString().replaceAll("[ \\t]+", " ");
            assertTrue(hts.contains("Freshman Resume"));
            assertTrue(hts.contains("Leadership MIT Undergraduate Giving Campaign Cambridge"));
            assertTrue(hts.contains("Manage a $1,000 budget to put on events such as “study-breaks”"));
            assertTrue(hts.contains("Managed 25 science journalists,"));
        }
    }

    @Test
    public void testPDFOCRTextParsingImages() throws IOException, SAXException, TikaException {

        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_pdfImages.pdf")) {
            parser.parse(stream, handler, metadata, context);
        }

    }

    @SuppressWarnings("static-access")
    @Test
    public void testPDFOCRTextImagesEmbbedMetadata() throws IOException, SAXException, TikaException {

        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new DefaultHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_pdfImages.pdf")) {
            parser.parse(stream, handler, metadata, context);

            assertEquals("g2free.lo", metadata.get(TikaCoreProperties.TITLE));
            assertEquals("QuarkXPress(tm) 4.11", metadata.get(TikaCoreProperties.CREATOR_TOOL));
            assertEquals("E", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("2002-02-21", metadata.get(TikaCoreProperties.CREATED).substring(0, 10));
        }
    }

    @Test
    public void testPDFOCRTextImagesEmbbedHandler() throws IOException, SAXException, TikaException {

        System.setProperty(PDFTextParser.CREATE_THUMB, "true");
        System.setProperty(PDFTextParser.THUMB_SIZE, "600");
        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_pdfImages.pdf")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();
            assertTrue(hts.contains("Polygon-based representations of 3D"));
            assertTrue(hts.contains("finite polygon size (see Figure 1)."));
            assertTrue(hts.contains("William T. Freeman, Thouis R. Jones, and"));
            assertTrue(hts.contains("To generate our training set, we start from a collec"));
        }
    }


    @Test
    public void testPDFOCRTextThumbnail() throws IOException, SAXException, TikaException {

        System.setProperty(PDFTextParser.CREATE_THUMB, "true");
        System.setProperty(PDFTextParser.THUMB_SIZE, "600");
        PDFTextParser parser = new PDFTextParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        context.set(ComputeThumb.class, new ComputeThumb());
        try (TikaInputStream stream = getStream("test-files/test_pdfImages.pdf")) {
            parser.parse(stream, handler, metadata, context);

            String base64Thumb = metadata.get(ExtraProperties.THUMBNAIL_BASE64);
            assertNotNull(base64Thumb);

            byte[] thumbImage = Base64.getDecoder().decode(base64Thumb);
            assertEquals(ImageIO.read(new ByteArrayInputStream(thumbImage)).getHeight(), 600);
        }
    }

    private static BitSet pages(int... pages) {
        BitSet set = new BitSet();
        for (int page : pages) {
            set.set(page);
        }
        return set;
    }

    private static Metadata pageCounters(int[] chars, int[] unmapped) {
        Metadata metadata = new Metadata();
        for (int value : chars) {
            metadata.add(PDF.CHARACTERS_PER_PAGE, value);
        }
        for (int value : unmapped) {
            metadata.add(PDF.UNMAPPED_UNICODE_CHARS_PER_PAGE, value);
        }
        return metadata;
    }

    @Test
    public void testPagesToOcrByCharsPerPage() {
        Metadata metadata = pageCounters(new int[] { 2000, 0, 100, 101 }, new int[] { 0, 0, 0, 0 });
        assertEquals(pages(1, 2), PDFTextParser.getPagesToOcr(metadata, 4, 100, 10));
        // a text only document has no page to OCR
        metadata = pageCounters(new int[] { 2000, 1500 }, new int[] { 0, 0 });
        assertEquals(pages(), PDFTextParser.getPagesToOcr(metadata, 2, 100, 10));
    }

    @Test
    public void testPagesToOcrByUnmappedChars() {
        Metadata metadata = pageCounters(new int[] { 2000, 2000, 2000 }, new int[] { 10, 11, 300 });
        // absolute limit
        assertEquals(pages(1, 2), PDFTextParser.getPagesToOcr(metadata, 3, 100, 10));
        // fraction of the characters of the page
        assertEquals(pages(2), PDFTextParser.getPagesToOcr(metadata, 3, 100, 0.1f));
    }

    @Test
    public void testPagesToOcrWithoutCountersOfAllPages() {
        assertNull(PDFTextParser.getPagesToOcr(new Metadata(), 3, 100, 10));
        Metadata metadata = pageCounters(new int[] { 2000, 0 }, new int[] { 0, 0 });
        assertNull(PDFTextParser.getPagesToOcr(metadata, 3, 100, 10));
    }

    @Test
    public void testPagesToOcrOfMixedPdf() throws IOException, SAXException, TikaException {
        // page 1 with text, page 2 empty (like a scanned one), page 3 with a short text
        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        try (PDDocument doc = new PDDocument()) {
            String line = "The quick brown fox jumps over the lazy dog and keeps running through the forest";
            for (String[] lines : new String[][] { { line, line, line }, {}, { "Page 3" } }) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                    cs.setLeading(14);
                    cs.newLineAtOffset(40, 780);
                    for (String text : lines) {
                        cs.showText(text);
                        cs.newLine();
                    }
                    cs.endText();
                }
            }
            doc.save(pdf);
        }
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = TikaInputStream.get(pdf.toByteArray())) {
            new PDFTextParser().parse(stream, handler, metadata, new ParseContext());
        }
        assertTrue(handler.toString().contains("Page 3"));
        assertEquals(3, metadata.getValues(PDF.CHARACTERS_PER_PAGE).length);
        assertEquals(pages(1, 2), PDFTextParser.getPagesToOcr(metadata, 3, 100, 10));
    }

}
