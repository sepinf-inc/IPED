package iped.parsers.misc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.serialization.ComponentNameResolver;
import org.apache.tika.sax.EmbeddedContentHandler;
import org.apache.tika.utils.ParserUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.io.IStreamSource;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.ItemInfo;
import iped.utils.IOUtil;

/**
 * Runs a list of parsers sequentially on a file.
 * 
 * @author Nassif
 *
 */
@TikaComponent(name = "iped-multiple-parser", spi = false)
public class MultipleParser extends AbstractParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    private static final Logger logger = LoggerFactory.getLogger(MultipleParser.class);

    private List<Parser> parsers = new ArrayList<>();

    private Set<MediaType> supportedTypes = new HashSet<>();

    private boolean stopAfterSomeParserWorks = false;

    private String parserName = MultipleParser.class.getSimpleName();

    public String getParserName() {
        return parserName;
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return supportedTypes;
    }

    public void addParser(Parser parser) {
        parsers.add(parser);
    }

    public void addSupportedTypes(Set<MediaType> mimes) {
        supportedTypes.addAll(mimes);
    }

    public void setParserName(String parserName) {
        this.parserName = parserName;
    }

    public void setStopAfterSomeParserWorks(boolean stopAfterSomeParserWorks) {
        this.stopAfterSomeParserWorks = stopAfterSomeParserWorks;
    }

    /**
     * @param names
     *            the parsers to run, in order. Each one is the name of a registered
     *            component, as used in the parsers configuration, or a class name.
     */
    public void setParsers(List<String> names) throws ReflectiveOperationException {
        for (String name : names) {
            if (!(name = name.trim()).isEmpty()) {
                Class<?> clazz;
                if (ComponentNameResolver.hasComponent(name)) {
                    clazz = ComponentNameResolver.resolveClass(name, MultipleParser.class.getClassLoader());
                } else {
                    clazz = Class.forName(name);
                }
                this.parsers.add((Parser) clazz.getDeclaredConstructor().newInstance());
            }
        }
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        
        ItemInfo itemInfo = context.get(ItemInfo.class);
        IStreamSource source = context.get(IStreamSource.class);
        TikaException tikaException = null;
        EmbeddedContentHandler embeddedHandler = new EmbeddedContentHandler(handler);
        embeddedHandler.startDocument();
        try {
            TikaInputStream tis = stream;
            boolean firstTis = true;
            // Without another source, the next parsers read the same stream again. Up to
            // 1 MB is kept in memory, instead of always copying the item to a temp file.
            boolean rewind = stream.hasFile() || source == null;
            if (rewind && parsers.size() > 1) {
                stream.enableRewind();
            }
            for (Parser parser : parsers) {
                if (tis == null) {
                    if (rewind) {
                        stream.rewind();
                        tis = stream;
                    } else {
                        tis = TikaInputStream.get(source.getSeekableInputStream());
                        firstTis = false;
                    }
                }
                Metadata newMetadata = getNewMetadata(metadata);
                try {
                    parser.parse(tis, embeddedHandler, newMetadata, context);

                    if (stopAfterSomeParserWorks) {
                        break;
                    }

                    // if this parser works, clear exception to not throw it
                    tikaException = null;

                } catch (Throwable e) {
                    ParserUtils.recordParserFailure(parser, e, newMetadata);
                    String filepath = itemInfo != null ? itemInfo.getPath() : "file";
                    logger.warn("Exception from {} on {}: {}", parser.getClass().getName(), filepath, e.toString());
                    if (tikaException == null) {
                        tikaException = new TikaException("Exception from " + parser.getClass().getName());
                    }
                    tikaException.addSuppressed(e);

                } finally {
                    ParserUtils.recordParserDetails(parser, newMetadata);
                    // merge even if parser fails, some meta could be extracted
                    mergeMetadata(metadata, newMetadata);
                    if (!firstTis) {
                        IOUtil.closeQuietly(tis);
                    }
                    tis = null;
                }
            }

        } finally {
            embeddedHandler.endDocument();
            if (tikaException != null) {
                throw tikaException;
            }
        }
    }

    private Metadata getNewMetadata(Metadata metadata) {
        Metadata newMetadata = new Metadata();
        newMetadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        newMetadata.set(HttpHeaders.CONTENT_LENGTH, metadata.get(HttpHeaders.CONTENT_LENGTH));
        newMetadata.set(HttpHeaders.CONTENT_TYPE, metadata.get(HttpHeaders.CONTENT_TYPE));
        newMetadata.set(StandardParser.INDEXER_CONTENT_TYPE,
                metadata.get(StandardParser.INDEXER_CONTENT_TYPE));
        return metadata;
    }

    private void mergeMetadata(Metadata metadata, Metadata newMetadata) {
        for (String name : newMetadata.names()) {
            Set<String> oldValues = new TreeSet<>(Arrays.asList(metadata.getValues(name)));
            for (String newVal : newMetadata.getValues(name)) {
                if (!oldValues.contains(newVal)) {
                    metadata.addTrusted(name, newVal);
                }
            }
        }
    }

}
