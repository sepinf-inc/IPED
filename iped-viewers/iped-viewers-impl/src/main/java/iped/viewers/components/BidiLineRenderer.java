package iped.viewers.components;

import java.awt.Component;
import java.awt.ComponentOrientation;
import java.util.regex.Pattern;

import javax.swing.BorderFactory;
import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;

/** Render the text and hit snippets without changing their offsets or clipboard contents. */
public final class BidiLineRenderer extends DefaultTableCellRenderer {
    private static final long serialVersionUID = 1L;
    private static final Pattern MARKUP = Pattern.compile("<[^>]+>|&[a-zA-Z0-9#]+;");

    @Override
    public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
        String html = value == null ? "" : value.toString();
        boolean rtl = isRtl(html);
        boolean hits = html.startsWith(HitsTableModel.htmlStartTag) && html.endsWith(HitsTableModel.htmlEndTag);
        if (hits) {
            // Keep the no-wrap behavior without the 4000px paragraph used by the LTR renderer.
            html = "<html><nobr>" + html.substring(HitsTableModel.htmlStartTag.length(),
                    html.length() - HitsTableModel.htmlEndTag.length()) + "</nobr></html>";
        }
        setComponentOrientation(rtl ? ComponentOrientation.RIGHT_TO_LEFT : ComponentOrientation.LEFT_TO_RIGHT);
        setHorizontalAlignment(rtl || hits ? RIGHT : LEFT);
        super.getTableCellRendererComponent(table, html, selected, focus, row, column);
        if (!hits && rtl) {
            // The text column is 4096px wide. Anchor short lines to the first screenful,
            // allowing the user to scroll the rest of long lines as usual.
            int width = Math.max(table.getVisibleRect().width, getPreferredSize().width);
            int padding = table.getColumnModel().getColumn(column).getWidth() - width;
            if (padding > 0) {
                setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(0, 0, 0, padding), getBorder()));
            }
        }
        return this;
    }

    public static void installForHits(JTable table) {
        BidiLineRenderer renderer = new BidiLineRenderer();
        table.getColumnModel().getColumn(1).setCellRenderer(renderer);
        renderer.updateHitHeight(table);
        table.addPropertyChangeListener("font", e -> renderer.updateHitHeight(table));
    }

    private void updateHitHeight(JTable table) {
        // Allow for the HTML line, renderer insets and row spacing without measuring individual hits.
        getTableCellRendererComponent(table, HitsTableModel.htmlStartTag + "Ag عربي" + HitsTableModel.htmlEndTag,
                false, false, 0, 1);
        int height = getPreferredSize().height + table.getRowMargin() + 2;
        if (height > table.getRowHeight()) {
            table.setRowHeight(height);
        }
    }

    static boolean isRtl(String html) {
        String text = MARKUP.matcher(html).replaceAll("");
        return !new java.text.Bidi(text, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight();
    }
}
