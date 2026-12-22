package iped.viewers.components;

import java.awt.Component;
import java.awt.ComponentOrientation;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.font.FontRenderContext;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;

import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicHTML;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.Position;
import javax.swing.text.View;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLDocument;

import iped.localization.LocalizedProperties;
import iped.viewers.ATextViewer;
import iped.viewers.util.LuceneSimpleHTMLEncoder;

/** Render text lines without changing their offsets or clipboard contents. */
public final class BidiLineRenderer extends DefaultTableCellRenderer {
    private static final long serialVersionUID = 1L;
    private static final Pattern MARKUP = Pattern.compile("<[^>]+>|&[a-zA-Z0-9#]+;");

    private final HitSnippetRenderer metadataRenderer = new HitSnippetRenderer();
    private final IntPredicate metadataRow;

    public BidiLineRenderer(IntPredicate metadataRow) {
        this.metadataRow = metadataRow;
    }

    @Override
    public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
        String html = value == null ? "" : value.toString();
        if (metadataRow.test(row) && html.startsWith("<html><pre>") && html.endsWith("</pre></html>")) {
            String line = html.substring("<html><pre>".length(), html.length() - "</pre></html>".length()).stripTrailing();
            return metadataRenderer.getTableCellRendererComponent(table, formatMetadata(line), selected, focus, row, column);
        }
        setComponentOrientation(isRtl(html) ? ComponentOrientation.RIGHT_TO_LEFT : ComponentOrientation.LEFT_TO_RIGHT);
        setHorizontalAlignment(RIGHT);
        return super.getTableCellRendererComponent(table, html, selected, focus, row, column);
    }

    static String formatMetadata(String html) {
        // StandardParser separates name and value with ": ". Colons inside names
        // (e.g. dc:title), times and URLs are part of the original text.
        int separator = html.indexOf(": ");
        if (separator < 0) {
            return html;
        }
        String key = html.substring(0, separator).stripLeading();
        String plain = key.replace(ATextViewer.HIGHLIGHT_START_TAG, "").replace(ATextViewer.HIGHLIGHT_END_TAG, "");
        String field = plain.contains("&") ? LuceneSimpleHTMLEncoder.htmlDecode(plain) : plain;
        String label = LocalizedProperties.getLocalizedField(field);
        if (!label.equals(field)) {
            // A hit on part of the original key has no equivalent character offsets in the translation.
            boolean highlighted = plain.length() != key.length();
            key = LuceneSimpleHTMLEncoder.htmlEncode(label);
            if (highlighted) {
                key = ATextViewer.HIGHLIGHT_START_TAG + key + ATextViewer.HIGHLIGHT_END_TAG;
            }
        }
        return "\u200f\u2068" + key + "\u2069: \u2068" + html.substring(separator + 2) + "\u2069";
    }

    public static void installForHits(JTable table) {
        table.getColumnModel().getColumn(1).setCellRenderer(new HitSnippetRenderer());
    }

    public static Rectangle getFirstHitBounds(JTable table, int row) throws BadLocationException {
        Rectangle cell = table.getCellRect(row, 0, false);
        Component renderer = table.prepareRenderer(table.getCellRenderer(row, 0), row, 0);
        renderer.setSize(cell.width, cell.height);
        Rectangle bounds = null;
        if (renderer instanceof HitSnippetRenderer snippet) {
            FontRenderContext context = table.getFontMetrics(renderer.getFont()).getFontRenderContext();
            Graphics graphics = table.getGraphics();
            if (graphics != null) {
                try {
                    if (graphics instanceof Graphics2D g) {
                        context = g.getFontRenderContext();
                    }
                } finally {
                    graphics.dispose();
                }
            }
            bounds = snippet.getFirstHitBounds(context);
        } else if (renderer instanceof JLabel label) {
            View view = (View) label.getClientProperty(BasicHTML.propertyKey);
            if (view != null && view.getDocument() instanceof HTMLDocument document) {
                Insets insets = label.getInsets();
                Rectangle available = new Rectangle(insets.left, insets.top,
                        cell.width - insets.left - insets.right, cell.height - insets.top - insets.bottom);
                Rectangle icon = new Rectangle();
                Rectangle text = new Rectangle();
                SwingUtilities.layoutCompoundLabel(label, label.getFontMetrics(label.getFont()), label.getText(),
                        label.getIcon(), label.getVerticalAlignment(), label.getHorizontalAlignment(),
                        label.getVerticalTextPosition(), label.getHorizontalTextPosition(), available, icon, text,
                        label.getIconTextGap());
                view.setSize(text.width, text.height);
                for (int offset = 0; offset < document.getLength();) {
                    Element element = document.getCharacterElement(offset);
                    AttributeSet font = (AttributeSet) element.getAttributes().getAttribute(HTML.Tag.FONT);
                    if (font != null && "yellow".equals(font.getAttribute(HTML.Attribute.BGCOLOR))) {
                        int end = Math.min(element.getEndOffset(), document.getLength());
                        for (int i = offset; i < end; i++) {
                            Rectangle character = view.modelToView(i, Position.Bias.Forward, i + 1,
                                    Position.Bias.Backward, text).getBounds();
                            bounds = bounds == null ? character : bounds.union(character);
                        }
                        break;
                    }
                    offset = element.getEndOffset();
                }
            }
        }
        if (bounds != null) {
            bounds.translate(cell.x, cell.y);
            bounds.y = cell.y;
            bounds.height = cell.height;
        }
        return bounds;
    }

    static boolean isRtl(String html) {
        String text = MARKUP.matcher(html).replaceAll("");
        return !new java.text.Bidi(text, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight();
    }
}
