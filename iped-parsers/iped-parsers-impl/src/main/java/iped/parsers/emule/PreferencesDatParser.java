package iped.parsers.emule;

import java.io.IOException;
import java.util.Collections;
import java.util.Set;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.usnjrnl.Util;
import iped.parsers.util.Messages;

@TikaComponent(name = "iped-preferences-dat-parser", spi = false)
public class PreferencesDatParser extends AbstractParser {

    public static final String EMULE_PREFERENCES_MIME_TYPE = "application/x-emule-preferences-dat"; //$NON-NLS-1$
    private static final Set<MediaType> SUPPORTED_TYPES = Collections
            .singleton(MediaType.parse(EMULE_PREFERENCES_MIME_TYPE));

    /** 
     * 
     */
    private static final long serialVersionUID = 1L;

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        // TODO Auto-generated method stub

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();
        int version = -1;
        byte b[] = new byte[16];

        version = stream.read();
        for (int i = 0; i < b.length;) {
            int readbytes = stream.read(b, i, b.length - i);
            if (readbytes >= 0) {
                i += readbytes;
            } else {
                throw new TikaException("Invalid file");
            }
        }

        xhtml.startElement("table", "border", "1");
        xhtml.startElement("tr");

        xhtml.startElement("td");
        xhtml.characters(Messages.getString("PreferencesDat.Version"));
        xhtml.endElement("td");
        xhtml.startElement("td");
        xhtml.characters(Integer.toString(version));
        xhtml.endElement("td");

        xhtml.endElement("tr");

        xhtml.startElement("tr");

        xhtml.startElement("td");
        xhtml.characters(Messages.getString("PreferencesDat.UserHash"));
        xhtml.endElement("td");
        xhtml.startElement("td");

        xhtml.characters(Util.byteArrayToHex(b));

        xhtml.endElement("td");

        xhtml.endElement("tr");

        xhtml.endElement("table");

        xhtml.endDocument();

    }

}
