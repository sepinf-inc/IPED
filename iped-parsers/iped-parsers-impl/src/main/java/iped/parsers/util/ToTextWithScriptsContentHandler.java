package iped.parsers.util;

import java.io.Writer;

import org.apache.tika.sax.ToTextContentHandler;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;

/**
 * Writes the text of a document, including the text of the script elements,
 * which {@link ToTextContentHandler} skips since Tika 1.20. The text of the
 * style elements is still skipped.
 */
public class ToTextWithScriptsContentHandler extends ToTextContentHandler {

    private static final String SCRIPT = "script";
    private static final char[] NEW_LINE = { '\n' };

    private boolean scriptStarted = false;

    public ToTextWithScriptsContentHandler(Writer writer) {
        super(writer);
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes atts) throws SAXException {
        if (SCRIPT.equalsIgnoreCase(qName)) {
            scriptStarted = true;
        } else {
            super.startElement(uri, localName, qName, atts);
        }
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {
        if (scriptStarted) {
            // so that the script is not joined to the word before it. After a script, a new line
            // is already written by XHTMLContentHandler
            scriptStarted = false;
            super.characters(NEW_LINE, 0, 1);
        }
        super.characters(ch, start, length);
    }

    @Override
    public void endElement(String uri, String localName, String qName) throws SAXException {
        if (SCRIPT.equalsIgnoreCase(qName)) {
            scriptStarted = false;
        } else {
            super.endElement(uri, localName, qName);
        }
    }

}
