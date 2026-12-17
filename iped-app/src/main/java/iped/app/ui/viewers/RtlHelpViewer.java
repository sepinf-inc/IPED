package iped.app.ui.viewers;

import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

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
    private final JEditorPane page = new JEditorPane("text/html", "") {
        private static final long serialVersionUID = 1L;

        @Override
        public void copy() {
            String selection = getSelectedText();
            if (selection != null) {
                // Do not paste layout controls from the examples into the query parser.
                String query = selection.replace("\u2066", "").replace("\u2068", "").replace("\u2069", "");
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(query), null);
            }
        }
    };

    public RtlHelpViewer() {
        super(new GridLayout());
        page.setEditable(false);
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
                // Swing HTML 3.2 has no bdi element. Isolate examples from the surrounding prose.
                page.setText(html.replace("<bdi>", "\u2068").replace("</bdi>", "\u2069")
                        .replace("<code>", "<code>\u2066").replace("</code>", "\u2069</code>"));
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
