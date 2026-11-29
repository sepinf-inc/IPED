package iped.parsers.util;

import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.SAXException;

/**
 * Helper to write HTML tables into an existing {@link XHTMLContentHandler}.
 */
public class HtmlTableWriter {

    private final XHTMLContentHandler xhtml;

    public HtmlTableWriter(XHTMLContentHandler xhtml) {
        this.xhtml = xhtml;
    }

    public void startTable() throws SAXException {
        xhtml.startElement("table");
    }

    public void endTable() throws SAXException {
        xhtml.endElement("table");
    }

    /**
     * Adds a row. If firstHead is true, the first value is written as a header cell.
     */
    public void addRow(boolean firstHead, String... values) throws SAXException {
        xhtml.startElement("tr");

        int i = 0;
        for (String value : values) {
            String elem = firstHead && (i++ == 0) ? "th" : "td";
            xhtml.startElement(elem);
            xhtml.characters(value != null ? value : "");
            xhtml.endElement(elem);
        }

        xhtml.endElement("tr");
    }
}
