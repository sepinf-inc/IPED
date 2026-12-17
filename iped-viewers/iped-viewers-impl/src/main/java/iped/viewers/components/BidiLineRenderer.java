package iped.viewers.components;

import java.awt.Component;
import java.awt.ComponentOrientation;
import java.util.regex.Pattern;

import javax.swing.BorderFactory;
import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;

/** Render text lines without changing their offsets or clipboard contents. */
public final class BidiLineRenderer extends DefaultTableCellRenderer {
    private static final long serialVersionUID = 1L;
    private static final Pattern MARKUP = Pattern.compile("<[^>]+>|&[a-zA-Z0-9#]+;");

    @Override
    public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
        String html = value == null ? "" : value.toString();
        boolean rtl = isRtl(html);
        setComponentOrientation(rtl ? ComponentOrientation.RIGHT_TO_LEFT : ComponentOrientation.LEFT_TO_RIGHT);
        setHorizontalAlignment(rtl ? RIGHT : LEFT);
        super.getTableCellRendererComponent(table, html, selected, focus, row, column);
        if (rtl) {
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
        table.getColumnModel().getColumn(1).setCellRenderer(new HitSnippetRenderer());
    }

    static boolean isRtl(String html) {
        String text = MARKUP.matcher(html).replaceAll("");
        return !new java.text.Bidi(text, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight();
    }
}
