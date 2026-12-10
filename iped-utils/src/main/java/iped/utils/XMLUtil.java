package iped.utils;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.apache.tika.utils.XMLReaderUtils;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public class XMLUtil {

    /**
     * Returns a {@link DocumentBuilder} created by the hardened factory of Tika's
     * {@link XMLReaderUtils} (secure processing, external entities and external
     * DTDs are never loaded), but that builds the same DOM of a plain
     * <code>DocumentBuilderFactory.newInstance()</code>: not namespace aware and
     * with the entities declared in the internal DTD expanded.
     * <p>
     * Use it when the code reading the DOM depends on that, like XPath expressions
     * or XSL templates written without namespaces. Otherwise prefer
     * {@link XMLReaderUtils#buildDOM(java.io.InputStream)}, which is namespace
     * aware, drops the entity references and reuses pooled builders.
     */
    public static DocumentBuilder newNonNSDocumentBuilder() throws ParserConfigurationException {
        DocumentBuilderFactory factory = XMLReaderUtils.getDocumentBuilderFactory();
        factory.setNamespaceAware(false);
        factory.setExpandEntityReferences(true);
        return factory.newDocumentBuilder();
    }

    static public Element getFirstElement(Element el, String tagName) {
        NodeList snl = el.getElementsByTagName(tagName);
        if (snl != null) {
            return (Element) snl.item(0);
        } else {
            return null;
        }
    }

}
