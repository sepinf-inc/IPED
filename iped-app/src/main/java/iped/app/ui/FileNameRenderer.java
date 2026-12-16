package iped.app.ui;

import iped.utils.UiUtil;
import iped.viewers.components.HitsTableModel;

/** Display formatting only. Keep the item name and the text copied from the model unchanged. */
final class FileNameRenderer {
    private FileNameRenderer() {
    }

    static String forLtr(String text) {
        if (text == null) {
            return text;
        }
        if (text.startsWith(HitsTableModel.htmlStartTag) && text.endsWith(HitsTableModel.htmlEndTag)) {
            String content = text.substring(HitsTableModel.htmlStartTag.length(), text.length() - HitsTableModel.htmlEndTag.length());
            return HitsTableModel.htmlStartTag + UiUtil.formatFileName(content, true) + HitsTableModel.htmlEndTag;
        }
        return UiUtil.formatFileName(text, true);
    }

    static String forRtl(String text) {
        if (text == null) {
            return null;
        }
        // The fixed-width paragraph used for hit snippets would put the name at the far left of a 4000px cell.
        if (text.startsWith(HitsTableModel.htmlStartTag) && text.endsWith(HitsTableModel.htmlEndTag)) {
            String content = text.substring(HitsTableModel.htmlStartTag.length(), text.length() - HitsTableModel.htmlEndTag.length());
            return "<html><nobr>" + UiUtil.formatFileName(content, false) + "</nobr></html>";
        }
        return UiUtil.formatFileName(text, false);
    }
}
