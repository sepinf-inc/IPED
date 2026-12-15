package iped.viewers;

import java.awt.font.TextAttribute;
import java.text.Bidi;

import javax.swing.JTextPane;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;

/** Direction is a paragraph attribute, never a character inserted into the message. */
final class MessageTextPane extends JTextPane {
    private static final long serialVersionUID = 1L;

    MessageTextPane() {
        setEditable(false);
    }

    void setMessage(String message) {
        // TextLayoutStrategy reads the document-wide direction even when a
        // paragraph has its own bidi attributes. Let each line resolve its base.
        getDocument().putProperty(TextAttribute.RUN_DIRECTION, null);
        setText(message);
        var document = getStyledDocument();
        int start = 0;
        while (start < message.length()) {
            int end = message.indexOf('\n', start);
            if (end < 0) {
                end = message.length();
            }
            if (end > start) {
                String line = message.substring(start, end);
                boolean ltr = new Bidi(line, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight();
                SimpleAttributeSet style = new SimpleAttributeSet();
                style.addAttribute(TextAttribute.RUN_DIRECTION, ltr ? TextAttribute.RUN_DIRECTION_LTR : TextAttribute.RUN_DIRECTION_RTL);
                StyleConstants.setAlignment(style, ltr ? StyleConstants.ALIGN_LEFT : StyleConstants.ALIGN_RIGHT);
                document.setParagraphAttributes(start, end - start, style, false);
            }
            start = end + 1;
        }
        setCaretPosition(0);
    }
}
