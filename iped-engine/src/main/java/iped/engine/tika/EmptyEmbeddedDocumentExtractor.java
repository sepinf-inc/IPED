package iped.engine.tika;

import java.io.IOException;
import java.io.Serializable;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.io.TikaInputStream;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

public class EmptyEmbeddedDocumentExtractor implements EmbeddedDocumentExtractor, Serializable {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    @Override
    public void parseEmbedded(TikaInputStream arg0, ContentHandler arg1, Metadata arg2, ParseContext context, boolean arg3)
            throws SAXException, IOException {
        // ignore
    }

    @Override
    public boolean shouldParseEmbedded(Metadata arg0, ParseContext context) {
        return false;
    }

}
