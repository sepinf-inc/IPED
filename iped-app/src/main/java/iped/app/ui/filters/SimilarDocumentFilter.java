package iped.app.ui.filters;

import iped.viewers.api.AbstractFilter;

import org.apache.lucene.search.Query;

import iped.app.ui.App;
import iped.app.ui.Messages;
import iped.data.IItem;
import iped.data.IItemId;
import iped.engine.search.SimilarDocumentSearch;
import iped.viewers.api.IItemRef;
import iped.viewers.api.IQuantifiableFilter;
import iped.viewers.api.IQueryFilter;

public class SimilarDocumentFilter extends AbstractFilter implements IQueryFilter, IItemRef, IQuantifiableFilter {
    private IItem itemRef;
    private IItemId itemRefId;
    private int filterPercent;
    public Query query;

    public SimilarDocumentFilter(IItemId itemId, IItem item, int percent) {
        this.itemRef = item;
        this.itemRefId = itemId;
        this.filterPercent = percent;
    }

    @Override
    public IItem getItemRef() {
        return itemRef;
    }

    @Override
    public IItemId getItemRefId() {
        return itemRefId;
    }

    @Override
    public Query getQuery() {
        if (query == null) {
            query = new SimilarDocumentSearch().getQueryForSimilarDocs(itemRefId, filterPercent, App.get().appCase);
        }
        return query;
    }

    public IItem getItem() {
        return itemRef;
    }

    public void setItemRef(IItem item) {
        this.itemRef = item;
    }

    public void setItemRef(IItemId itemId) {
        this.itemRefId = itemId;
    }

    public int getPercent() {
        return filterPercent;
    }

    public void setPercent(int percent) {
        this.filterPercent = percent;
    }

    @Override
    public String toString() {
        return Messages.get("FilterValue.SimilarDocument") + " (" + Integer.toString(filterPercent) + "%): "
                + itemRef.getName();
    }

    @Override
    public int getQuantityValue() {
        return filterPercent;
    }

    @Override
    public void setQuantityValue(int value) {
        filterPercent = value;
        query = null;
    }
}
