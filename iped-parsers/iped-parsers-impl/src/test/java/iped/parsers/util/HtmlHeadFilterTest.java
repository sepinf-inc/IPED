package iped.parsers.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.JSoupParser;
import org.apache.tika.parser.html.JsoupFilter;
import org.apache.tika.sax.BodyContentHandler;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.select.Elements;
import org.junit.Test;

public class HtmlHeadFilterTest {

    private static final String HTML = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>Page title</title>"
            + "<meta name=\"viewport\" content=\"width=1\"><meta property=\"og:title\" content=\"ogvalue\"></head>"
            + "<body><p>bodyword</p><svg><title>drawing</title></svg></body></html>";

    private static final byte[] BINARY_HEADER = { '0', '\\', 'a', (byte) 0xa7, 0x1b, 'x', (byte) 0xfb, 5, 0, 0, 0, '#', 0, 0, 0, 'h',
            (byte) 0xb9, 0, 0, 0, 0 };

    private static class Result {
        Metadata metadata = new Metadata();
        String text;
    }

    private static Result parse(byte[] prefix, String html, boolean filter) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(prefix);
        bytes.write(html.getBytes(StandardCharsets.UTF_8));
        ParseContext context = new ParseContext();
        if (filter) {
            context.set(JsoupFilter.class, HtmlHeadFilter.INSTANCE);
        }
        Result result = new Result();
        BodyContentHandler handler = new BodyContentHandler(-1);
        try (TikaInputStream tis = TikaInputStream.get(bytes.toByteArray())) {
            new JSoupParser().parse(tis, handler, result.metadata, context);
        }
        result.text = handler.toString();
        return result;
    }

    private static boolean hasMeta(Metadata metadata, String suffix, String value) {
        for (String name : metadata.names()) {
            if (name.endsWith(suffix) && value.equals(metadata.get(name))) {
                return true;
            }
        }
        return false;
    }

    private static void assertHead(Result result) {
        assertEquals("Page title", result.metadata.get(TikaCoreProperties.TITLE));
        assertTrue(hasMeta(result.metadata, "viewport", "width=1"));
        assertTrue(hasMeta(result.metadata, "og:title", "ogvalue"));
        assertTrue(result.text.contains("bodyword"));
        // the title of the drawing is not the one of the page
        assertTrue(result.text.contains("drawing"));
    }

    @Test
    public void testCleanDocumentIsNotChanged() throws Exception {
        assertHead(parse(new byte[0], HTML, true));
        Result unfiltered = parse(new byte[0], HTML, false);
        assertHead(unfiltered);
        assertEquals(unfiltered.text, parse(new byte[0], HTML, true).text);
    }

    @Test
    public void testTextBeforeTheMarkup() throws Exception {
        byte[] prefix = "HTTP/1.1 200 OK\r\nServer: test\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        // Tika alone does not read the head that comes after some text
        Result unfiltered = parse(prefix, HTML, false);
        assertTrue(StringUtils.isEmpty(unfiltered.metadata.get(TikaCoreProperties.TITLE)));
        assertFalse(hasMeta(unfiltered.metadata, "viewport", "width=1"));

        Result result = parse(prefix, HTML, true);
        assertHead(result);
        assertTrue(result.text.contains("Server: test"));
    }

    @Test
    public void testBinaryHeaderBeforeTheMarkup() throws Exception {
        assertHead(parse(BINARY_HEADER, HTML, true));
    }

    @Test
    public void testOnlyTheFirstTitleIsMoved() throws Exception {
        String html = "some text <title>First</title><p>bodyword</p><title>Second</title>";
        Result result = parse(new byte[0], html, true);
        assertEquals("First", result.metadata.get(TikaCoreProperties.TITLE));
        assertTrue(result.text.contains("Second"));
    }

    @Test
    public void testTitleOfDrawingIsNotTheTitleOfThePage() throws Exception {
        String html = "some text <svg><title>drawing</title></svg><p>bodyword</p>";
        Result result = parse(new byte[0], html, true);
        assertTrue(StringUtils.isEmpty(result.metadata.get(TikaCoreProperties.TITLE)));
        assertTrue(result.text.contains("drawing"));
    }

    @Test
    public void testScriptsAreReplacedWithTextInTheBody() throws Exception {
        String html = HTML.replace("</head>", "<script>first</script><script src=\"a.js\"></script><script>second</script></head>")
                .replace("</body>", "<svg><script>third</script></svg></body>");
        Document doc = Jsoup.parse(html);
        assertSame(doc, HtmlHeadFilter.INSTANCE.filter(doc, new Metadata(), new ParseContext()));
        assertEquals("Page title", doc.title());
        Elements scripts = doc.body().select("pre");
        assertEquals(3, scripts.size());
        assertSame(doc.body().firstElementChild(), scripts.get(0));
        assertEquals("first", scripts.get(0).text());
        assertEquals("second", scripts.get(1).text());
        assertEquals("third", scripts.get(2).text());
        // only the one without text is left
        assertEquals("a.js", doc.select("script").attr("src"));
        assertEquals(1, doc.select("script").size());
        // the metadata of the head are the same
        assertHead(parse(new byte[0], html, true));
    }

}
