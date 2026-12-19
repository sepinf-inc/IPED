package iped.viewers.components;

import java.awt.Component;
import java.awt.ComponentOrientation;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;

import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;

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

    static boolean isRtl(String html) {
        String text = MARKUP.matcher(html).replaceAll("");
        return !new java.text.Bidi(text, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight();
    }
}
