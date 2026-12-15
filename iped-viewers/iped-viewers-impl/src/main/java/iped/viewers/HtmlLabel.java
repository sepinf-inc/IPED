package iped.viewers;

import iped.utils.SimpleHTMLEncoder;
import iped.utils.UiUtil;
import iped.utils.WebViewText;

final class HtmlLabel {
    private HtmlLabel() {
    }

    static String date(String date) {
        return UiUtil.isRightToLeft() ? "<bdi dir=\"ltr\">" + date + "</bdi>" : date;
    }

    static String headerValue(String value) {
        return UiUtil.isRightToLeft() ? "<bdi dir=\"auto\">" + render(value) + "</bdi>" : SimpleHTMLEncoder.htmlEncode(value);
    }

    static String render(String label) {
        return WebViewText.label(label);
    }
}
