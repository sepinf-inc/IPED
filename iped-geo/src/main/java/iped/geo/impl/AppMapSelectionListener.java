package iped.geo.impl;

import java.util.Arrays;

import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;

import iped.data.IItemId;
import iped.geo.MapSelectionListener;
import iped.geo.kml.GetResultsKMLWorker;

public class AppMapSelectionListener implements MapSelectionListener {
    AppMapPanel mapaPanel;

    public AppMapSelectionListener(AppMapPanel mapaPanel) {
        this.mapaPanel = mapaPanel;
    }

    @Override
    public void OnSelect(String[] mids) {
        for (int i = 0; i < mids.length; i++)
            // normalize items with multiple locations
            mids[i] = GetResultsKMLWorker.getBaseGID(mids[i]);

        Arrays.sort(mids);

        Runnable selectRows = () -> {
            JTable table = mapaPanel.getResultsProvider().getResultsTable();
            ListSelectionModel selection = table.getSelectionModel();
            boolean previousMapUpdateState = MapViewer.desabilitaTemp;
            MapViewer.desabilitaTemp = true;
            selection.setValueIsAdjusting(true);
            try {
                for (int i = 0; i < mapaPanel.getResultsProvider().getResults().getLength(); i++) {
                    IItemId item = mapaPanel.getResultsProvider().getResults().getItem(i);
                    String gid = "marker_" + item.getSourceId() + "_" + item.getId(); //$NON-NLS-1$ //$NON-NLS-2$

                    if (Arrays.binarySearch(mids, gid) >= 0) {
                        int row = table.convertRowIndexToView(i);
                        if (row >= 0) {
                            table.addRowSelectionInterval(row, row);
                        }
                    }
                }
            } finally {
                selection.setValueIsAdjusting(false);
                MapViewer.desabilitaTemp = previousMapUpdateState;
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            selectRows.run();
        } else {
            SwingUtilities.invokeLater(selectRows);
        }
    }

}
