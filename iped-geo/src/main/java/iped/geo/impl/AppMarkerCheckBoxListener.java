package iped.geo.impl;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.swing.JTable;
import javax.swing.SwingUtilities;

import iped.geo.MarkerCheckBoxListener;
import iped.geo.kml.GetResultsKMLWorker;
import iped.viewers.bookmarks.IBookmarksController;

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
            JTable table = mapaPanel.getResultsProvider().getResultsTable();
            Set<String> itemIds = new LinkedHashSet<>();
            for (String markerId : mids) {
                itemIds.add(GetResultsKMLWorker.getBaseGID(markerId));
            }
            List<Integer> modelRows = new ArrayList<>();
            for (String itemId : itemIds) {
                int position = mapaPanel.getItemPositioninResultsTable(itemId);
                if (position != -1) {
                    modelRows.add(table.convertRowIndexToModel(position));
                }
            }
            if (modelRows.isEmpty()) {
                return;
            }

            IBookmarksController bookmarksController = IBookmarksController.get();
            boolean previousMultiSetting = bookmarksController.isMultiSetting();
            boolean previousSelectionOnSort = table.getUpdateSelectionOnSort();
            boolean previousMapUpdateFlag = MapViewer.desabilitaTemp;
            int column = table.convertColumnIndexToView(1);
            try {
                bookmarksController.setMultiSetting(true);
                table.setUpdateSelectionOnSort(false);
                MapViewer.desabilitaTemp = true;
                for (int i = 0; i < modelRows.size(); i++) {
                    if (i == modelRows.size() - 1) {
                        bookmarksController.setMultiSetting(previousMultiSetting);
                    }
                    mapaPanel.disableLastMidReset();
                    table.setValueAt(checked, table.convertRowIndexToView(modelRows.get(i)), column);
                }
            } finally {
                bookmarksController.setMultiSetting(previousMultiSetting);
                table.setUpdateSelectionOnSort(previousSelectionOnSort);
                MapViewer.desabilitaTemp = previousMapUpdateFlag;
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            update.run();
        } else {
            SwingUtilities.invokeLater(update);
        }
    }

}
