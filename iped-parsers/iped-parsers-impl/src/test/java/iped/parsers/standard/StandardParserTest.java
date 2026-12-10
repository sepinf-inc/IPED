package iped.parsers.standard;

import java.io.IOException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.csv.TextAndCSVParser;
import org.apache.tika.parser.image.ImageParser;
import org.apache.tika.parser.microsoft.OfficeParser;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.parser.pkg.RarParser;
import org.apache.tika.parser.video.FLVParser;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.content.TikaManager;
import iped.parsers.compress.SevenZipParser;
import iped.properties.ExtraProperties;
import junit.framework.TestCase;

public class StandardParserTest extends TestCase {

    // This class will test some files such as: Image, Video, Document, Text,
    // Package, PDF and an Unknown file type.

    private static final String PARSED_BY = ExtraProperties.TIKA_PARSER_USED;
    private static final String INDEXER_CONTENT_TYPE = StandardParser.INDEXER_CONTENT_TYPE;

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Override
    protected void setUp() throws Exception {
        TikaManager.initializeTikaConfig(false, false);
    }

    @Test
    public void testIndexerDefaultParserParsing() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getBestParser(metadata);
        parser.setPrintMetadata(true);
        parser.setIgnoreStyle(true);
        parser.hasSpecificParser(metadata);
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf8")) {
            parser.parse(stream, handler, metadata, context);

        }

    }

    @Test
    public void testIndexerDefaultParserParsingImage() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_lenaPng.png")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("Indexer-Content-Type: image/png"));
            assertTrue(hts.contains(PARSED_BY + ": " + ImageParser.class.getName()));
            assertTrue(hts.contains(
                    "image:IHDR: width=512, height=512, bitDepth=8, colorType=RGB, compressionMethod=deflate, filterMethod=adaptive"));
            assertTrue(hts.contains("image:tiff:BitsPerSample: 8 8 8"));
            assertTrue(hts.contains("image:Height: 512"));
            assertTrue(hts.contains("image:Width: 512"));

            assertEquals("image/png", metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals("512", metadata.get("image:Height"));
            assertEquals("512", metadata.get("image:Width"));
            assertEquals("8 8 8", metadata.get("image:tiff:BitsPerSample"));

        }
    }

    @Test
    public void testIndexerDefaultParserParsingVideo() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_videoFlv.flv")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("Indexer-Content-Type: video/x-flv"));
            assertTrue(hts.contains(PARSED_BY + ": " +  FLVParser.class.getName()));
            assertTrue(hts.contains("video:audiocodecid: 2.0"));
            assertTrue(hts.contains("video:audiodatarate: 0.0"));
            assertTrue(hts.contains("video:audiosamplerate: 44100.0"));
            assertTrue(hts.contains("video:audiosamplesize: 16.0"));
            assertTrue(hts.contains("video:compatible_brands: isomiso2avc1iso6mp41"));
            assertTrue(hts.contains("video:duration: 36.931"));
            assertTrue(hts.contains("video:encoder: Lavf58.45.100"));
            assertTrue(hts.contains("video:filesize: 2317483.0"));
            assertTrue(hts.contains("video:framerate: 29.97002997002997"));
            assertTrue(hts.contains("video:hasAudio: true"));
            assertTrue(hts.contains("video:hasVideo: true"));
            assertTrue(hts.contains("video:Height: 144.0"));
            assertTrue(hts.contains("video:major_brand: isom"));
            assertTrue(hts.contains("video:minor_version: 512"));
            assertTrue(hts.contains("video:stereo: true"));
            assertTrue(hts.contains("video:videocodecid: 2.0"));
            assertTrue(hts.contains("video:videodatarate: 195.3125"));
            assertTrue(hts.contains("video:Width: 256.0"));

            assertEquals("video/x-flv", metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals("144.0", metadata.get("video:Height"));
            assertEquals("256.0", metadata.get("video:Width"));
            assertEquals("29.97002997002997", metadata.get("video:framerate"));

        }
    }

    @Test
    public void testIndexerDefaultParserParsingDocument() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_mockDoc1.docx")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("Mockdoc1:"));
            assertTrue(hts.contains("· Lorem ipsum dolor sit amet, consectetur adipiscing elit."));
            assertTrue(hts.contains("· Suspendisse id erat maximus, iaculis turpis ut, dignissim nibh."));

            assertTrue(hts.contains(
                    "Indexer-Content-Type: application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
            assertTrue(hts.contains(PARSED_BY + ": org.apache.tika.parser.microsoft.ooxml.OOXMLParser"));
            assertTrue(hts.contains("common:dc:creator: Guilherme Andreúce Sobreira Monteiro"));
            assertTrue(hts.contains("common:dcterms:created: 2021-04-08T17:03:00Z"));
            assertTrue(hts.contains("common:dcterms:modified: 2021-04-09T12:25:00Z"));
            assertTrue(hts.contains("common:meta:last-author: Guilherme Andreúce Sobreira Monteiro"));
            assertTrue(hts.contains("office:cp:revision: 5"));
            assertTrue(hts.contains("office:extended-properties:AppVersion: 12.0000"));
            assertTrue(hts.contains("office:extended-properties:Application: Microsoft Office Word"));
            assertTrue(hts.contains("office:extended-properties:DocSecurityString: None"));
            assertTrue(hts.contains("office:extended-properties:Template: Normal.dotm"));
            assertTrue(hts.contains("office:meta:character-count: 2724"));
            assertTrue(hts.contains("office:meta:character-count-with-spaces: 3222"));
            assertTrue(hts.contains("office:meta:line-count: 22"));
            assertTrue(hts.contains("office:meta:page-count: 1"));
            assertTrue(hts.contains("office:meta:paragraph-count: 6"));
            assertTrue(hts.contains("office:meta:word-count: 504"));
            assertTrue(hts.contains("office:xmpTPg:NPages: 1"));

            assertEquals(metadata.get(HttpHeaders.CONTENT_TYPE),
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
            assertEquals("2724", metadata.get("office:meta:character-count"));
            assertEquals("Guilherme Andreúce Sobreira Monteiro", metadata.get("common:dc:creator"));

        }
    }

    @Test
    public void testIndexerDefaultParserParsingText() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf8")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("issO é OUTR4 stRin8888"));
            assertTrue(hts.contains("codificada em UTF8"));
            assertTrue(hts.contains("Essa part3 está em UTF8."));

            assertTrue(hts.contains("Content-Encoding: UTF-8"));
            assertTrue(hts.contains("Indexer-Content-Type: text/plain"));
            assertTrue(hts.contains(PARSED_BY + ": " + TextAndCSVParser.class.getName()));

            assertEquals("text/plain; charset=UTF-8", metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals(TextAndCSVParser.class.getName(), metadata.get(PARSED_BY));

        }

    }

    @Test
    public void testIndexerDefaultParserParsingPackage() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_mockRar4.rar")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("mocktext1.txt"));
            assertTrue(hts.contains("mocktext2.txt"));
            assertTrue(hts.contains("mocktext3.txt"));
            assertTrue(hts.contains("mocktext4.txt"));
            assertTrue(hts.contains("mocktext5.txt"));
            assertTrue(hts.contains("mocksheets1.xlsx"));
            assertTrue(hts.contains("mocksheets2.xlsx"));
            assertTrue(hts.contains("mocksheets3.xlsx"));
            assertTrue(hts.contains("mocksheets4.xlsx"));
            assertTrue(hts.contains("mocksheets5.xlsx"));
            assertTrue(hts.contains("mockfolder/mockdoc5.docx"));
            assertTrue(hts.contains("mockfolder/mocksheets5.xlsx"));
            assertTrue(hts.contains("mockfolder/mocktext5.txt"));
            assertTrue(hts.contains("mockdoc1.docx"));
            assertTrue(hts.contains("mockdoc2.docx"));
            assertTrue(hts.contains("mockdoc3.docx"));
            assertTrue(hts.contains("mockdoc4.docx"));
            assertTrue(hts.contains("mockdoc5.docx"));

            assertTrue(hts.contains("Indexer-Content-Type: " + SevenZipParser.RAR.toString() + "; version=4"));
            assertTrue(hts.contains(PARSED_BY + ": " + RarParser.class.getName()));

            assertEquals(SevenZipParser.RAR.toString() + "; version=4", metadata.get(INDEXER_CONTENT_TYPE));
            assertEquals(RarParser.class.getName(), metadata.get(PARSED_BY));
            assertEquals(SevenZipParser.RAR.toString() + "; version=4", metadata.get(HttpHeaders.CONTENT_TYPE));

        }
    }

    @Test
    public void testIndexerDefaultParserParsingPDF() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_pdfResumes.pdf")) {
            parser.parse(stream, handler, metadata, context);

            // PDFBox 3 keeps the tabs of the document
            String hts = handler.toString().replaceAll("[ \\t]+", " ");

            assertTrue(hts.contains("Freshman Resume"));
            assertTrue(hts.contains("Education Massachusetts Institute of Technology (MIT) Cambridge, MA"));
            assertTrue(hts.contains("UROP-Diabetes Management Project February 2016-Present"));

            assertTrue(hts.contains("Indexer-Content-Type: application/pdf"));
            assertTrue(hts.contains(PARSED_BY + ": " + PDFParser.class.getName()));
            assertTrue(hts.contains("pdf:PDFExtensionVersion: 1.7 Adobe Extension Level 8"));
            assertTrue(hts.contains("pdf:PDFVersion: 1.7"));
            assertTrue(hts.contains("pdf:access_permission:assemble_document: true"));
            assertTrue(hts.contains("pdf:access_permission:can_modify: true"));
            assertTrue(hts.contains("pdf:access_permission:can_print: true"));
            assertTrue(hts.contains("pdf:access_permission:can_print_faithful: true"));
            assertTrue(hts.contains("pdf:access_permission:extract_content: true"));
            assertTrue(hts.contains("pdf:access_permission:extract_for_accessibility: true"));
            assertTrue(hts.contains("pdf:access_permission:fill_in_form: true"));
            assertTrue(hts.contains("pdf:access_permission:modify_annotations: true"));
            assertTrue(hts.contains("pdf:charsPerPage: 2767 2772 2990 3056 3204 3614 3627 3796 3971 3988 4242 4462 4683 64"));
            assertTrue(hts.contains("pdf:dc:format: application/pdf; version=\"1.7 Adobe Extension Level 8\" application/pdf; version=1.7"));
            assertTrue(hts.contains("common:dc:language: en-US"));
            assertTrue(hts.contains("common:dcterms:created: 2017-08-29T19:12:20Z"));
            assertTrue(hts.contains("common:dcterms:modified: 2017-09-12T19:12:44Z"));
            assertTrue(hts.contains("pdf:docinfo:created: 2017-08-29T19:12:20Z"));
            assertTrue(hts.contains("pdf:docinfo:creator_tool: Adobe InDesign CC 2017 (Macintosh)"));
            assertTrue(hts.contains("pdf:docinfo:modified: 2017-09-12T19:12:44Z"));
            assertTrue(hts.contains("pdf:docinfo:producer: Adobe PDF Library 15.0"));
            assertTrue(hts.contains("pdf:docinfo:trapped: False"));
            assertTrue(hts.contains("pdf:encrypted: false"));
            assertTrue(hts.contains("pdf:hasMarkedContent: true"));
            assertTrue(hts.contains("pdf:hasXFA: false"));
            assertTrue(hts.contains("pdf:hasXMP: true"));
            assertTrue(hts.contains("pdf:producer: Adobe PDF Library 15.0"));
            assertTrue(hts.contains("pdf:unmappedUnicodeCharsPerPage: 0"));
            assertTrue(hts.contains("pdf:xmp:CreateDate: 2017-08-29T19:12:20Z"));
            assertTrue(hts.contains("common:xmp:CreatorTool: Adobe InDesign CC 2017 (Macintosh)"));
            assertTrue(hts.contains("pdf:xmp:MetadataDate: 2017-09-12T19:12:44Z"));
            assertTrue(hts.contains("pdf:xmp:ModifyDate: 2017-09-12T19:12:44Z"));
            assertTrue(hts.contains("pdf:xmpMM:DerivedFrom:DocumentID: xmp.did:f3bb53b2-ad53-4b82-8274-0773472726fc"));
            assertTrue(hts.contains("pdf:xmpMM:DerivedFrom:InstanceID: xmp.iid:367905db-1695-4b2f-853d-67618bdd58a9"));
            assertTrue(hts.contains("pdf:xmpMM:DocumentID: xmp.id:53055f1a-dc31-4555-871e-832d1d70ed0e"));
            assertTrue(hts.contains("pdf:xmpTPg:NPages: 14"));

            assertEquals("application/pdf", metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals(PDFParser.class.getName(), metadata.get(PARSED_BY));
            assertEquals("1.7", metadata.get("pdf:PDFVersion"));

        }

    }

    @Test
    public void testIndexerDefaultParserParsingUnknownFileLua() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_unknownFileLua")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("function"));
            assertTrue(hts.contains("OnATTACK_OBJECT_CMD (id)"));

            // Tika 4 decodes EUC-KR with its superset windows-949
            assertEquals("text/plain; charset=x-windows-949", metadata.get(HttpHeaders.CONTENT_TYPE));
            assertEquals(TextAndCSVParser.class.getName(), metadata.get(PARSED_BY));
            assertEquals("x-windows-949", metadata.get(HttpHeaders.CONTENT_ENCODING));

        }

    }

    @Test
    public void testIndexerDefaultParserParsingUnknownFile() throws IOException, SAXException, TikaException {

        // When in doubt, tries to parse with RawStringParser.
        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_unknownFile")) {
            parser.parse(stream, handler, metadata, context);

            assertEquals("iped.parsers.standard.RawStringParser", metadata.get(PARSED_BY));
            // The exact value depends on the LZ4 implementation in use (native or pure
            // Java, which is used if the native library can not be loaded).
            assertEquals(0.572, Double.parseDouble(metadata.get(RawStringParser.COMPRESS_RATIO)), 0.001);
            assertEquals(MediaType.OCTET_STREAM.toString(), metadata.get(HttpHeaders.CONTENT_TYPE));

        }
    }
    
    @Test
    public void testIndexerDefaultParserParsingEncryptedDoc() throws IOException, SAXException, TikaException {

        StandardParser parser = new StandardParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_cryptoDoc.docx")) {
            parser.parse(stream, handler, metadata, context);

            assertEquals(OfficeParser.class.getName(), metadata.get(PARSED_BY));
            assertEquals("application/x-tika-ooxml-protected", metadata.get(INDEXER_CONTENT_TYPE));
            assertEquals("true", metadata.get(StandardParser.ENCRYPTED_DOCUMENT));
            assertEquals("application/x-tika-ooxml-protected", metadata.get(HttpHeaders.CONTENT_TYPE));

        }
    }

}
