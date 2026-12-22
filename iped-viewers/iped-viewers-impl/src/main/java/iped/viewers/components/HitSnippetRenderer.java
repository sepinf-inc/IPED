package iped.viewers.components;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.Rectangle2D;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;

import iped.viewers.ATextViewer;
import iped.viewers.util.LuceneSimpleHTMLEncoder;

/** Draw RTL hit snippets as a single line, independent of Swing HTML paragraph metrics. */
final class HitSnippetRenderer extends DefaultTableCellRenderer {
    private static final long serialVersionUID = 1L;

    private record Hit(int start, int end) {
    }

    private final List<Hit> hits = new ArrayList<>();
    private String text;

    @Override
    public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
        super.getTableCellRendererComponent(table, "", selected, focus, row, column);
        hits.clear();
        String html = value == null ? "" : value.toString();
        if (html.startsWith(HitsTableModel.htmlStartTag) && html.endsWith(HitsTableModel.htmlEndTag)) {
            html = html.substring(HitsTableModel.htmlStartTag.length(), html.length() - HitsTableModel.htmlEndTag.length());
        }
        // Recognize only the tags inserted by the highlighter, before decoding escaped evidence.
        StringBuilder line = new StringBuilder();
        int from = 0;
        int start;
        while ((start = html.indexOf(ATextViewer.HIGHLIGHT_START_TAG, from)) >= 0) {
            int content = start + ATextViewer.HIGHLIGHT_START_TAG.length();
            int end = html.indexOf(ATextViewer.HIGHLIGHT_END_TAG, content);
            if (end < 0) {
                break;
            }
            line.append(LuceneSimpleHTMLEncoder.htmlDecode(html.substring(from, start)));
            int offset = line.length();
            line.append(LuceneSimpleHTMLEncoder.htmlDecode(html.substring(content, end)));
            if (line.length() > offset) {
                hits.add(new Hit(offset, line.length()));
            }
            from = end + ATextViewer.HIGHLIGHT_END_TAG.length();
        }
        line.append(LuceneSimpleHTMLEncoder.htmlDecode(html.substring(from)));
        text = line.toString().replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
        getAccessibleContext().setAccessibleName(text);
        return this;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        if (text == null || text.isEmpty()) {
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            TextLayout layout = createLayout(g.getFontRenderContext());
            Rectangle2D bounds = layout.getBounds();
            double x = layoutX(layout);
            double baseline = getHeight() / 2.0 - bounds.getCenterY();
            g.translate(Math.floor(x), baseline);
            g.setColor(Color.YELLOW);
            for (Hit hit : hits) {
                g.fill(layout.getLogicalHighlightShape(hit.start(), hit.end()));
            }
            layout.draw(g, 0, 0);
        } finally {
            g.dispose();
        }
    }

    Rectangle getFirstHitBounds(FontRenderContext context) {
        if (text == null || text.isEmpty() || hits.isEmpty()) {
            return null;
        }
        TextLayout layout = createLayout(context);
        Hit hit = hits.get(0);
        Rectangle2D bounds = layout.getLogicalHighlightShape(hit.start(), hit.end()).getBounds2D();
        int left = (int) Math.floor(layoutX(layout)) + (int) Math.floor(bounds.getMinX());
        int right = (int) Math.ceil(Math.floor(layoutX(layout)) + bounds.getMaxX());
        return new Rectangle(left, 0, right - left, getHeight());
    }

    private TextLayout createLayout(FontRenderContext context) {
        AttributedString line = new AttributedString(text);
        line.addAttribute(TextAttribute.FONT, getFont());
        line.addAttribute(TextAttribute.FOREGROUND, getForeground());
        for (Hit hit : hits) {
            line.addAttribute(TextAttribute.FOREGROUND, Color.BLACK, hit.start(), hit.end());
        }
        return new TextLayout(line.getIterator(), context);
    }

    private double layoutX(TextLayout layout) {
        Rectangle2D bounds = layout.getBounds();
        double x = getWidth() - getInsets().right - Math.max(layout.getAdvance(), bounds.getMaxX());
        if (x < 0 && !hits.isEmpty()) {
            Hit first = hits.get(0);
            double matchX = layout.getLogicalHighlightShape(first.start(), first.end()).getBounds2D().getMinX();
            if (x + matchX < getInsets().left) {
                x = Math.min(getInsets().left, getWidth() / 2.0 - matchX);
            }
        }
        return x;
    }
}
