package iped.viewers;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.geom.PathIterator;
import java.text.Bidi;

import iped.utils.SimpleHTMLEncoder;
import iped.utils.UiUtil;

/**
 * JavaFX WebKit draws Arabic glyphs without contextual shaping on some platforms.
 * For short application labels, draw the outline shaped by the JDK text layout engine
 * in the current theme color. Keep the logical text in the DOM for selection and copy.
 * Only use this for short UI labels and header fields, never for document bodies.
 */
final class HtmlLabel {
    private static final Font FONT = new Font(Font.DIALOG, Font.PLAIN, 64);
    private static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);
    private static final int[] COORDINATES = { 2, 2, 4, 6, 0 };

    private HtmlLabel() {
    }

    static String date(String date) {
        return UiUtil.isRightToLeft() ? "<bdi dir=\"ltr\">" + date + "</bdi>" : date;
    }

    static String headerValue(String value) {
        return UiUtil.isRightToLeft() ? "<bdi dir=\"auto\">" + render(value) + "</bdi>" : SimpleHTMLEncoder.htmlEncode(value);
    }

    static String render(String label) {
        return UiUtil.isRightToLeft() ? render(label, SimpleHTMLEncoder.htmlEncode(label)) : label;
    }

    static String render(String display, String encodedText) {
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
        float[] points = new float[6];
        PathIterator path = layout.getOutline(null).getPathIterator(null);
        while (!path.isDone()) {
            int type = path.currentSegment(points);
            html.append("MLQCZ".charAt(type));
            for (int i = 0; i < COORDINATES[type]; i++) {
                html.append(Math.round(points[i])).append(' ');
            }
            path.next();
        }
        return html.append("\"/></svg><span style=\"position:absolute;inset:0;opacity:0;overflow:hidden;white-space:nowrap\">")
                .append(encodedText).append("</span></span>").toString();
    }
}
