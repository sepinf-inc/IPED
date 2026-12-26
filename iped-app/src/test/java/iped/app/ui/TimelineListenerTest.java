package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeFalse;

import java.awt.ComponentOrientation;
import java.awt.GraphicsEnvironment;
import java.util.List;

import javax.swing.JTable;
import javax.swing.RowSorter.SortKey;
import javax.swing.SortOrder;
import javax.swing.SwingUtilities;

import org.junit.Test;

import iped.properties.BasicProps;

public class TimelineListenerTest {

    @Test
    public void sortsByTimestampRegardlessOfHeaderLanguageAndColumnOrder() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            checkTimelineSort(ComponentOrientation.LEFT_TO_RIGHT, "TimeStamp", "TimeEvent");
            checkTimelineSort(ComponentOrientation.RIGHT_TO_LEFT, "الطابع الزمني", "الحدث الزمني");
        });
    }

    private void checkTimelineSort(ComponentOrientation orientation, String timestamp, String event) {
        String[] headers = { "", "", event, timestamp };
        String[] testFields = { "", "", BasicProps.TIME_EVENT, BasicProps.TIMESTAMP };
        ResultTableModel model = new ResultTableModel() {
            @Override public int getRowCount() { return 2; }
            @Override public int getColumnCount() { return testFields.length; }
            @Override public String getColumnName(int col) { return headers[col]; }
            @Override public String getColumnFieldName(int col) { return testFields[col]; }
            @Override public Class<?> getColumnClass(int col) { return String.class; }
            @Override public Object getValueAt(int row, int col) {
                return col == 3 ? (row == 0 ? "2026-12-22" : "2026-12-21") : "";
            }
        };
        JTable table = new JTable(model);
        table.applyComponentOrientation(orientation);
        table.moveColumn(3, 2);
        table.setAutoCreateRowSorter(true);
        SortKey key = TimelineListener.getTimelineSortKey(model);
        assertEquals(new SortKey(3, SortOrder.ASCENDING), key);
        table.getRowSorter().setSortKeys(List.of(key));
        assertEquals("2026-12-21", table.getValueAt(0, 2));
        assertEquals("2026-12-22", table.getValueAt(1, 2));
    }
}
