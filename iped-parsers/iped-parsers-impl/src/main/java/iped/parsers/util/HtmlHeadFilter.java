package iped.parsers.util;

import java.util.Set;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.JsoupFilter;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import iped.parsers.standard.StandardParser;
import iped.properties.MediaTypes;

/**
 * Moves the title and the meta tags of an HTML document to its head when the
 * HTML parser left them in the body.
 * <p>
 * It happens when there is something before the markup, like the binary header
 * of a browser cache entry or the HTTP headers of a saved response: following
 * the HTML rules, the text opens the body and the head elements that come after
 * it belong to the body. Tika only reads the title and the meta tags of the
 * head, so they were not extracted as metadata.
 * <p>
 * It also replaces the scripts with plain text, in the body, so they are indexed:
 * Tika does not write the text of the head, and its text handlers skip the text
 * of the script elements.
 */
public class HtmlHeadFilter implements JsoupFilter {

    private static final long serialVersionUID = 1L;

    public static final HtmlHeadFilter INSTANCE = new HtmlHeadFilter();

    private static final String TITLE = "title";
    private static final String HEAD_ELEMENTS = TITLE + ", meta";

    // elements with their own title element, which is not the one of the page
    private static final String FOREIGN_CONTENT = "svg, math";

    private static final String HEAD = "head";
    private static final String SCRIPT = "script";

    private static final Set<MediaType> HTML_TYPES = Set.of(MediaType.TEXT_HTML, MediaType.application("xhtml+xml"));

    @Override
    public Document filter(Document doc, Metadata metadata, ParseContext context) {
        Element head = doc.head();
        Element body = doc.body();
        if (head == null || body == null) {
            return doc;
        }
        if (isScriptTextIncluded(metadata)) {
            replaceScripts(doc, body);
        }
        if (head.selectFirst(HEAD_ELEMENTS) != null) {
            // the head was recognized: elements in the body are left where they are
            return doc;
        }
        boolean hasTitle = false;
        for (Element element : body.select(HEAD_ELEMENTS)) {
            if (element.closest(FOREIGN_CONTENT) != null) {
                continue;
            }
            if (TITLE.equals(element.normalName())) {
                if (hasTitle) {
                    continue;
                }
                hasTitle = true;
            }
            // an element has only one parent: it is removed from the body
            head.appendChild(element);
        }
        return doc;
    }

    private static void replaceScripts(Document doc, Element body) {
        int headScripts = 0;
        for (Element script : doc.select(SCRIPT)) {
            String scriptText = getScriptText(script);
            if (scriptText.isBlank()) {
                continue;
            }
            // the new line keeps the script apart from the word before it
            Element text = new Element("pre").appendText("\n" + scriptText);
            if (script.closest(HEAD) != null) {
                script.remove();
                body.insertChildren(headScripts++, text);
            } else {
                script.replaceWith(text);
            }
        }
    }

    public static boolean isScript(Element element) {
        return SCRIPT.equals(element.normalName());
    }

    /**
     * The content of a script inside a drawing is text, not data.
     */
    public static String getScriptText(Element script) {
        String data = script.data();
        return data.isEmpty() ? script.wholeText() : data;
    }

    /**
     * The scripts of the types derived from HTML, other than XHTML, are not
     * included: they are mostly reports created by the parsers (chats, contacts,
     * tables...), whose scripts are not content of the evidence.
     */
    public static boolean isScriptTextIncluded(Metadata metadata) {
        MediaType type = MediaType.parse(metadata.get(StandardParser.INDEXER_CONTENT_TYPE));
        return type == null || HTML_TYPES.contains(type) || !MediaTypes.isInstanceOf(type, MediaType.TEXT_HTML);
    }

}
