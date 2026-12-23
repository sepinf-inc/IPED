package iped.parsers.html;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.HtmlMapper;
import org.apache.tika.parser.html.IdentityHtmlMapper;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ToXMLContentHandler;
import org.junit.Test;
import org.xml.sax.SAXException;

public class StreamingHtmlParserTest {

    private static final String HTML = "<html><head><title>The title</title>"
            + "<style>p { color: red }</style><script>var hidden = 1;</script></head>"
            + "<body>first <b>second</b> third<p>fourth <i>fifth <u>sixth</u></i> seventh</p>"
            + "<table><tr><td>eighth</td><td>ninth</td></tr><tr><td>tenth</td></tr></table>"
            + "eleventh<div>twelfth</div>thirteenth</body></html>";

    private static String parse(StreamingHtmlParser parser, String html, Metadata metadata)
            throws IOException, SAXException, TikaException {
        BodyContentHandler handler = new BodyContentHandler(-1);
        try (TikaInputStream tis = TikaInputStream.get(html.getBytes(StandardCharsets.UTF_8))) {
            parser.parse(tis, handler, metadata, new ParseContext());
        }
        return handler.toString();
    }

    private static List<String> words(String text) {
        return Arrays.asList(text.strip().split("\\s+"));
    }

    @Test
    public void testLargeDocumentKeepsTheTextInOrder() throws Exception {
        StreamingHtmlParser parser = new StreamingHtmlParser();
        Metadata domMetadata = new Metadata();
        String dom = parse(parser, HTML, domMetadata);

        parser.setMaxDomSize(10);
        Metadata streamMetadata = new Metadata();
        String stream = parse(parser, HTML, streamMetadata);

        assertEquals(Arrays.asList("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth",
                "ninth", "tenth", "eleventh", "twelfth", "thirteenth"), words(stream));
        // the same characters in the same order as the whole document in memory, which joins some words
        assertEquals(dom.replaceAll("\\s", ""), stream.replaceAll("\\s", ""));
        assertFalse(stream.contains("hidden"));
        assertFalse(stream.contains("color"));
        assertEquals("The title", streamMetadata.get(TikaCoreProperties.TITLE));
        assertEquals(domMetadata.get(TikaCoreProperties.TITLE), streamMetadata.get(TikaCoreProperties.TITLE));
    }

    @Test
    public void testLargeDocumentKeepsTheScripts() throws Exception {
        String html = HTML.replace("eleventh", "eleventh<script>if (a < b) shown();</script>"
                + "<svg><script>drawing();</script></svg><script src=\"a.js\"></script>");
        StreamingHtmlParser parser = new StreamingHtmlParser();
        parser.setMaxDomSize(10);
        // only if the mapper does not discard them, like the document that is not read as a stream
        assertFalse(parse(parser, html, new Metadata()).contains("shown"));
        assertFalse(parse(parser, html, new Metadata()).contains("drawing"));

        ParseContext context = new ParseContext();
        context.set(HtmlMapper.class, IdentityHtmlMapper.INSTANCE);
        ToXMLContentHandler handler = new ToXMLContentHandler();
        try (TikaInputStream tis = TikaInputStream.get(html.getBytes(StandardCharsets.UTF_8))) {
            parser.parse(tis, handler, new Metadata(), context);
        }
        String xml = handler.toString();
        assertTrue(xml, xml.contains("<script>var hidden = 1;</script>"));
        assertTrue(xml, xml.contains("<script>if (a &lt; b) shown();</script>"));
        assertTrue(xml, xml.contains("<script>drawing();</script>"));
        assertFalse(xml, xml.contains("color"));
    }

    @Test
    public void testLargeTable() throws Exception {
        StringBuilder html = new StringBuilder("<html><body><table>");
        for (int i = 0; i < 20000; i++) {
            html.append("<tr><td>row").append(i).append("</td><td>value").append(i).append("</td></tr>");
        }
        html.append("</table></body></html>");
        StreamingHtmlParser parser = new StreamingHtmlParser();
        parser.setMaxDomSize(1000);
        List<String> words = words(parse(parser, html.toString(), new Metadata()));
        assertEquals(40000, words.size());
        assertEquals("row0", words.get(0));
        assertEquals("value19999", words.get(39999));
    }

    @Test
    public void testLargeDocumentDoesNotCloseTheStream() throws Exception {
        StreamingHtmlParser parser = new StreamingHtmlParser();
        parser.setMaxDomSize(10);
        byte[] html = HTML.getBytes(StandardCharsets.UTF_8);
        try (TikaInputStream tis = TikaInputStream.get(new ByteArrayInputStream(html))) {
            // the temp file of the stream is deleted when the stream is closed
            Path path = tis.getPath();
            parser.parse(tis, new BodyContentHandler(-1), new Metadata(), new ParseContext());
            assertTrue(Files.exists(path));
            assertEquals(-1, tis.read());
        }
    }

    @Test
    public void testLargeDocumentKeepsTheMetadataOfTheHead() throws Exception {
        String html = "<html><head><title>The title</title><base href=\"http://example.org/dir/\">"
                + "<meta charset=\"utf-8\"><meta name=\"author\" content=\"The Author\">"
                + "<meta name=\"description\" content=\"The description\"><meta name=\"generator\" content=\"The generator\">"
                + "<meta name=\"keywords\" content=\"one, two\"><meta http-equiv=\"Content-Language\" content=\"pt-BR\">"
                + "<meta property=\"og:title\" content=\"The graph title\"><meta name=\"ICBM\" content=\"-15.78, -47.93\">"
                + "</head><body>text <meta name=\"inbody\" content=\"not a metadata\"> more text</body></html>";
        StreamingHtmlParser parser = new StreamingHtmlParser();
        Metadata dom = new Metadata();
        parse(parser, html, dom);
        parser.setMaxDomSize(10);
        Metadata stream = new Metadata();
        String text = parse(parser, html, stream);

        List<String> values = new ArrayList<>();
        for (String name : stream.names()) {
            values.addAll(Arrays.asList(stream.getValues(name)));
        }
        for (String value : new String[] { "The title", "The Author", "The description", "The generator", "one, two", "pt-BR",
                "The graph title", "http://example.org/dir/" }) {
            assertTrue(value + " not in " + values, values.contains(value));
        }
        assertFalse(values.contains("not a metadata"));
        // the same metadata, with the same names, of the document that is not read as a stream,
        // which also gets the charset in its type
        dom.remove(HttpHeaders.CONTENT_TYPE.getName());
        assertEquals(Arrays.asList(sorted(dom.names())), Arrays.asList(sorted(stream.names())));
        for (String name : dom.names()) {
            assertEquals(name, Arrays.asList(dom.getValues(name)), Arrays.asList(stream.getValues(name)));
        }
        assertEquals(Arrays.asList("text", "more", "text"), words(text));
    }

    private static String[] sorted(String[] names) {
        String[] copy = names.clone();
        Arrays.sort(copy);
        return copy;
    }

    @Test
    public void testLengthFromMetadata() throws Exception {
        StreamingHtmlParser parser = new StreamingHtmlParser();
        String dom = parse(parser, HTML, new Metadata());
        parser.setMaxDomSize(10);
        String stream = parse(parser, HTML, new Metadata());
        assertNotEquals(dom, stream);

        byte[] html = HTML.getBytes(StandardCharsets.UTF_8);
        for (boolean lengthInMetadata : new boolean[] { true, false }) {
            Metadata metadata = new Metadata();
            if (lengthInMetadata) {
                metadata.set(HttpHeaders.CONTENT_LENGTH, Integer.toString(html.length));
            }
            BodyContentHandler handler = new BodyContentHandler(-1);
            // a stream that does not know its length
            try (TikaInputStream tis = TikaInputStream.get(new ByteArrayInputStream(html))) {
                assertFalse(tis.hasLength());
                parser.parse(tis, handler, metadata, new ParseContext());
            }
            assertEquals(lengthInMetadata ? stream : dom, handler.toString());
        }
    }

}
