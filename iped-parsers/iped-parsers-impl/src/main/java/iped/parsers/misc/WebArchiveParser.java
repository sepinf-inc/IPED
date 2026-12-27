package iped.parsers.misc;

import java.io.IOException;
import java.util.Date;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.warc.WARCParser;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.util.MetadataUtil;

/**
 * The WARC and ARC parser of Tika, which gives the body of each HTTP response of
 * a web archive as an embedded document, with the headers of the record and of
 * the response in its metadata.
 * <p>
 * Tika only names a record, with its id, when the archive has a warcinfo
 * record. Here each one is named after the address it was captured from, as a
 * file downloaded from it would be. The id is kept in the metadata.
 */
@TikaComponent(name = "iped-warc-parser", spi = false)
public class WebArchiveParser extends WARCParser {

    private static final long serialVersionUID = 1L;

    public static final String TARGET_URI = WARC_PREFIX + "WARC-Target-URI";

    public static final String CAPTURE_DATE = WARC_PREFIX + "WARC-Date";

    static {
        // keeps the keys of the records as they are, without the prefix of the type of the content
        MetadataUtil.addCustomMetadataPrefix(WARC_PREFIX);
        MetadataUtil.setMetadataType(CAPTURE_DATE, Date.class);
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        EmbeddedDocumentExtractor configured = context.get(EmbeddedDocumentExtractor.class);
        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        context.set(EmbeddedDocumentExtractor.class, new RecordNameExtractor(extractor));
        try {
            super.parse(stream, handler, metadata, context);
        } finally {
            context.set(EmbeddedDocumentExtractor.class, configured);
        }
    }

    /**
     * @return the last segment of the path of the address, or its host when it has
     *         no path, without the query and the fragment
     */
    static String getNameFromUri(String uri) {
        String name = uri.trim();
        if (name.startsWith("<") && name.endsWith(">")) {
            name = name.substring(1, name.length() - 1);
        }
        for (char c : new char[] { '?', '#' }) {
            int idx = name.indexOf(c);
            if (idx >= 0) {
                name = name.substring(0, idx);
            }
        }
        int scheme = name.indexOf("://");
        if (scheme >= 0) {
            name = name.substring(scheme + 3);
        }
        while (name.endsWith("/")) {
            name = name.substring(0, name.length() - 1);
        }
        name = name.substring(name.lastIndexOf('/') + 1);
        return name.isEmpty() ? null : name;
    }

    private static class RecordNameExtractor implements EmbeddedDocumentExtractor {

        private final EmbeddedDocumentExtractor extractor;

        private RecordNameExtractor(EmbeddedDocumentExtractor extractor) {
            this.extractor = extractor;
        }

        private static void setName(Metadata metadata) {
            // only the records have this key, not the documents embedded in them
            String uri = metadata.get(TARGET_URI);
            if (uri != null) {
                String name = getNameFromUri(uri);
                if (name != null) {
                    metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
                }
            }
        }

        @Override
        public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
            setName(metadata);
            return extractor.shouldParseEmbedded(metadata, context);
        }

        @Override
        public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
                throws SAXException, IOException {
            setName(metadata);
            extractor.parseEmbedded(stream, handler, metadata, context, outputHtml);
        }
    }

}
