package iped.app.ui.columns;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.ComponentOrientation;

import javax.swing.JCheckBox;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;

import org.junit.Test;

public class ColumnListPanelTest {
    @Test
    public void fillsViewportInArabic() throws Exception {
        SwingUtilities.invokeAndWait(() -> checkLayout(ComponentOrientation.RIGHT_TO_LEFT, "الاسم"));
    }

    @Test
    public void fillsViewportInEnglish() throws Exception {
        SwingUtilities.invokeAndWait(() -> checkLayout(ComponentOrientation.LEFT_TO_RIGHT, "Name"));
    }

    private void checkLayout(ComponentOrientation orientation, String label) {
        ColumnListPanel list = new ColumnListPanel();
        for (int i = 0; i < 20; i++) {
            list.add(new JCheckBox(label + i));
        }
        JScrollPane scroll = new JScrollPane(list);
        scroll.applyComponentOrientation(orientation);
        var viewport = scroll.getViewport();
        for (int width : new int[] { 350, 600, 280 }) {
            scroll.setSize(width, 200);
            scroll.doLayout();
            viewport.doLayout();
            assertEquals(viewport.getWidth(), list.getWidth());
            assertEquals(0, viewport.getViewPosition().x);
            assertTrue(scroll.getVerticalScrollBar().isVisible());
            assertFalse(scroll.getHorizontalScrollBar().isVisible());
        }

        list.add(new JCheckBox(label.repeat(60)));
        scroll.doLayout();
        viewport.doLayout();
        assertTrue(scroll.getHorizontalScrollBar().isVisible());
        assertEquals(list.getPreferredSize().width, list.getWidth());

        // A filter with no matches removes all checkboxes.
        list.removeAll();
        scroll.doLayout();
        viewport.doLayout();
        assertEquals(viewport.getSize(), list.getSize());
        assertEquals(0, viewport.getViewPosition().x);
    }
}
