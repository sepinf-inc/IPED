package iped.app.ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.swing.RowSorter.SortKey;
import javax.swing.SortOrder;

import bibliothek.gui.dock.common.action.CCheckBox;
import iped.app.ui.columns.ColumnsManagerUI;
import iped.engine.search.MultiSearchResult;
import iped.engine.search.TimelineResults;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.properties.BasicProps;
import iped.search.IMultiSearchResult;
import iped.viewers.api.IFilter;
import iped.viewers.api.IResultSetFilter;
import iped.viewers.api.IResultSetFilterer;

public class TimelineListener implements IResultSetFilterer {

    private final CCheckBox timelineButton;
    private boolean timelineViewEnabled = false;
    private List<? extends SortKey> timelinePrevSortKeys;

    public TimelineListener(CCheckBox timelineButton) {
        this.timelineButton = timelineButton;
    }

    public boolean isTimelineViewEnabled() {
        return this.timelineViewEnabled;
    }

    @Override
    public void clearFilter() {
        timelineButton.setSelected(false);
    }

    public void toggleTimelineTableView() {
        timelineButton.setSelected(!timelineViewEnabled);
    }

    public void setTimelineTableView(boolean isEnabled) {
        if (timelineViewEnabled != isEnabled) {
            timelineViewEnabled = isEnabled;
            updateGUI(true);
        }
    }

    private void updateGUI(boolean updateResults) {
        if (timelineViewEnabled) {
            ColumnsManagerUI.getInstance().moveTimelineColumns(5);
        } else {
            ColumnsManagerUI.getInstance().moveTimelineColumns(14);
        }
        List<? extends SortKey> sortKeys = getNewSortKeys();
        if (updateResults) {
            // The search saves the sort keys, replaces the results and sorts the
            // new ones by the saved keys in background: give it the new keys
            // instead of sorting the old results by them in the event thread,
            // which took seconds in big cases and was wasted (#1079).
            List<? extends SortKey> savedKeys = App.get().resultSortKeys;
            App.get().appletListener.updateFileListing();
            if (sortKeys != null) {
                // the keys it saves when the table is sorted by them
                App.get().resultSortKeys = !sortKeys.isEmpty() || savedKeys == null ? sortKeys : savedKeys;
            }
        } else if (sortKeys != null) {
            ((ResultTableRowSorter) App.get().resultsTable.getRowSorter()).setSortKeysSuper(sortKeys);
        }
    }

    /**
     * Returns the sort keys of the timeline view when it is turned on, the ones it
     * replaced when it is turned off, or null to keep the current ones.
     */
    private List<? extends SortKey> getNewSortKeys() {
        SortKey timelineKey = getTimelineSortKey(App.get().resultsModel);
        if (timelineKey == null) {
            return null;
        }
        int timeStampColIdx = timelineKey.getColumn();
        List<? extends SortKey> sortKeys = App.get().resultsTable.getRowSorter().getSortKeys();
        if (timelineViewEnabled) {
            if (sortKeys == null || sortKeys.isEmpty() || sortKeys.get(0).getColumn() != timeStampColIdx) {
                timelinePrevSortKeys = sortKeys;
                return List.of(timelineKey);
            }
        } else if (timelinePrevSortKeys != null) {
            List<? extends SortKey> prevSortKeys = timelinePrevSortKeys;
            timelinePrevSortKeys = null;
            if (sortKeys != null && !sortKeys.isEmpty() && sortKeys.get(0).getColumn() == timeStampColIdx) {
                return prevSortKeys;
            }
        }
        return null;
    }

    static SortKey getTimelineSortKey(ResultTableModel model) {
        for (int i = ResultTableModel.fixedCols.length; i < model.getColumnCount(); i++) {
            if (BasicProps.TIMESTAMP.equalsIgnoreCase(model.getColumnFieldName(i))) {
                return new SortKey(i, SortOrder.ASCENDING);
            }
        }
        return null;
    }

    @Override
    public List getDefinedFilters() {
        ArrayList<IFilter> result = new ArrayList<IFilter>();
        if (isTimelineViewEnabled()) {
            result.add(getFilter());
        }
        return result;
    }

    public String toString() {
        return "Timeline view";
    }

    @Override
    public IFilter getFilter() {
        if (isTimelineViewEnabled()) {
            return new IResultSetFilter() {
                public String toString() {
                    return Messages.get("FilterValue.TimelineView");
                }

                @Override
                public IMultiSearchResult filterResult(IMultiSearchResult src) throws ParseException, QueryNodeException, IOException {
                    if (isTimelineViewEnabled()) {
                        return new TimelineResults(App.get().appCase).expandTimestamps((MultiSearchResult) src);
                    } else {
                        return src;
                    }
                }
            };
        }
        return null;
    }

    @Override
    public boolean hasFilters() {
        return isTimelineViewEnabled();
    }

    @Override
    public boolean hasFiltersApplied() {
        return false;
    }

}
