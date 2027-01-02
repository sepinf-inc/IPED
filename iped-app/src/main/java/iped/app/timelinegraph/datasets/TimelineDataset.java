package iped.app.timelinegraph.datasets;

import java.util.List;

import iped.data.IItemId;

public interface TimelineDataset {
    public List<IItemId> getItems(int item, int seriesId);

    /**
     * Returns the indexes, in ascending order, of the series that have some event in
     * the given period. Usually they are a few of the thousands of series.
     */
    public int[] getSeriesWithEvents(int item);

}
