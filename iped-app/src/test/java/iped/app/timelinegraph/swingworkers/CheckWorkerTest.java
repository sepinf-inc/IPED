package iped.app.timelinegraph.swingworkers;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Proxy;
import java.util.Date;

import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;

import org.junit.Test;

import iped.viewers.api.IMultiSearchResultProvider;

public class CheckWorkerTest {

    private final JTable table = new JTable(new DefaultTableModel(new Object[][] { { 1, true }, { 2, false } }, new Object[] { "item", "checked" }));

    private final IMultiSearchResultProvider provider = (IMultiSearchResultProvider) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[] { IMultiSearchResultProvider.class }, (proxy, method, args) -> method.getName().equals("getResultsTable") ? table : null);

    @Test
    public void itemsAlreadyCheckedStayChecked() {
        CheckWorker worker = new CheckWorker(null, provider, new Date(0), new Date(1), false);
        for (int times = 0; times < 2; times++) {
            for (int row = 0; row < table.getRowCount(); row++) {
                worker.processResultsItem(table, row);
                assertEquals(true, table.getValueAt(row, 1));
            }
        }
    }
}
