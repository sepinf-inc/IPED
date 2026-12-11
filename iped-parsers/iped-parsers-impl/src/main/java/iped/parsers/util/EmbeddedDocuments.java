package iped.parsers.util;

import java.io.IOException;
import java.io.InputStream;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.utils.EmptyInputStream;

/**
 * Helper to send embedded documents to the {@link EmbeddedDocumentExtractor}
 * of the context.
 */
public class EmbeddedDocuments {

    private EmbeddedDocuments() {
    }

    /**
     * Sends an embedded document to the extractor, which only takes a
     * {@link TikaInputStream} since Tika 4. Like Tika did up to version 3, the
     * given stream is not closed and the temporary files created while the document
     * is processed are deleted before returning.
     */
    public static void parseEmbedded(EmbeddedDocumentExtractor extractor, InputStream stream, ContentHandler handler,
            Metadata metadata, ParseContext context, boolean outputHtml) throws SAXException, IOException {
        if (stream instanceof TikaInputStream) {
            extractor.parseEmbedded((TikaInputStream) stream, handler, metadata, context, outputHtml);
            return;
        }
        if (stream instanceof EmptyInputStream) {
            // a stream of known zero length tells the extractor that there is no content
            extractor.parseEmbedded(TikaInputStream.get(new byte[0]), handler, metadata, context, outputHtml);
            return;
        }
        try (TemporaryResources tmp = new TemporaryResources()) {
            extractor.parseEmbedded(TikaInputStream.get(stream, tmp, null), handler, metadata, context, outputHtml);
        }
    }

}
