package iped.utils;

import java.util.List;

/** RTL display parts in logical order, with container separators already mirrored. */
public record RtlPath(List<String> parts) {
    public RtlPath {
        parts = List.copyOf(parts);
    }

    public String swingText() {
        // Force Swing bidi layout even for entirely ASCII paths. Isolate every name and
        // separator so embedded punctuation and the literal << keep their direction.
        StringBuilder text = new StringBuilder("\u061C");
        for (String part : parts) {
            text.append('\u2068').append(UiUtil.formatFileName(part, false)).append('\u2069');
        }
        return text.toString();
    }

    public String html() {
        StringBuilder html = new StringBuilder("<span dir=\"rtl\" style=\"display:block;white-space:pre-wrap\">");
        for (String part : parts) {
            html.append("<span dir=\"").append(part.equals("<<") ? "ltr" : "auto")
                    .append("\" style=\"display:inline-block;max-width:100%\">")
                    .append(WebViewText.render(UiUtil.formatFileName(part, false), SimpleHTMLEncoder.htmlEncode(part)))
                    .append("</span>");
        }
        return html.append("</span>").toString();
    }
}
