package iped.app.ui.controls;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.awt.BorderLayout;
import java.util.List;

import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;

import org.junit.Test;

import iped.app.metadata.LookupOrd;
import iped.app.metadata.ValueCount;
import iped.utils.UiUtil;

public class IPEDSearchListTest {
    @Test
    public void rtlFilterKeepsRoomForTextWhenEmptyAndAfterTyping() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            IPEDSearchList<ValueCount> filter = new IPEDSearchList<>();
            filter.createGUI(List.of());
            filter.applyComponentOrientation(java.awt.ComponentOrientation.RIGHT_TO_LEFT);
            filter.setSize(160, 120);
            var field = filter.txFilter;
            for (String value : List.of("", "مستند PDF", "")) {
                field.setText(value);
                filter.doLayout();
                int content = field.getHeight() - field.getInsets().top - field.getInsets().bottom;
                assertTrue(content >= field.getFontMetrics(field.getFont()).getHeight());
            }
        });
    }

    @Test
    public void headerFiltersRenderCountsLikeTheMetadataPanel() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String[] labels = { "PDF", "123.5", "مستند", "report 12 (نهائي)", "نعم" };
            LookupOrd lookup = new LookupOrd() {
                @Override
                public String lookupOrd(int ord) {
                    return labels[ord];
                }
            };
            IPEDSearchList<ValueCount> filter = new IPEDSearchList<>();
            filter.createGUI(List.of(new ValueCount(lookup, 0, 12), new ValueCount(lookup, 1, 34),
                    new ValueCount(lookup, 2, 56), new ValueCount(lookup, 3, 78), new ValueCount(lookup, 4, 90)));
            BorderLayout layout = (BorderLayout) filter.getLayout();
            JScrollPane scroll = (JScrollPane) layout.getLayoutComponent(BorderLayout.CENTER);
            JTable table = (JTable) scroll.getViewport().getView();
            for (int row = 0; row < labels.length; row++) {
                ValueCount group = (ValueCount) table.getValueAt(row, 1);
                JLabel cell = (JLabel) table.prepareRenderer(table.getCellRenderer(row, 1), row, 1);
                assertEquals(group.getDisplayText(!UiUtil.isRightToLeft()), cell.getText());
                assertEquals(labels[row], group.getVal());
                table.setValueAt(true, row, 0);
                assertEquals(Boolean.TRUE, table.getValueAt(row, 0));
                assertSame(group, table.getValueAt(row, 1));
            }
        });
    }
}
