package iped.viewers.util;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.tika.detect.EncodingResult;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.charsetdetector.StandardHtmlEncodingDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;

import javafx.scene.web.WebEngine;

/**
 * Loads HTML from evidence into a WebView with a Content Security Policy that
 * blocks all network access of that document, without changing the HTML.
 * <p>
 * WebKitNetworkGuard blocks network access of all WebViews, except for the
 * URLs allowed for the map, and it can't know which WebView made a request. So
 * the items viewers also get this policy, which doesn't allow those URLs.
 * <p>
 * A meta tag is the only way to set the policy of a local document. It is put
 * in an empty document (the shell), loaded first, and the HTML is then written
 * into that same document, which keeps its policy. The policy doesn't apply to
 * navigation of the whole page, still handled by WebKitNetworkGuard only.
 */
public class WebViewContentLoader {

    private static final Logger LOGGER = LoggerFactory.getLogger(WebViewContentLoader.class);

    /**
     * Only inline content. No scheme used to reach the network is listed, so they
     * are blocked for all kinds of resources. File URLs are not allowed either: on
     * Windows a file URL with a host (file://host/share/...) is a network share,
     * which JavaFX accesses before loading it, possibly sending the credentials of
     * the user. A policy can't allow local files only, local resources must be
     * written as data URIs, see {@link #toDataUri(File, String)}.
     */
    public static final String CONTENT_SECURITY_POLICY = "default-src 'unsafe-inline' 'unsafe-eval' data: blob:; form-action 'none'";

    private static final Pattern MIME_TYPE = Pattern.compile("[\\w.+-]+/[\\w.+-]+");

    // no doctype, the one of the written HTML (or its absence) defines the rendering mode
    private static final String SHELL_HTML = "<html><head><meta http-equiv=\"Content-Security-Policy\" content=\""
            + CONTENT_SECURITY_POLICY + "\"></head><body></body></html>";

    /** default of WebKit for documents not declaring their encoding */
    private static final Charset DEFAULT_CHARSET = Charset.forName("windows-1252");

    private static final int CHUNK_SIZE = 1 << 16;

    private static final int XML_DECLARATION_MAX_SIZE = 1024;

    private static final Pattern XML_ENCODING = Pattern.compile("encoding\\s*=\\s*[\"']([^\"']+)[\"']");

    /**
     * The HTMLDocument interface of the JDK (module jdk.xml.dom) is used by
     * reflection. Its package, org.w3c.dom.html, is also in xercesImpl, a dependency
     * of tika-parser-xml-module, so the Eclipse compiler refuses any reference to it
     * ("The package is accessible from more than one module").
     * <p>
     * TODO Tika does not depend on xercesImpl since version 3.0: use the interface
     * directly when that jar leaves the class path.
     */
    private static final Class<?> HTML_DOCUMENT;
    private static final Method OPEN, WRITE, CLOSE;
    static {
        try {
            HTML_DOCUMENT = Class.forName("org.w3c.dom.html.HTMLDocument");
            OPEN = HTML_DOCUMENT.getMethod("open");
            WRITE = HTML_DOCUMENT.getMethod("write", String.class);
            CLOSE = HTML_DOCUMENT.getMethod("close");
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static File shellFile;

    /**
     * @return the empty document carrying the policy, to be loaded before
     *         {@link #open(WebEngine, File)} is called.
     */
    public static synchronized File getShellFile() throws IOException {
        if (shellFile == null || !shellFile.exists()) {
            File file = File.createTempFile("iped-viewer-", ".html");
            file.deleteOnExit();
            Files.write(file.toPath(), SHELL_HTML.getBytes(StandardCharsets.US_ASCII));
            shellFile = file;
        }
        return shellFile;
    }

    /**
     * @param mimeType
     *            type of the file, detected from its content if null or invalid.
     * @return a data URI with the content of a local file, to be referenced by the
     *         HTML (e.g. an inline image of an email), as file URLs are blocked. An
     *         empty string if the file can't be read.
     */
    public static String toDataUri(File file, String mimeType) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file.toPath());
            if (mimeType != null) {
                mimeType = mimeType.split(";", 2)[0].trim();
            }
            if (mimeType == null || !MIME_TYPE.matcher(mimeType).matches()) {
                mimeType = URLConnection.guessContentTypeFromStream(new ByteArrayInputStream(bytes));
            }
        } catch (IOException e) {
            LOGGER.warn("Error reading local resource of html " + file, e);
            return "";
        }
        if (mimeType == null) {
            mimeType = "application/octet-stream";
        }
        return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    /** @return if the shell document is the one loaded at this location. */
    public static synchronized boolean isShell(String location) {
        return shellFile != null && location != null && location.endsWith(shellFile.getName());
    }

    /**
     * Starts replacing the content of the shell document, already loaded, by this
     * HTML file. Must be called in the JavaFX thread.
     *
     * @return the writer of the content, to be closed by the caller.
     */
    public static ContentWriter open(WebEngine webEngine, File html) throws IOException {
        return open(webEngine, new ChunkReader(html));
    }

    /**
     * Same as {@link #open(WebEngine, File)}, for HTML kept in memory. Prefer it for
     * content just written to a temporary file: on Windows the antivirus may take
     * seconds to scan a new file when it is opened.
     */
    public static ContentWriter open(WebEngine webEngine, byte[] html) throws IOException {
        return open(webEngine, new ChunkReader(html));
    }

    /** Same as {@link #open(WebEngine, File)}, for HTML already decoded. */
    public static ContentWriter open(WebEngine webEngine, String html) throws IOException {
        return open(webEngine, new ChunkReader(html));
    }

    private static ContentWriter open(WebEngine webEngine, ChunkReader reader) throws IOException {
        Document doc = webEngine.getDocument();
        if (!HTML_DOCUMENT.isInstance(doc) || !isShell(webEngine.getLocation())) {
            reader.close();
            throw new IOException("Document with the content security policy not loaded");
        }
        try {
            call(OPEN, doc);
        } catch (IOException | RuntimeException e) {
            reader.close();
            throw e;
        }
        return new ContentWriter(doc, reader);
    }

    /**
     * Writes the HTML into the document in chunks, so the caller can release the
     * JavaFX thread between them: the WebView renders what was already written and
     * stays responsive while a large HTML is loaded. All methods must be called in
     * the JavaFX thread.
     */
    public static class ContentWriter implements Closeable {

        private final Document doc;
        private final ChunkReader reader;
        private final WebViewFontFallback.PageFonts fonts = new WebViewFontFallback.PageFonts();
        private boolean closed;

        private ContentWriter(Document doc, ChunkReader reader) {
            this.doc = doc;
            this.reader = reader;
        }

        /**
         * Writes the next chunk of the HTML.
         *
         * @return false if there is nothing more to write.
         */
        public boolean writeNext() throws IOException {
            if (closed) {
                return false;
            }
            String chunk = reader.next();
            if (chunk == null) {
                return false;
            }
            // before WebView looks for the glyphs of the chunk
            fonts.add(chunk);
            call(WRITE, doc, chunk);
            return true;
        }

        /** Ends the document, also when not all the content was written. */
        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            try {
                call(CLOSE, doc);
            } finally {
                reader.close();
            }
        }
    }

    /** Decodes the HTML in chunks that never split a surrogate pair. */
    static class ChunkReader implements Closeable {

        private final Reader reader;
        private final char[] buf;
        // 1 if a high surrogate was left from the previous chunk
        private int start = 0;
        private boolean first = true;

        ChunkReader(File html) throws IOException {
            this(html, CHUNK_SIZE);
        }

        ChunkReader(File html, int chunkSize) throws IOException {
            Charset charset = detectCharset(html);
            reader = new InputStreamReader(new BufferedInputStream(Files.newInputStream(html.toPath())), charset);
            buf = new char[chunkSize];
        }

        ChunkReader(byte[] html) throws IOException {
            this(html, CHUNK_SIZE);
        }

        ChunkReader(byte[] html, int chunkSize) throws IOException {
            Charset charset = detectCharset(TikaInputStream.get(html));
            reader = new InputStreamReader(new ByteArrayInputStream(html), charset);
            buf = new char[chunkSize];
        }

        ChunkReader(String html) {
            this(html, CHUNK_SIZE);
        }

        ChunkReader(String html, int chunkSize) {
            reader = new StringReader(html);
            buf = new char[chunkSize];
        }

        /** @return the next chunk, never empty, or null at the end of the file. */
        String next() throws IOException {
            int read;
            while ((read = reader.read(buf, start, buf.length - start)) != -1) {
                int len = start + read;
                int offset = 0;
                if (first && len > 0) {
                    first = false;
                    if (buf[0] == '\uFEFF') {
                        // byte order mark
                        offset = 1;
                    }
                }
                boolean splitPair = len > offset && Character.isHighSurrogate(buf[len - 1]);
                int end = splitPair ? len - 1 : len;
                String chunk = end > offset ? new String(buf, offset, end - offset) : null;
                if (splitPair) {
                    buf[0] = buf[len - 1];
                    start = 1;
                } else {
                    start = 0;
                }
                if (chunk != null) {
                    return chunk;
                }
            }
            if (start == 1) {
                // unpaired high surrogate at the end of the file
                start = 0;
                return new String(buf, 0, 1);
            }
            return null;
        }

        @Override
        public void close() throws IOException {
            reader.close();
        }
    }

    private static void call(Method method, Document doc, Object... args) throws IOException {
        try {
            method.invoke(doc, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException) {
                throw (RuntimeException) e.getCause();
            }
            throw new IOException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IOException(e);
        }
    }

    /**
     * WebKit is not decoding the file anymore, so do it as browsers do: byte order
     * mark, then encoding declared in the first bytes (XML declaration or meta
     * tags), then the default one.
     */
    static Charset detectCharset(File html) throws IOException {
        try (TikaInputStream is = TikaInputStream.get(html.toPath())) {
            return detectCharset(is);
        }
    }

    /** @param is the stream, it is reset after the detection. */
    private static Charset detectCharset(TikaInputStream is) throws IOException {
        is.mark(XML_DECLARATION_MAX_SIZE);
        byte[] head = is.readNBytes(XML_DECLARATION_MAX_SIZE);
        is.reset();
        Charset charset = getByteOrderMarkCharset(head);
        if (charset == null) {
            charset = getXmlDeclarationCharset(head);
        }
        if (charset == null) {
            // meta tags
            List<EncodingResult> results = new StandardHtmlEncodingDetector().detect(is, new Metadata(),
                    new ParseContext());
            charset = results.isEmpty() ? null : results.get(0).getCharset();
        }
        return charset != null ? charset : DEFAULT_CHARSET;
    }

    /**
     * @return the encoding of the byte order mark, not checked by the detector of
     *         Tika since version 4, or null if there is none.
     */
    private static Charset getByteOrderMarkCharset(byte[] head) {
        if (startsWith(head, 0xEF, 0xBB, 0xBF)) {
            return StandardCharsets.UTF_8;
        } else if (startsWith(head, 0xFE, 0xFF)) {
            return StandardCharsets.UTF_16BE;
        } else if (startsWith(head, 0xFF, 0xFE)) {
            return StandardCharsets.UTF_16LE;
        }
        return null;
    }

    /**
     * Encoding of a XML declaration at the beginning of the file, usual in XHTML,
     * which browsers use also for HTML but the detector of Tika ignores. It follows
     * the HTML standard (prescan of the byte stream to determine its encoding).
     *
     * @return null if there is a byte order mark, which has priority, or no XML
     *         declaration with a known encoding.
     */
    static Charset getXmlDeclarationCharset(byte[] head) {
        // UTF-16 with no byte order mark
        if (startsWith(head, '<', 0, '?', 0, 'x', 0)) {
            return StandardCharsets.UTF_16LE;
        }
        if (startsWith(head, 0, '<', 0, '?', 0, 'x')) {
            return StandardCharsets.UTF_16BE;
        }
        // a byte order mark does not start with these bytes
        if (!startsWith(head, '<', '?', 'x', 'm', 'l')) {
            return null;
        }
        String declaration = new String(head, StandardCharsets.ISO_8859_1);
        int end = declaration.indexOf('>');
        if (end == -1) {
            return null;
        }
        Matcher matcher = XML_ENCODING.matcher(declaration.substring(0, end));
        if (!matcher.find()) {
            return null;
        }
        try {
            Charset charset = Charset.forName(matcher.group(1).trim());
            // the declaration was read as single bytes, so the file is not UTF-16
            return charset.name().startsWith("UTF-16") ? StandardCharsets.UTF_8 : charset;

        } catch (IllegalArgumentException e) {
            // unknown or invalid name
            return null;
        }
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

}
