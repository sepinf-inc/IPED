package iped.engine.webapi;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

import javax.ws.rs.DefaultValue;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.StreamingOutput;

import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.ToTextContentHandler;
import org.xml.sax.ContentHandler;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.data.IIPEDSource;
import iped.data.IItem;
import iped.engine.config.ConfigurationManager;
import iped.engine.data.IPEDSource;
import iped.engine.task.ParsingTask;
import iped.engine.util.TikaInitializer;
import iped.parsers.standard.StandardParser;

@Api(value = "Documents")
@Path("/sources/{sourceID}/docs/{id}/text")
public class Text {

    /** Sentinel for an absent {@code maxChars} parameter: no upper limit. */
    static final long NO_MAX_CHARS = -1L;

    @ApiOperation(value = "Get document's content converted as text")
    @ApiResponses({ @ApiResponse(code = 400, message = "invalid offset or maxChars parameter"),
            @ApiResponse(code = 404, message = "source or document not found") })
    @GET
    @Produces(MediaType.TEXT_PLAIN + "; charset=UTF-8")
    public static StreamingOutput content(@PathParam("sourceID") String sourceID, @PathParam("id") int id,
            @DefaultValue("0") @ApiParam(value = "Number of leading characters (Unicode code points) of the extracted text to skip. 0 or greater; omit defaults to 0. An offset at or beyond the text length returns an empty 200 body. 400 if invalid.") @QueryParam("offset") String offsetParam,
            @ApiParam(value = "Maximum number of characters (Unicode code points) to return, 1 or greater. Omit for no limit (0 is rejected, not treated as absent). This is a text window, not an HTTP Range: status stays 200 and no Content-Range header is sent. 400 if invalid.") @QueryParam("maxChars") String maxCharsParam)
            throws Exception {

        IIPEDSource source = Sources.getSource(sourceID);

        // Read range: validated after sourceID (404) and before the document lookup
        // (404) and any extraction.
        final long offset;
        final long maxChars;
        try {
            offset = parseOffsetParam(offsetParam);
            maxChars = parseMaxCharsParam(maxCharsParam);
        } catch (IllegalArgumentException e) {
            throw badRequest(e.getMessage());
        }
        // Without a requested range, the StreamingOutputs below write directly to the
        // response, without any wrapper.
        final boolean ranged = offset != 0 || maxChars != NO_MAX_CHARS;

        final IItem item = Sources.getItem(source, id);

        // Uses the cache of extracted text instead of parsing with Tika again. It is
        // streamed with getTextReader() because the deprecated getParsedTextCache()
        // truncates the text to 10,000,000 chars. If the reader is null or empty (item
        // without cached text), the Tika fallback below is used.
        Reader reader = null;
        char[] firstChunk = null;
        int firstChunkLength = 0;
        try {
            reader = item.getTextReader();
            if (reader != null) {
                char[] buffer = new char[8192];
                firstChunkLength = reader.read(buffer);
                if (firstChunkLength <= 0) {
                    // empty cache: handled as an item without cached text
                    reader.close();
                    reader = null;
                } else {
                    firstChunk = buffer;
                }
            }
        } catch (IOException e) {
            // unreadable cache: uses the Tika fallback
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignored) {
                }
                reader = null;
            }
        }
        if (reader != null) {
            final Reader textReader = reader;
            final char[] prefix = firstChunk;
            final int prefixLength = firstChunkLength;
            return new StreamingOutput() {
                @Override
                public void write(OutputStream os) throws IOException, WebApplicationException {
                    // copies with a 8KB buffer, without loading the whole String;
                    // a reader failure here interrupts the stream (200 already sent)
                    try (Reader r = textReader) {
                        // slice by code points of the UTF-8 bytes produced; the text
                        // is still read completely, only the output is limited
                        CodePointRangeStream range = ranged ? new CodePointRangeStream(os, offset, maxChars) : null;
                        OutputStreamWriter writer = new OutputStreamWriter(range != null ? range : os,
                                StandardCharsets.UTF_8);
                        writer.write(prefix, 0, prefixLength);
                        char[] cbuf = new char[8192];
                        int len;
                        while ((len = r.read(cbuf)) != -1) {
                            writer.write(cbuf, 0, len);
                        }
                        writer.flush();
                        if (range != null) {
                            range.finish(); // writes the last code point held back
                        }
                    }
                }
            };
        }

        // Fallback: parses with Tika again if the cache is empty
        // TikaConfig must be initialized before creating the parser
        TikaInitializer.init(ConfigurationManager.get());
        final StandardParser parser = new StandardParser();
        final ParseContext context = getTikaContext(item, parser, (IPEDSource) source);
        final Metadata metadata = new Metadata();

        ParsingTask.fillMetadata(item, metadata);
        parser.setPrintMetadata(false);

        return new StreamingOutput() {
            @Override
            public void write(OutputStream arg0) throws IOException, WebApplicationException {
                // same code point filter used above, over the output of the parser;
                // the parsing itself does not change and reads the whole document
                CodePointRangeStream range = ranged ? new CodePointRangeStream(arg0, offset, maxChars) : null;
                ContentHandler handler = new ToTextContentHandler(range != null ? range : arg0, "UTF-8");
                try (TikaInputStream is = item.getTikaStream()) {
                    parser.parse(is, handler, metadata, context);
                } catch (Exception e) {
                    throw new WebApplicationException(e);
                } finally {
                    // a temp file with the whole content, created by the stream, now belongs
                    // to the item: closing the stream does not delete it
                    item.dispose();
                }
                if (range != null) {
                    range.finish(); // writes the last code point held back
                }
            }
        };
    }

    /**
     * Parses the {@code offset} query parameter: decimal digits only
     * ({@code ^[0-9]+$}), value &ge; 0. Absent (null, via
     * {@code @DefaultValue("0")}) means 0; an empty string (a bare {@code ?offset=}
     * delivers {@code ""} to Jersey, not the default), a sign, a decimal point,
     * scientific notation or a value that does not fit in a {@code long} are
     * malformed and rejected.
     *
     * @throws IllegalArgumentException
     *             with a message naming the parameter (mapped to 400 text/plain by
     *             {@link #content})
     */
    static long parseOffsetParam(String value) {
        if (value == null) {
            return 0;
        }
        return parseUnsignedLong(value, "offset", 0);
    }

    /**
     * Parses the {@code maxChars} query parameter: decimal digits only, value &ge;
     * 1. Absent (null) means no limit ({@link #NO_MAX_CHARS}); {@code 0} is
     * rejected (absence already expresses "no limit"), as is any other malformed
     * value (see {@link #parseOffsetParam(String)} for the accepted syntax).
     *
     * @throws IllegalArgumentException
     *             with a message naming the parameter (mapped to 400 text/plain by
     *             {@link #content})
     */
    static long parseMaxCharsParam(String value) {
        if (value == null) {
            return NO_MAX_CHARS;
        }
        return parseUnsignedLong(value, "maxChars", 1);
    }

    private static long parseUnsignedLong(String value, String name, long minimum) {
        String message = "invalid " + name + " value '" + value + "' (expected " + minimum
                + " or greater, digits only)";
        if (!value.matches("[0-9]+")) {
            throw new IllegalArgumentException(message);
        }
        long parsed;
        try {
            parsed = Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(message);
        }
        if (parsed < minimum) {
            throw new IllegalArgumentException(message);
        }
        return parsed;
    }

    private static WebApplicationException badRequest(String message) {
        return new WebApplicationException(
                Response.status(Response.Status.BAD_REQUEST).type(MediaType.TEXT_PLAIN).entity(message).build());
    }

    /**
     * Reads the plain text of the item in the same way as
     * {@link #content(String, int, String, String)}: getTextReader() when
     * available, falling back to the on-demand Tika parsing otherwise. Reading
     * stops as soon as capChars characters are produced, so snippet requests never
     * load huge documents in memory. Returns the raw (not whitespace-normalized)
     * text, possibly empty. A fallback parsing that produced no characters at all
     * throws to the caller, which must treat the item as having no snippet; a
     * parsing that produced characters and then threw (e.g. in the metadata
     * post-processing of StandardParser) returns what it produced, as /text does
     * with the bytes already sent to the response.
     */
    static String readPlainText(IItem item, IIPEDSource source, int capChars) throws Exception {
        StringBuilder text = new StringBuilder(Math.min(capChars, 16384));
        Reader reader = null;
        try {
            reader = item.getTextReader();
        } catch (IOException e) {
            // unreadable cache: same Tika fallback of /text
            reader = null;
        }
        if (reader != null) {
            try (Reader r = reader) {
                char[] buffer = new char[8192];
                int len;
                while (text.length() < capChars && (len = r.read(buffer)) != -1) {
                    text.append(buffer, 0, Math.min(len, capChars - text.length()));
                }
            } catch (IOException e) {
                if (text.length() != 0) {
                    // partial text is not a reliable snippet: throws, to omit it
                    throw e;
                }
                // failed before any character was read: uses the Tika fallback
            }
            if (text.length() > 0) {
                return text.toString();
            }
        }
        // Fallback: same on-demand Tika parsing of /text, aborted as soon as the
        // cap is reached (WriteLimitReachedException is the stop signal of Tika
        // itself, gracefully handled by the chain of parsers).
        // TikaConfig must be initialized before creating the parser
        TikaInitializer.init(ConfigurationManager.get());
        StandardParser parser = new StandardParser();
        ParseContext context = getTikaContext(item, parser, (IPEDSource) source);
        Metadata metadata = new Metadata();
        ParsingTask.fillMetadata(item, metadata);
        parser.setPrintMetadata(false);
        CapWriter writer = new CapWriter(text, capChars);
        try (TikaInputStream is = item.getTikaStream()) {
            ContentHandler handler = new ToTextContentHandler(writer);
            parser.parse(is, handler, metadata, context);
        } catch (Exception e) {
            // As in /text, content already produced is used even when the post-processing
            // of
            // StandardParser (MetadataUtil.normalizeMetadata) throws after the content
            // handler finished. Only a parsing that produced no characters at all is a real
            // extraction failure; reaching the cap is an expected abort
            // (writer.isCapped()).
            if (text.length() == 0 && !writer.isCapped()) {
                throw new IOException("snippet text extraction failed for item", e);
            }
        } finally {
            // a temp file with the whole content, created by the stream, now belongs to
            // the item: closing the stream does not delete it
            item.dispose();
        }
        return text.toString();
    }

    /**
     * Writer that appends to a StringBuilder and aborts the surrounding Tika
     * extraction (WriteLimitReachedException) as soon as cap characters were
     * produced, never exceeding the cap.
     */
    private static class CapWriter extends Writer {

        private final StringBuilder out;
        private final int cap;
        private boolean capped = false;

        CapWriter(StringBuilder out, int cap) {
            this.out = out;
            this.cap = cap;
        }

        boolean isCapped() {
            return capped;
        }

        @Override
        public void write(char[] cbuf, int off, int len) throws IOException {
            int room = cap - out.length();
            if (len >= room) {
                if (room > 0) {
                    out.append(cbuf, off, room);
                }
                capped = true;
                // Writer.write can only throw IOException; its cause keeps the
                // graceful stop signal of Tika (isWriteLimitReached searches the
                // chain of causes in the parsers that handle it).
                throw new IOException(new WriteLimitReachedException(cap));
            }
            out.append(cbuf, off, len);
        }

        @Override
        public void flush() throws IOException {
        }

        @Override
        public void close() throws IOException {
        }
    }

    /**
     * OutputStream filter that emits the half-open code point window
     * {@code [offset, offset + maxChars)} of the UTF-8 bytes written through it
     * ({@code maxChars < 0} means no limit).
     *
     * <p>
     * Code points are counted at UTF-8 sequence boundaries: a byte is a
     * continuation byte when {@code (b & 0xC0) == 0x80}, every other byte starts a
     * new sequence. The bytes of the sequence currently being received are held
     * back in a small buffer and only written to the underlying stream once the
     * sequence is complete, so a cut between two code points can never split a
     * multi-byte sequence, an astral code point (surrogate pair, e.g. emoji) or
     * emit invalid UTF-8. After the window ends the filter just discards the
     * remaining input until the producer finishes, without exceptions or an early
     * close. The {@code offset + maxChars} end of the window is computed with
     * saturating arithmetic.
     * </p>
     *
     * <p>
     * {@link #finish()} must be called once when the producer is done, so the final
     * held-back code point (which no following lead byte ever completes) reaches
     * the output. {@link #close()} implies {@link #finish()} and closes the
     * underlying stream.
     * </p>
     */
    static class CodePointRangeStream extends FilterOutputStream {

        private final long start;
        private final long end;
        private long seen = 0;
        private final byte[] pending = new byte[4];
        private int pendingLength = 0;
        private boolean finished = false;

        CodePointRangeStream(OutputStream out, long offset, long maxChars) {
            super(out);
            this.start = offset;
            this.end = maxChars < 0 ? Long.MAX_VALUE
                    : (offset > Long.MAX_VALUE - maxChars ? Long.MAX_VALUE : offset + maxChars);
        }

        @Override
        public void write(int b) throws IOException {
            byte[] single = new byte[] { (byte) b };
            write(single, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            for (int i = off; i < off + len; i++) {
                byte current = b[i];
                if (pendingLength > 0 && (current & 0xC0) == 0x80) {
                    // continuation byte: extends the code point held back in
                    // the pending buffer (bytes beyond the 4th of an invalid
                    // sequence are dropped defensively)
                    if (pendingLength < pending.length) {
                        pending[pendingLength++] = current;
                    }
                    continue;
                }
                // lead byte (or a stray continuation at the stream start):
                // whatever sequence was pending is now complete
                emitPending();
                pending[0] = current;
                pendingLength = 1;
            }
        }

        /** Completes the last held-back code point; call once at end of input. */
        void finish() throws IOException {
            if (finished) {
                return;
            }
            finished = true;
            emitPending();
            out.flush();
        }

        @Override
        public void flush() throws IOException {
            // never pushes an incomplete sequence down; just forwards
            out.flush();
        }

        @Override
        public void close() throws IOException {
            finish();
            out.close();
        }

        private void emitPending() throws IOException {
            if (pendingLength == 0) {
                return;
            }
            seen++;
            if (seen > start && seen <= end) {
                out.write(pending, 0, pendingLength);
            }
            pendingLength = 0;
        }
    }

    public static ParseContext getTikaContext(IItem item, Parser parser, IPEDSource source) throws Exception {
        ParsingTask expander = new ParsingTask(item, (StandardParser) parser);
        expander.init(ConfigurationManager.get());
        ParseContext context = expander.getTikaContext(source);
        expander.setExtractEmbedded(false);
        return context;
    }

}
