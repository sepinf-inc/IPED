package iped.parsers.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

import javax.xml.XMLConstants;

import org.apache.tika.parser.ParseContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

/**
 * Sends the elements of a HTML document to a content handler as they are,
 * without the filtering done by the HTML parser of Tika. The HTML, HEAD and BODY
 * elements are dropped, as the handler is expected to be inside a document
 * already, and the names of the elements are upper cased.
 */
public class IndentityHtmlParser {

    private static final Set<String> IGNORE_ELEMENTS = Set.of("HTML", "HEAD", "BODY");

    public void parse(InputStream is, ParseContext context, ContentHandler handler) throws IOException, SAXException {
        Document doc = Jsoup.parse(is, StandardCharsets.UTF_8.name(), "");
        try {
            doc.traverse(new SaxVisitor(handler));
        } catch (SAXRuntimeException e) {
            throw (SAXException) e.getCause();
        }
    }

    private static class SAXRuntimeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SAXRuntimeException(SAXException cause) {
            super(cause);
        }
    }

    private static class SaxVisitor implements NodeVisitor {

        private final ContentHandler handler;

        SaxVisitor(ContentHandler handler) {
            this.handler = handler;
        }

        @Override
        public void head(Node node, int depth) {
            try {
                if (node instanceof Document) {
                    return;
                } else if (node instanceof Element) {
                    String name = getName((Element) node);
                    if (!IGNORE_ELEMENTS.contains(name)) {
                        AttributesImpl attributes = new AttributesImpl();
                        for (Attribute attr : node.attributes()) {
                            String key = attr.getKey();
                            // attributes with name space are dropped
                            if (!key.equals(XMLConstants.XMLNS_ATTRIBUTE) && key.indexOf(':') < 0) {
                                attributes.addAttribute(XMLConstants.NULL_NS_URI, key, key, "CDATA", attr.getValue());
                            }
                        }
                        handler.startElement(XMLConstants.NULL_NS_URI, name, name, attributes);
                    }
                } else if (node instanceof TextNode) {
                    characters(((TextNode) node).getWholeText());
                } else if (node instanceof DataNode) {
                    // content of script and style elements
                    characters(((DataNode) node).getWholeData());
                }
            } catch (SAXException e) {
                throw new SAXRuntimeException(e);
            }
        }

        @Override
        public void tail(Node node, int depth) {
            if (node instanceof Element && !(node instanceof Document)) {
                String name = getName((Element) node);
                if (!IGNORE_ELEMENTS.contains(name)) {
                    try {
                        handler.endElement(XMLConstants.NULL_NS_URI, name, name);
                    } catch (SAXException e) {
                        throw new SAXRuntimeException(e);
                    }
                }
            }
        }

        private void characters(String text) throws SAXException {
            char[] chars = text.toCharArray();
            handler.characters(chars, 0, chars.length);
        }

        private static String getName(Element element) {
            return element.normalName().toUpperCase(Locale.ENGLISH);
        }
    }

}
