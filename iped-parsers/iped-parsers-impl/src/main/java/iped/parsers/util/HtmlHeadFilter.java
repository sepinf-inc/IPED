package iped.parsers.util;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.JsoupFilter;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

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
 * It also moves the scripts of the head to the start of the body, because Tika
 * only writes the text of the body.
 */
public class HtmlHeadFilter implements JsoupFilter {

    private static final long serialVersionUID = 1L;

    public static final HtmlHeadFilter INSTANCE = new HtmlHeadFilter();

    private static final String TITLE = "title";
    private static final String HEAD_ELEMENTS = TITLE + ", meta";
    private static final String SCRIPT = "script";

    // elements with their own title element, which is not the one of the page
    private static final String FOREIGN_CONTENT = "svg, math";

    @Override
    public Document filter(Document doc, Metadata metadata, ParseContext context) {
        Element head = doc.head();
        Element body = doc.body();
        if (head == null || body == null) {
            return doc;
        }
        body.insertChildren(0, head.select(SCRIPT));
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

}
