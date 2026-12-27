package iped.parsers.util;

import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

/**
 * The XML serializer of Tika, more tolerant with the events it receives:
 * <ul>
 * <li>the text that follows the start of a style or script element is written
 * as it is, without escaping;</li>
 * <li>an element or attribute of a namespace that was not declared is written
 * without a prefix, instead of stopping with an error;</li>
 * <li>the end of an element that was not started is written, instead of
 * failing.</li>
 * <li>inside an element, a new namespace is not declared as the default one
 * (its elements are written without a prefix anyway).</li>
 * </ul>
 */
public class ToXMLContentHandler extends org.apache.tika.sax.ToXMLContentHandler {

    protected boolean inStyle = false;
    protected boolean inScript = false;

    // namespaces declared by each open element, the innermost first
    private final Deque<Set<String>> declaredNamespaces = new ArrayDeque<>();

    public ToXMLContentHandler(OutputStream stream, String encoding) throws UnsupportedEncodingException {
        super(stream, encoding);
    }

    public ToXMLContentHandler(String encoding) {
        super(encoding);
    }

    public ToXMLContentHandler() {
        super();
    }

    @Override
    public void startDocument() throws SAXException {
        declaredNamespaces.clear();
        super.startDocument();
    }

    @Override
    public void startPrefixMapping(String prefix, String uri) throws SAXException {
        // inside an element, a namespace not declared yet already has the empty prefix
        if (prefix.isEmpty() && !declaredNamespaces.isEmpty() && uri != null && !uri.equals(declaredOrEmpty(uri))) {
            return;
        }
        super.startPrefixMapping(prefix, uri);
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes atts) throws SAXException {
        String name = localName.toLowerCase();
        inStyle = name.equals("style");
        inScript = name.equals("script");

        // "namespaces" has the ones declared for this element, the parent class clears it
        declaredNamespaces.push(namespaces.isEmpty() ? Collections.emptySet() : new HashSet<>(namespaces.keySet()));

        super.startElement(declaredOrEmpty(uri), localName, qName, withDeclaredNamespaces(atts));
    }

    @Override
    public void endElement(String uri, String localName, String qName) throws SAXException {
        if (declaredNamespaces.isEmpty()) {
            // no open element: the parent class would fail going back to its parent
            write("</" + qName + ">");
            namespaces.clear();
            return;
        }
        super.endElement(uri, localName, qName);
        declaredNamespaces.pop();
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {
        if (inStyle || inScript) {
            // closes the start tag, if it is still open, and writes nothing else
            super.characters(ch, start, 0);
            write(new String(ch, start, length));
        } else {
            super.characters(ch, start, length);
        }
    }

    private String declaredOrEmpty(String uri) {
        if (uri == null || uri.isEmpty()) {
            return uri;
        }
        for (Set<String> declared : declaredNamespaces) {
            if (declared.contains(uri)) {
                return uri;
            }
        }
        return "";
    }

    private Attributes withDeclaredNamespaces(Attributes atts) {
        AttributesImpl copy = null;
        for (int i = 0; i < atts.getLength(); i++) {
            String uri = atts.getURI(i);
            if (uri != null && !uri.equals(declaredOrEmpty(uri))) {
                if (copy == null) {
                    copy = new AttributesImpl(atts);
                }
                copy.setURI(i, "");
            }
        }
        return copy != null ? copy : atts;
    }

}
