package iped.parsers.misc;


import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;

import junit.framework.TestCase;

public class XMLParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testXMLParserAsciiChars() throws Exception {

        XMLParser parser = new XMLParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_xml.xml");) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();
            assertTrue(hts.contains("<dc:title>Tika test document</dc:title>"));
            assertTrue(hts.contains("<dc:creator>Rida Benjelloun</dc:creator>"));
            assertTrue(hts.contains("<dc:subject>Java</dc:subject>"));
            assertTrue(hts.contains("<dc:subject>XML</dc:subject>"));
            assertTrue(hts.contains("<dc:subject>XSLT</dc:subject>"));
            assertTrue(hts.contains("<dc:subject>JDOM</dc:subject>"));
            assertTrue(hts.contains("<dc:subject>Indexation</dc:subject>"));
            assertTrue(hts.contains(
                    "<dc:description>Framework d'indexation des documents XML, HTML, PDF etc.. </dc:description>"));
            assertTrue(hts.contains("<dc:identifier>http://www.apache.org</dc:identifier>"));
            assertTrue(hts.contains("<dc:date>2000-12-01T00:00:00.000Z</dc:date>"));
            assertTrue(hts.contains("<dc:type>test</dc:type>"));
            assertTrue(hts.contains("<dc:format>application/msword</dc:format>"));
            assertTrue(hts.contains("<dc:language>Fr</dc:language>"));
            assertTrue(hts.contains("<dc:rights>Archimède et Lius à Châteauneuf testing chars en été</dc:rights>"));
        }
    }

    @Test
    public void testXMLParserNonAsciiChars() throws Exception {
        Metadata metadata = new Metadata();
        XMLParser parser = new XMLParser();
        ParseContext context = new ParseContext();
        ContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = getStream("test-files/test_xml.xml")) {
            parser.parse(stream, handler, metadata, context);
            final String expected = "Archim\u00E8de et Lius \u00E0 Ch\u00E2teauneuf testing chars en \u00E9t\u00E9";
            String hts = handler.toString();
            assertTrue(hts.contains(expected));
        }

    }

    @Test
    public void testDublinCoreMetadata() throws Exception {
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_xml.xml")) {
            new XMLParser().parse(stream, new BodyContentHandler(), metadata, new ParseContext());
        }
        assertEquals("Tika test document", metadata.get(TikaCoreProperties.TITLE));
        assertEquals("Rida Benjelloun", metadata.get(TikaCoreProperties.CREATOR));
        assertEquals(Arrays.asList("Java", "XML", "XSLT", "JDOM", "Indexation"),
                Arrays.asList(metadata.getValues(TikaCoreProperties.SUBJECT)));
        assertEquals("2000-12-01T00:00:00.000Z", metadata.get(TikaCoreProperties.CREATED));
        assertEquals("http://www.apache.org", metadata.get(TikaCoreProperties.IDENTIFIER));
        assertEquals("Fr", metadata.get(TikaCoreProperties.LANGUAGE));
    }

    @Test
    public void testLargeXmlReadFromTempFileOfTheStream() throws Exception {
        // above the size from which the text is read as a stream, without the whole document in memory
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\"?><root xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
                + "<dc:creator>The creator</dc:creator>");
        while (xml.length() < 21 << 20) {
            xml.append("<item name=\"attributeValue\">some text</item>\n");
        }
        xml.append("<item>lastText</item></root>");
        Metadata metadata = new Metadata();
        BodyContentHandler handler = new BodyContentHandler(-1);
        // the stream is copied to a temp file, which is deleted when the stream is closed, and
        // that file is read again for the Dublin Core elements and for the strings
        try (TikaInputStream stream = TikaInputStream
                .get(new ByteArrayInputStream(xml.toString().getBytes(StandardCharsets.UTF_8)))) {
            new XMLParser().parse(stream, handler, metadata, new ParseContext());
        }
        assertEquals("The creator", metadata.get(TikaCoreProperties.CREATOR));
        String text = handler.toString();
        assertTrue(text.contains("lastText"));
        assertTrue(text.contains("attributeValue"));
    }

    @Test
    public void testDublinCoreOfMalformedXml() throws Exception {
        // the text is extracted and the elements read before the error are kept
        String xml = "<r xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>Broken file</dc:title>"
                + "<a>some text<b></a><dc:creator>Nobody</dc:creator>";
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = TikaInputStream.get(xml.getBytes(StandardCharsets.UTF_8))) {
            new XMLParser().parse(stream, handler, metadata, new ParseContext());
        }
        assertTrue(handler.toString().contains("some text"));
        assertEquals("Broken file", metadata.get(TikaCoreProperties.TITLE));
        assertNull(metadata.get(TikaCoreProperties.CREATOR));
    }

    @Test
    public void testNoDublinCoreWithoutNamespace() throws Exception {
        String xml = "<r><creator>Not Dublin Core</creator></r>";
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = TikaInputStream.get(xml.getBytes(StandardCharsets.UTF_8))) {
            new XMLParser().parse(stream, new BodyContentHandler(), metadata, new ParseContext());
        }
        assertNull(metadata.get(TikaCoreProperties.CREATOR));
    }

    private static Metadata parse(String xml) throws Exception {
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = TikaInputStream.get(xml.getBytes(StandardCharsets.UTF_8))) {
            new XMLParser().parse(stream, new BodyContentHandler(-1), metadata, new ParseContext());
        }
        return metadata;
    }

    private static void assertTitles(Metadata metadata, String... titles) {
        assertEquals(Arrays.asList(titles), Arrays.asList(metadata.getValues(TikaCoreProperties.TITLE)));
    }

    @Test
    public void testTitleWithoutDublinCore() throws Exception {
        // the first title element is the title of the file, as in an RFC
        assertTitles(parse("<rfc><front><title>HTTP Semantics</title></front><back><title>Other</title></back></rfc>"),
                "HTTP Semantics");
        // empty titles are skipped and the text of the inner elements is part of the title
        assertTitles(parse("<a><title> </title><b><title>The <i>second</i>\n title</title></b></a>"), "The second title");
        // the element of a default namespace has no prefix
        assertTitles(parse("<feed xmlns=\"http://www.w3.org/2005/Atom\"><title>The feed</title></feed>"), "The feed");
        // the elements with a prefix belong to another vocabulary
        assertTitles(parse("<a xmlns:x=\"urn:x\"><x:title>Not the title</x:title></a>"));
        assertTitles(parse("<a><b>no title</b></a>"));
    }

    @Test
    public void testTitleOfDublinCoreComesFirst() throws Exception {
        String dc = " xmlns:dc=\"http://purl.org/dc/elements/1.1/\"";
        assertTitles(parse("<a" + dc + "><dc:title>DC title</dc:title></a>"), "DC title");
        assertTitles(parse("<a" + dc + "><title>Plain title</title><dc:title>DC title</dc:title></a>"), "DC title");
        assertTitles(parse("<a" + dc + "><dc:title> </dc:title><title>Plain title</title></a>"), "Plain title");
        // a malformed file keeps the title read before the error
        assertTitles(parse("<a><title>Broken</title><b></a>"), "Broken");
    }

    @Test
    public void testDublinCoreElementsLimit() throws Exception {
        // files with many records do not put all their values in a single item
        StringBuilder xml = new StringBuilder("<list xmlns:dc=\"http://purl.org/dc/elements/1.1/\">");
        for (int i = 0; i < XMLParser.MAX_DUBLIN_CORE_ELEMENTS + 500; i++) {
            xml.append("<dc:subject>Subject ").append(i).append("</dc:subject>");
        }
        xml.append("</list>");
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler(-1);
        try (TikaInputStream stream = TikaInputStream.get(xml.toString().getBytes(StandardCharsets.UTF_8))) {
            new XMLParser().parse(stream, handler, metadata, new ParseContext());
        }
        assertEquals(XMLParser.MAX_DUBLIN_CORE_ELEMENTS, metadata.getValues(TikaCoreProperties.SUBJECT).length);
        // the text is not limited
        assertTrue(handler.toString().contains("Subject " + (XMLParser.MAX_DUBLIN_CORE_ELEMENTS + 499)));
    }

}
