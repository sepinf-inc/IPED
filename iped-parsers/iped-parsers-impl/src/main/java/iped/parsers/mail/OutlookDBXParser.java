package iped.parsers.mail;

import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.standard.StandardParser;
import iped.parsers.util.EmbeddedDocuments;

@TikaComponent(name = "iped-outlook-dbx-parser", spi = false)
public class OutlookDBXParser extends AbstractParser {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(OutlookDBXParser.class);

    private static final AtomicBoolean logged = new AtomicBoolean();

    public static final String DBX_PARSER_IMPL_SYS_PROP = "dbxParserImpl"; //$NON-NLS-1$

    private static final String DEFAULT_DBX_PARSER_IMPL = "dpf.sp.gpinf.indexer.parsers.OutlookDBXParserImpl"; //$NON-NLS-1$

    private Parser parserImpl;

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {

        try {
            String implName = System.getProperty(DBX_PARSER_IMPL_SYS_PROP, DEFAULT_DBX_PARSER_IMPL);
            parserImpl = (Parser) Class.forName(implName).getDeclaredConstructor().newInstance();
            return parserImpl.getSupportedTypes(context);

        } catch (Throwable e) {
            if (!logged.getAndSet(true)) {
                String msg = "DBX parser not found, DBX mailboxes will NOT be expanded."; //$NON-NLS-1$
                // are we in analysis app?
                if (System.getProperty("iped.javaVersionChecked") != null)
                    LOGGER.info(msg);
                else
                    LOGGER.error(msg);
            }
            return Collections.emptySet();
        }
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        EmbeddedDocumentExtractorDecorator eded = new EmbeddedDocumentExtractorDecorator(extractor);

        context.set(EmbeddedDocumentExtractor.class, eded);
        parserImpl.parse(stream, handler, metadata, context);
        context.set(EmbeddedDocumentExtractor.class, extractor);

    }

    private class EmbeddedDocumentExtractorDecorator implements EmbeddedDocumentExtractor {

        private EmbeddedDocumentExtractor extractor;

        public EmbeddedDocumentExtractorDecorator(EmbeddedDocumentExtractor extractor) {
            this.extractor = extractor;
        }

        @Override
        public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
            return extractor.shouldParseEmbedded(metadata, context);
        }

        @Override
        public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
                throws SAXException, IOException {

            if (metadata.get(HttpHeaders.CONTENT_TYPE).equals("message/rfc822")) //$NON-NLS-1$
                metadata.set(StandardParser.INDEXER_CONTENT_TYPE, "message/rfc822"); //$NON-NLS-1$

            EmbeddedDocuments.parseEmbedded(extractor, stream, handler, metadata, context, outputHtml);

        }

    }

}
