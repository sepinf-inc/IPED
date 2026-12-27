package iped.parsers.util;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

public class ToXMLContentHandlerTest {

    private static final String XHTML = "http://www.w3.org/1999/xhtml";
    private static final AttributesImpl NO_ATTS = new AttributesImpl();

    private static void chars(ToXMLContentHandler handler, String text) throws SAXException {
        handler.characters(text.toCharArray(), 0, text.length());
    }

    @Test
    public void testTextIsEscaped() throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        handler.startElement("", "p", "p", NO_ATTS);
        chars(handler, "a < b & \"c\" > d");
        handler.endElement("", "p", "p");
        handler.endDocument();
        assertEquals("<p>a &lt; b &amp; \"c\" &gt; d</p>", handler.toString());
    }

    @Test
    public void testStyleAndScriptAreNotEscaped() throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        handler.startElement("", "head", "head", NO_ATTS);
        handler.startElement("", "STYLE", "STYLE", NO_ATTS);
        chars(handler, "a > b { content: \"&\"; }");
        handler.endElement("", "STYLE", "STYLE");
        handler.startElement("", "script", "script", NO_ATTS);
        chars(handler, "if (a < b && c) {}");
        handler.endElement("", "script", "script");
        handler.endElement("", "head", "head");
        handler.startElement("", "p", "p", NO_ATTS);
        chars(handler, "a < b");
        handler.endElement("", "p", "p");
        handler.endDocument();
        assertEquals("<head><STYLE>a > b { content: \"&\"; }</STYLE><script>if (a < b && c) {}</script></head>"
                + "<p>a &lt; b</p>", handler.toString());
    }

    @Test
    public void testEmptyStyleIsSelfClosed() throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        handler.startElement("", "style", "style", NO_ATTS);
        handler.endElement("", "style", "style");
        handler.endDocument();
        assertEquals("<style />", handler.toString());
    }

    @Test
    public void testDeclaredNamespaceKeepsItsPrefix() throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        handler.startPrefixMapping("", XHTML);
        handler.startPrefixMapping("x", "urn:x");
        handler.startElement(XHTML, "html", "html", NO_ATTS);
        AttributesImpl atts = new AttributesImpl();
        atts.addAttribute("urn:x", "id", "x:id", "CDATA", "1 & 2");
        handler.startElement("urn:x", "item", "x:item", atts);
        handler.endElement("urn:x", "item", "x:item");
        handler.endElement(XHTML, "html", "html");
        handler.endDocument();
        assertEquals("<html xmlns=\"" + XHTML + "\" xmlns:x=\"urn:x\"><x:item x:id=\"1 &amp; 2\" /></html>",
                sorted(handler.toString()));
    }

    @Test
    public void testUndeclaredNamespaceHasNoPrefix() throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        handler.startElement(XHTML, "html", "html", NO_ATTS);
        AttributesImpl atts = new AttributesImpl();
        atts.addAttribute("urn:y", "id", "y:id", "CDATA", "1");
        handler.startElement("urn:x", "item", "x:item", atts);
        chars(handler, "text");
        handler.endElement("urn:x", "item", "x:item");
        handler.endElement(XHTML, "html", "html");
        handler.endDocument();
        assertEquals("<html><item id=\"1\">text</x:item></html>", handler.toString());
    }

    @Test
    public void testNamespaceIsForgottenAfterItsElement() throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        handler.startElement("", "root", "root", NO_ATTS);
        handler.startPrefixMapping("x", "urn:x");
        handler.startElement("urn:x", "a", "x:a", NO_ATTS);
        handler.endElement("urn:x", "a", "x:a");
        handler.startElement("urn:x", "b", "x:b", NO_ATTS);
        handler.endElement("urn:x", "b", "x:b");
        handler.endElement("", "root", "root");
        handler.endDocument();
        assertEquals("<root><x:a xmlns:x=\"urn:x\" /><b /></root>", handler.toString());
    }

    @Test
    public void testDefaultNamespaceInsideAnElement() throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        handler.startElement("", "root", "root", NO_ATTS);
        // not declared: its elements have no prefix, with or without the declaration
        handler.startPrefixMapping("", "urn:x");
        handler.startElement("urn:x", "a", "a", NO_ATTS);
        handler.endElement("urn:x", "a", "a");
        // a prefix is declared
        handler.startPrefixMapping("y", "urn:y");
        handler.startElement("urn:y", "b", "y:b", NO_ATTS);
        handler.endElement("urn:y", "b", "y:b");
        handler.endElement("", "root", "root");
        handler.endDocument();
        assertEquals("<root><a /><y:b xmlns:y=\"urn:y\" /></root>", handler.toString());
    }

    @Test
    public void testEndOfElementNotStarted() throws Exception {
        ToXMLContentHandler handler = new ToXMLContentHandler();
        handler.startDocument();
        handler.startElement("", "p", "p", NO_ATTS);
        chars(handler, "a");
        handler.endElement("", "p", "p");
        handler.endElement("", "div", "div");
        handler.startElement("", "p", "p", NO_ATTS);
        handler.endElement("", "p", "p");
        handler.endDocument();
        assertEquals("<p>a</p></div><p />", handler.toString());
    }

    @Test
    public void testEncodingDeclaration() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ToXMLContentHandler handler = new ToXMLContentHandler(out, "UTF-8");
        handler.startDocument();
        handler.startElement("", "p", "p", NO_ATTS);
        chars(handler, "ação");
        handler.endElement("", "p", "p");
        handler.endDocument();
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<p>ação</p>",
                new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    // the namespace declarations of an element are written in the order of a hash map
    private static String sorted(String xml) {
        String a = " xmlns=\"" + XHTML + "\"";
        String b = " xmlns:x=\"urn:x\"";
        return xml.replace(b + a, a + b);
    }

}
