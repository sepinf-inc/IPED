package iped.parsers.compress;

import java.io.IOException;
import java.io.InputStream;

import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.config.JsonConfig;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.pkg.CompressorParser;
import org.apache.tika.parser.pkg.CompressorParserOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.util.ItemInfo;
import iped.utils.IOUtil;

/**
 * The parser of compressed files of Tika, reading all the members of a gzip
 * file (RFC 1952). Tika stops after the first one or, with its option
 * decompressConcatenated, fails if anything else follows the last one, like the
 * padding of a carved file.
 * <p>
 * The other formats are read as Tika does.
 */
@TikaComponent(name = "iped-compressor-parser", spi = false)
public class MultiMemberCompressorParser extends CompressorParser {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(MultiMemberCompressorParser.class);

    public MultiMemberCompressorParser() {
    }

    public MultiMemberCompressorParser(JsonConfig config) {
        super(config);
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        if (!isGzipMember(stream)) {
            super.parse(stream, handler, metadata, context);
            return;
        }

        CompressorParserOptions options = context.get(CompressorParserOptions.class);
        EmbeddedDocumentExtractor contextExtractor = context.get(EmbeddedDocumentExtractor.class);
        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);

        // Tika reads the first member, which has the name and the date of the content
        context.set(CompressorParserOptions.class, _ -> false);
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {

            @Override
            public boolean shouldParseEmbedded(Metadata entry, ParseContext context) {
                return extractor.shouldParseEmbedded(entry, context);
            }

            @Override
            public void parseEmbedded(TikaInputStream firstMember, ContentHandler handler, Metadata entry, ParseContext context,
                    boolean outputHtml) throws SAXException, IOException {
                // the content can be a container, parsed with the same context
                context.set(CompressorParserOptions.class, options);
                context.set(EmbeddedDocumentExtractor.class, contextExtractor);
                try (TikaInputStream content = TikaInputStream.get(new MembersInputStream(firstMember, stream, getPath(metadata, context)))) {
                    extractor.parseEmbedded(content, handler, entry, context, outputHtml);
                }
            }
        });
        try {
            super.parse(stream, handler, metadata, context);
        } finally {
            context.set(CompressorParserOptions.class, options);
            context.set(EmbeddedDocumentExtractor.class, contextExtractor);
        }
    }

    private static boolean isGzipMember(TikaInputStream stream) throws IOException {
        byte[] signature = new byte[2];
        return GzipCompressorInputStream.matches(signature, stream.peek(signature));
    }

    private static String getPath(Metadata metadata, ParseContext context) {
        ItemInfo itemInfo = context.get(ItemInfo.class);
        return itemInfo != null ? itemInfo.getPath() : metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
    }

    /**
     * The content of the first member, read by Tika, followed by the ones of the
     * next members of the file. An error in the first member is thrown. After it,
     * the content ends at the first data that is not a member, or at the point where
     * a member can not be read, so what was read before is not lost.
     */
    private static class MembersInputStream extends InputStream {

        private final InputStream firstMember;
        private final TikaInputStream file;
        private final String path;
        private boolean firstEnded;
        private boolean ended;
        private GzipCompressorInputStream member;

        private MembersInputStream(InputStream firstMember, TikaInputStream file, String path) {
            this.firstMember = firstMember;
            this.file = file;
            this.path = path;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (!firstEnded) {
                int read = firstMember.read(buffer, offset, length);
                if (read != -1) {
                    return read;
                }
                firstEnded = true;
            }
            while (!ended) {
                long start = 0;
                try {
                    // the previous member leaves the file at the byte after its end
                    if (member == null) {
                        if (!isGzipMember(file)) {
                            ended = true;
                            break;
                        }
                        member = new GzipCompressorInputStream(file);
                    }
                    start = member.getBytesRead();
                    int read = member.read(buffer, offset, length);
                    if (read != -1) {
                        return read;
                    }
                    member = null;
                } catch (IOException e) {
                    ended = true;
                    LOGGER.warn("Error reading a gzip member after the first one of {}\t{}", path, e.toString());
                    // bytes put in the buffer before the error
                    int read = member != null ? (int) (member.getBytesRead() - start) : 0;
                    if (read > 0) {
                        return read;
                    }
                }
            }
            return -1;
        }

        @Override
        public int read() throws IOException {
            byte[] buffer = new byte[1];
            return read(buffer, 0, 1) == -1 ? -1 : buffer[0] & 0xFF;
        }

        @Override
        public void close() {
            // the file is not closed, as Tika protects it while it is parsed
            IOUtil.closeQuietly(member);
        }
    }

}
