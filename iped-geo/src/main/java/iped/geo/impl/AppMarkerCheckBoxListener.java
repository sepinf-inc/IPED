package iped.geo.impl;

import javax.swing.JTable;
import javax.swing.SwingUtilities;

import iped.geo.MarkerCheckBoxListener;
import iped.geo.kml.GetResultsKMLWorker;

public class AppMarkerCheckBoxListener implements MarkerCheckBoxListener {
    AppMapPanel mapaPanel;

    public AppMarkerCheckBoxListener(AppMapPanel mapaPanel) {
        this.mapaPanel = mapaPanel;
    }

    @Override
    public void onClicked(String mid, boolean checked) {
        onClicked(new String[] { mid }, checked);
    }

    @Override
    public void onClicked(String[] mids, boolean checked) {
        Runnable update = () -> {
            MapViewer.desabilitaTemp = true;
            JTable table = mapaPanel.getResultsProvider().getResultsTable();
            for (String markerId : mids) {
                String itemId = GetResultsKMLWorker.getBaseGID(markerId);
                int position = mapaPanel.getItemPositioninResultsTable(itemId);
                if (position != -1) {
                    mapaPanel.disableLastMidReset();
                    table.setValueAt(checked, position, table.convertColumnIndexToView(1));
                }
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            update.run();
        } else {
            SwingUtilities.invokeLater(update);
        }
    }

}
