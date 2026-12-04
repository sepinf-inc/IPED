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
     * Adds a row with all values written as header cells.
     */
    public void addHeaderRow(String... values) throws SAXException {
        xhtml.startElement("tr");
        for (String value : values) {
            xhtml.element("th", value != null ? value : "");
        }
        xhtml.endElement("tr");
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

    /**
     * Adds a row with a header cell and a value cell, only if the value is not blank.
     */
    public void addOptionalRow(String header, String value) throws SAXException {
        if (value != null && !value.isBlank()) {
            addRow(true, header, value);
        }
    }

    /**
     * Starts a row with a header cell and an open value cell. Must be followed by {@link #endRow()}.
     */
    public void startRow(String header) throws SAXException {
        xhtml.startElement("tr");
        xhtml.element("th", header);
        xhtml.startElement("td");
    }

    public void endRow() throws SAXException {
        xhtml.endElement("td");
        xhtml.endElement("tr");
    }
}
