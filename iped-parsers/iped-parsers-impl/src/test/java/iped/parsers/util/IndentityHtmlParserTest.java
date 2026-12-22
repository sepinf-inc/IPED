package iped.parsers.util;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.ToXMLContentHandler;
import org.junit.Test;

public class IndentityHtmlParserTest {

    @Test
    public void testElementsAreKept() throws Exception {
        String html = "<!DOCTYPE html><html><head><title>T</title><style>a > b {color: red}</style></head>"
                + "<body class=\"x\"><!-- comment --><div id=\"d\" xml:lang=\"pt\"><span class=\"c\">a &amp; b</span>"
                + "<br><img src=\"i.png\"></div></body></html>";
        ToXMLContentHandler handler = new ToXMLContentHandler();
        new IndentityHtmlParser().parse(new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)), new ParseContext(), handler);
        assertEquals("<TITLE>T</TITLE><STYLE>a &gt; b {color: red}</STYLE>"
                + "<DIV id=\"d\"><SPAN class=\"c\">a &amp; b</SPAN><BR /><IMG src=\"i.png\" /></DIV>", handler.toString());
    }

}
