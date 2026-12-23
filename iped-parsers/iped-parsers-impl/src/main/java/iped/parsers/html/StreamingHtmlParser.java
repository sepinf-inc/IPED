package iped.parsers.html;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.apache.commons.io.input.CloseShieldInputStream;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.detect.EncodingResult;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.DefaultHtmlMapper;
import org.apache.tika.parser.html.HtmlMapper;
import org.apache.tika.parser.html.JSoupParser;
import org.apache.tika.sax.XHTMLContentHandler;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.parser.StreamParser;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * The HTML parser of Tika, which builds the whole document in memory before
 * reading it, except for large documents. Their DOM takes many times their
 * size, and a single HTML table of a database with 1 GB was enough to exhaust
 * the memory of the processing. Those documents are read as a stream instead:
 * the text of each element is written when the element ends, and the element is
 * then dropped. The text, the title, the metadata of the head and, if the
 * {@link HtmlMapper} does not discard them, the scripts are extracted in that
 * case.
 */
@TikaComponent(name = "iped-html-parser", spi = false)
public class StreamingHtmlParser extends JSoupParser {

    private static final long serialVersionUID = 1L;

    // elements of the head from which the parser of Tika takes metadata
    private static final Set<String> HEAD_METADATA_ELEMENTS = Set.of("meta", "base");

    private static final String SCRIPT = "script";

    // limit of the elements of the head kept to extract their metadata
    private static final int MAX_HEAD_SIZE = 1 << 20;

    private long maxDomSize = 20 << 20;

    /**
     * Size in bytes above which a document is read as a stream.
     */
    public void setMaxDomSize(long maxDomSize) {
        this.maxDomSize = maxDomSize;
    }

    public long getMaxDomSize() {
        return maxDomSize;
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        if (getLength(stream, metadata) > maxDomSize) {
            parseAsStream(stream, handler, metadata, context);
        } else {
            super.parse(stream, handler, metadata, context);
        }
    }

    /**
     * The length of the document, or -1 if it is not known. A stream that is not
     * backed by a file, like the one of an item of a disk image, does not know its
     * length: it is then taken from the metadata.
     */
    private static long getLength(TikaInputStream stream, Metadata metadata) throws IOException {
        if (stream.hasLength()) {
            return stream.getLength();
        }
        String length = metadata.get(HttpHeaders.CONTENT_LENGTH);
        if (length != null) {
            try {
                return Long.parseLong(length.trim());
            } catch (NumberFormatException e) {
                // unknown length
            }
        }
        return -1;
    }

    private void parseAsStream(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException {
        Charset charset = detectCharset(stream, metadata, context);
        metadata.set(HttpHeaders.CONTENT_ENCODING, charset.name());

        // the names of the elements are in upper case in the mappers of Tika
        boolean keepScripts = !context.get(HtmlMapper.class, new DefaultHtmlMapper())
                .isDiscardElement(SCRIPT.toUpperCase(Locale.ROOT));

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();
        xhtml.startElement("p");
        StringBuilder head = new StringBuilder();
        // the stream belongs to the caller, which may read it again: it must stay open
        try (Reader reader = new InputStreamReader(CloseShieldInputStream.wrap(stream), charset);
                StreamParser parser = new StreamParser(Parser.htmlParser())) {
            parser.parse(reader, "");
            for (Element element; (element = parser.selectNext("*")) != null;) {
                // the text before the element and before each of its ancestors comes first, from
                // the outermost ancestor in
                List<Element> chain = new ArrayList<>();
                for (Element e = element; e != null; e = e.parent()) {
                    chain.add(e);
                }
                for (int i = chain.size() - 1; i >= 0; i--) {
                    writeTextBefore(chain.get(i), xhtml);
                }
                // now only text is left in the element, its child elements were removed
                StringBuilder text = new StringBuilder();
                for (Node child : element.childNodes()) {
                    if (child instanceof TextNode) {
                        text.append(((TextNode) child).text()).append(' ');
                    }
                }
                if (HEAD_METADATA_ELEMENTS.contains(element.normalName()) && head.length() < MAX_HEAD_SIZE
                        && chain.stream().noneMatch(e -> "body".equals(e.normalName()))) {
                    head.append(element.outerHtml());
                }
                if ("title".equals(element.normalName())) {
                    if (metadata.get(TikaCoreProperties.TITLE) == null) {
                        metadata.set(TikaCoreProperties.TITLE, text.toString().strip());
                    }
                } else if (SCRIPT.equals(element.normalName())) {
                    if (keepScripts) {
                        writeScript(element, xhtml);
                    }
                } else {
                    write(text.toString(), xhtml);
                }
                if (element.isBlock()) {
                    xhtml.newline();
                }
                if (element.parent() != null) {
                    element.remove();
                }
            }
        } catch (RuntimeException e) {
            throw new IOException("Error reading the HTML as a stream", e);
        }
        xhtml.endElement("p");
        xhtml.endDocument();

        if (head.length() > 0) {
            // the parser of Tika reads a document with only these elements, so that the
            // metadata are the same of a document that is not read as a stream
            parseString("<html><head>" + head + "</head><body></body></html>", new DefaultHandler(), metadata, context);
        }
    }

    private Charset detectCharset(TikaInputStream stream, Metadata metadata, ParseContext context) throws IOException {
        List<EncodingResult> results = getEncodingDetector(context).detect(stream, metadata, context);
        if (results != null) {
            for (EncodingResult result : results) {
                Charset charset = result.getDecodeAs() != null ? result.getDecodeAs() : result.getCharset();
                if (charset != null) {
                    return charset;
                }
            }
        }
        return DEFAULT_CHARSET;
    }

    /**
     * Writes and removes the text nodes that precede the element in its parent.
     */
    private static void writeTextBefore(Element element, XHTMLContentHandler xhtml) throws SAXException {
        List<TextNode> before = new ArrayList<>();
        for (Node previous = element.previousSibling(); previous instanceof TextNode; previous = previous.previousSibling()) {
            before.add((TextNode) previous);
        }
        for (int i = before.size() - 1; i >= 0; i--) {
            write(before.get(i).text() + ' ', xhtml);
            before.get(i).remove();
        }
    }

    /**
     * Writes the content of a script inside its element, so that the handlers can
     * tell it from the text of the document.
     */
    private static void writeScript(Element element, XHTMLContentHandler xhtml) throws SAXException {
        xhtml.startElement(SCRIPT);
        for (Node child : element.childNodes()) {
            if (child instanceof DataNode) {
                write(((DataNode) child).getWholeData(), xhtml);
            } else if (child instanceof TextNode) {
                // the content of a script inside a drawing is text
                write(((TextNode) child).getWholeText(), xhtml);
            }
        }
        xhtml.endElement(SCRIPT);
    }

    private static void write(String text, XHTMLContentHandler xhtml) throws SAXException {
        if (!text.isBlank()) {
            xhtml.characters(text);
        }
    }

}
