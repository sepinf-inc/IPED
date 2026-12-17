package iped.viewers.components;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.ComponentOrientation;

import javax.swing.JTable;
import javax.swing.SwingUtilities;

import org.junit.Test;

public class BidiLineRendererTest {
    @Test
    public void rtlHitRowsFitHighlightedTextAfterFontChanges() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable table = new JTable(1, 2);
            table.applyComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
            table.setRowHeight(12);
            table.setValueAt(HitsTableModel.htmlStartTag + "نتائج <font bgcolor='yellow'>البحث</font> IPED"
                    + HitsTableModel.htmlEndTag, 0, 1);
            BidiLineRenderer.installForHits(table);
            for (float size : new float[] { 12, 20 }) {
                table.setFont(table.getFont().deriveFont(size));
                for (boolean selected : new boolean[] { false, true }) {
                    table.setRowSelectionInterval(0, 0);
                    if (!selected) {
                        table.clearSelection();
                    }
                    int height = table.prepareRenderer(table.getCellRenderer(0, 1), 0, 1).getPreferredSize().height;
                    assertTrue(table.getCellRect(0, 1, false).height >= height);
                }
            }
        });
    }

    @Test
    public void firstStrongCharacterDeterminesDirectionIgnoringMarkup() {
        assertTrue(BidiLineRenderer.isRtl("<html><pre>03 <font bgcolor=\"yellow\">عقد</font> IPED</pre></html>"));
        assertFalse(BidiLineRenderer.isRtl("<html><pre>Invoice 03 عقد</pre></html>"));
        assertFalse(BidiLineRenderer.isRtl("<html><pre>2026-05-07 03:42</pre></html>"));
    }
}
