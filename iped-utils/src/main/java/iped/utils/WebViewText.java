package iped.utils;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.geom.PathIterator;
import java.text.Bidi;

/**
 * JavaFX WebKit draws Arabic glyphs without contextual shaping on some platforms.
 * For short application labels, draw the outline shaped by the JDK text layout engine
 * in the current theme color. Keep the logical text in the DOM for selection and copy.
 * Only use this for short UI labels and header fields, never for document bodies.
 */
public final class WebViewText {
    private static final Font FONT = new Font(Font.DIALOG, Font.PLAIN, 64);
    private static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);
    private static final int[] COORDINATES = { 2, 2, 4, 6, 0 };

    private WebViewText() {
    }

    public static String label(String label) {
        return UiUtil.isRightToLeft() ? render(label, SimpleHTMLEncoder.htmlEncode(label)) : label;
    }

    public static String render(String display, String encodedText) {
        if (display.length() > 128 || !Bidi.requiresBidi(display.toCharArray(), 0, display.length())) {
            return encodedText;
        }

        TextLayout layout = new TextLayout(display, FONT, CONTEXT);
        int width = (int) Math.ceil(layout.getAdvance());
        int height = (int) Math.ceil(layout.getAscent() + layout.getDescent());
        StringBuilder html = new StringBuilder();
        html.append("<span style=\"display:inline-block;position:relative;vertical-align:middle;max-width:100%\">");
        html.append("<svg aria-hidden=\"true\" style=\"display:block;max-width:100%;width:")
                .append(width / (float) FONT.getSize()).append("em\" viewBox=\"0 -")
                .append((int) Math.ceil(layout.getAscent())).append(' ').append(width).append(' ').append(height)
                .append("\"><path fill=\"currentColor\" d=\"");
        appendPath(html, layout.getOutline(null));
        return html.append("\"/></svg><span data-iped-display=\"").append(SimpleHTMLEncoder.htmlEncode(display))
                .append("\" style=\"position:absolute;inset:0;opacity:0;overflow:hidden;white-space:nowrap\">")
                .append(encodedText).append("</span></span>").toString();
    }

    /** Convert a match in the copyable text to the shaped SVG's visual coordinates. */
    public static String highlightPath(String display, String text, int start, int end) {
        if (display == null || display.length() > 128 || text.isEmpty()) {
            return "";
        }
        // formatFileName inserts directional controls around the stem and extension.
        int from = -1, to = -1;
        for (int i = 0, j = 0; i < text.length(); i++, j++) {
            while (j < display.length() && display.charAt(j) != text.charAt(i)
                    && Character.getType(display.charAt(j)) == Character.FORMAT) {
                j++;
            }
            if (j >= display.length() || display.charAt(j) != text.charAt(i)) {
                return "";
            }
            if (i == start) {
                from = j;
            }
            if (i + 1 == end) {
                to = j + 1;
            }
        }
        if (from < 0 || to <= from) {
            return "";
        }
        StringBuilder path = new StringBuilder();
        appendPath(path, new TextLayout(display, FONT, CONTEXT).getLogicalHighlightShape(from, to));
        return path.toString();
    }

    private static void appendPath(StringBuilder html, java.awt.Shape shape) {
        float[] points = new float[6];
        PathIterator path = shape.getPathIterator(null);
        while (!path.isDone()) {
            int type = path.currentSegment(points);
            html.append("MLQCZ".charAt(type));
            for (int i = 0; i < COORDINATES[type]; i++) {
                html.append(Math.round(points[i])).append(' ');
            }
            path.next();
        }
    }
}
