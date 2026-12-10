package iped.app.ui.filters;

import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.search.Query;

import iped.data.IItem;
import iped.data.IItemId;
import iped.viewers.api.IFilter;
import iped.viewers.api.IQueryFilterer;

public class SimilarDocumentFilterer implements IQueryFilterer {
    private IItem item;
    private IItemId itemId;
    private int percent;
    private SimilarDocumentFilter filter;

    @Override
    public List<IFilter> getDefinedFilters() {
        if (filter != null) {
            ArrayList<IFilter> result = new ArrayList<>();
            result.add(filter);
            return result;
        }
        return null;
    }

    @Override
    public boolean hasFilters() {
        return filter != null;
    }

    @Override
    public boolean hasFiltersApplied() {
        return false;
    }

    @Override
    public void clearFilter() {
        filter = null;
        item = null;
        itemId = null;
    }

    @Override
    public Query getQuery() {
        if (filter != null) {
            return filter.getQuery();
        }
        if (itemId != null && item != null) {
            if (filter == null) {
                filter = new SimilarDocumentFilter(itemId, item, percent);
            }
            return filter.getQuery();
        }
        return null;
    }

    public IItem getItem() {
        return item;
    }

    public void setItem(IItemId itemId, IItem item) {
        this.item = item;
        this.itemId = itemId;
        filter = null;
    }

    public int getPercent() {
        return percent;
    }

    public void setPercent(int percent) {
        this.percent = percent;
        filter = null;
    }

    public void restore(SimilarDocumentFilter restored) {
        filter = restored;
        item = restored.getItemRef();
        itemId = restored.getItemRefId();
        percent = restored.getPercent();
    }
}
