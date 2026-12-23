package iped.app.ui.viewers;

import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;

import javax.swing.JEditorPane;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.text.html.HTMLDocument;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItem;
import iped.io.IStreamSource;
import iped.utils.UiUtil;
import iped.viewers.api.AbstractViewer;

/**
 * Use Swing's bidi text layout for the built-in help. JavaFX WebView can draw
 * Arabic letters in isolation and in reverse order even on a dir="rtl" page.
 */
public final class RtlHelpViewer extends AbstractViewer {
    public static final String CONTENT_TYPE = "application/x-iped-rtl-help";
    private static final Logger LOGGER = LoggerFactory.getLogger(RtlHelpViewer.class);
    private static final Pattern CODE_TAG = Pattern.compile("<code\\b[^>]*>");
    private final JEditorPane page = new JEditorPane("text/html", "") {
        private static final long serialVersionUID = 1L;

        @Override
        public void copy() {
            String selection = getSelectedText();
            if (selection != null) {
                // Do not paste layout controls from the examples into the query parser.
                String query = plainQuery(selection);
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(query), null);
            }
        }
    };

    static String plainQuery(String selection) {
        return selection.replaceAll("[\u2066-\u2069]", "");
    }

    static String forSwing(String html) {
        // Swing HTML ignores bdi/bdo and inserts spaces for unknown tags. Use balanced
        // directional isolates so the field stays on the right and ranges read left to right.
        String examples = CODE_TAG.matcher(html).replaceAll(match ->
                match.group() + (match.group().contains("class=\"field\"") ? "\u2067" : "\u2066"));
        return examples.replace("</code>", "\u2069</code>")
                .replace("<bdi>", "\u2068").replace("<bdi dir=\"rtl\">", "\u2067")
                .replace("<bdi dir=\"ltr\">", "\u2066").replace("</bdi>", "\u2069")
                .replace("<bdo dir=\"ltr\">", "\u2066").replace("</bdo>", "\u2069");
    }

    public RtlHelpViewer() {
        super(new GridLayout());
        page.setEditable(false);
        page.addHyperlinkListener(event -> {
            if (event.getEventType() == javax.swing.event.HyperlinkEvent.EventType.ACTIVATED && event.getURL() != null) {
                try {
                    java.awt.Desktop.getDesktop().browse(event.getURL().toURI());
                } catch (IOException | java.net.URISyntaxException | RuntimeException e) {
                    LOGGER.warn("Could not open the search documentation", e);
                }
            }
        });
        page.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true);
        page.setFont(UIManager.getFont("Label.font"));
        page.setBackground(UIManager.getColor("Viewer.background"));
        page.setForeground(UIManager.getColor("Viewer.foreground"));
        getPanel().add(new JScrollPane(page));
        UiUtil.applyOrientation(getPanel());
    }

    @Override
    public String getName() {
        return CONTENT_TYPE;
    }

    @Override
    public boolean isSupportedType(String contentType) {
        return CONTENT_TYPE.equals(contentType);
    }

    @Override
    public void loadFile(IStreamSource content, Set<String> terms) {
        // A MIME type supplied by an indexed item is not enough to open it as a trusted help page.
        if (!(content instanceof IItem item) || !Boolean.TRUE.equals(item.getTempAttribute(CONTENT_TYPE))) {
            SwingUtilities.invokeLater(() -> {
                if (page.getDocument().getLength() > 0) {
                    page.setText("");
                }
            });
            return;
        }
        try (InputStream input = content.getSeekableInputStream()) {
            String html = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            SwingUtilities.invokeLater(() -> {
                HTMLDocument document = (HTMLDocument) page.getEditorKit().createDefaultDocument();
                document.getStyleSheet().addRule("body, p, h1, h2, li { text-align: right; }");
                document.getStyleSheet().addRule("body { margin: 12px; } ol { margin-right: 24px; }");
                page.setDocument(document);
                page.setText(forSwing(html));
                page.setCaretPosition(0);
            });
        } catch (IOException e) {
            LOGGER.warn("Could not read the search help", e);
        }
    }

    @Override
    public void init() {
    }

    @Override
    public void dispose() {
    }

    @Override
    public int getHitsSupported() {
        return -1;
    }

    @Override
    public void scrollToNextHit(boolean forward) {
    }
}
