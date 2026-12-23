package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.ComponentOrientation;

import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;

import org.junit.Test;

public class RtlQueryDocumentTest {
    @Test
    public void showsMinimumOnLeftWithoutChangingQueryText() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTextField field = new JTextField();
            field.setDocument(new RtlQueryDocument());
            field.setComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
            field.setSize(600, 32);
            for (String name : new String[] { "عرض\\ الصورة", "size" }) {
                check(field, name + ":[1 TO 5000]", "1", "TO", "5000");
                check(field, name + ":[5000 TO 1]", "5000", "TO", "1");
                check(field, name + ":[١ TO ٥٠٠٠]", "١", "TO", "٥٠٠٠");
                check(field, name + ":[-60 TO 20]", "-60", "TO", "20");
                check(field, name + ":[* TO 10]", "*", "TO", "10");
                check(field, name + ":[2 TO *]", "2", "TO", "*");
            }
            check(field, "تاريخ\\ التعديل:[2015-01-31T00\\:00\\:00Z TO 2015-03-31T12\\:59\\:59Z]",
                    "2015", "01", "31T00", "00", "00Z", "TO", "2015", "03", "31T12", "59", "59Z");
        });
    }

    private static void check(JTextField field, String query, String... tokens) {
        field.setText(query);
        assertEquals(query, field.getText());
        try {
            double previous = Double.NEGATIVE_INFINITY;
            int offset = query.indexOf(':') + 1;
            for (String token : tokens) {
                int start = query.indexOf(token, offset);
                assertTrue(query, start >= offset);
                double x = field.modelToView2D(start).getX();
                assertTrue(query + " at " + token, previous < x);
                previous = x;
                offset = start + token.length();
            }
            double colon = field.modelToView2D(query.indexOf(':')).getX();
            double key = field.modelToView2D(1).getX();
            assertTrue(query, previous < colon && colon < key);
        } catch (BadLocationException e) {
            throw new AssertionError(e);
        }
    }
}
