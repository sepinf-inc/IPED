package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeFalse;

import java.awt.GraphicsEnvironment;

import javax.swing.JTable;
import javax.swing.SwingUtilities;

import org.junit.Test;

import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.utils.Messages;

public class TableCellRendererTest {

    @Test
    public void localizesOnlyBooleanCellsAfterReorderingColumns() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            String[] testFields = { "", "", BasicProps.DELETED, BasicProps.PATH, ExtraProperties.COMMUNICATION_IS_EDITED.getName() };
            String[] values = { "", "", "true", "false", "false | true | unknown" };
            ResultTableModel model = new ResultTableModel() {
                @Override public int getRowCount() { return 1; }
                @Override public int getColumnCount() { return testFields.length; }
                @Override public String getColumnName(int col) { return testFields[col]; }
                @Override public String getColumnFieldName(int col) { return testFields[col]; }
                @Override public Object getValueAt(int row, int col) { return values[col]; }
            };
            JTable table = new JTable(model);
            table.moveColumn(2, 3);
            TableCellRenderer renderer = new TableCellRenderer();
            String yes = Messages.getString("Boolean.True");
            String no = Messages.getString("Boolean.False");
            table.prepareRenderer(renderer, 0, 3);
            assertEquals(yes, renderer.getText());
            assertEquals("true", table.getValueAt(0, 3));
            table.prepareRenderer(renderer, 0, 2);
            assertEquals("false", renderer.getText());
            table.prepareRenderer(renderer, 0, 4);
            assertEquals(no + " | " + yes + " | unknown", renderer.getText());
            values[4] = "true | false ...";
            table.prepareRenderer(renderer, 0, 4);
            assertEquals(yes + " | " + no + " ...", renderer.getText());
        });
    }
}
