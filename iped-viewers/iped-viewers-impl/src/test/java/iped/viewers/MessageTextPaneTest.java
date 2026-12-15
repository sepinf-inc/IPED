package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.awt.ComponentOrientation;
import java.awt.font.TextAttribute;

import javax.swing.SwingUtilities;
import javax.swing.text.StyleConstants;

import org.junit.Test;

public class MessageTextPaneTest {
    @Test
    public void paragraphsKeepTheirOwnDirectionWithoutChangingCopiedText() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            MessageTextPane pane = new MessageTextPane();
            pane.applyComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
            String message = "مشروع النيل 6\n\nNo action required.\n06/11/2026 13:32:10";
            pane.setMessage(message);
            var doc = pane.getStyledDocument();
            assertNull(doc.getProperty(TextAttribute.RUN_DIRECTION));
            var first = doc.getParagraphElement(0).getAttributes();
            var last = doc.getParagraphElement(message.length() - 1).getAttributes();
            assertEquals(StyleConstants.ALIGN_RIGHT, StyleConstants.getAlignment(first));
            assertEquals(TextAttribute.RUN_DIRECTION_RTL, first.getAttribute(TextAttribute.RUN_DIRECTION));
            assertEquals(StyleConstants.ALIGN_LEFT, StyleConstants.getAlignment(last));
            assertEquals(TextAttribute.RUN_DIRECTION_LTR, last.getAttribute(TextAttribute.RUN_DIRECTION));
            pane.selectAll();
            assertEquals(message, pane.getSelectedText());
        });
    }
}
