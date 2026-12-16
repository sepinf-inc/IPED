package iped.app.ui.filters;

import java.util.ArrayList;
import java.util.List;

import iped.app.ui.App;
import iped.app.ui.SimilarFacesFilterActions;
import iped.data.IItem;
import iped.data.IItemId;
import iped.engine.search.SimilarFacesSearch;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IResultSetFilterer;
import iped.viewers.api.io.StateCodec;

public class SimilarFacesSearchFilterer implements IResultSetFilterer {
    public static void registerStateLoadListener(StateCodec<IFilterer> codec) {
        codec.addLoadListener((owner, state, ctx) -> {
            SimilarFacesSearchFilterer filterer = (SimilarFacesSearchFilterer) owner;
            filterer.clearFilter();
            if (!ctx.ownerFilters().isEmpty()) {
                SimilarFacesSearchFilter filter = (SimilarFacesSearchFilter) ctx.ownerFilters().get(0);
                SimilarFacesSearch.setMinScore(filter.getQuantityValue());
                SimilarFacesSearch.setMode(filter.getSavedMode());
                SimilarFacesSearch.setSelectedIdxs(filter.getSavedSelectedIdxs());
                filterer.app.similarFacesRefItem = filter.getItemRef();
                filterer.restore(filter);
                filterer.app.similarFacesFilterPanel.setCurrentItem(filter.getItemRef(), filter.getItemRefId() == null);
            }
        });
    }
    private final App app;
    private SimilarFacesSearchFilter filter;
    private IItem itemRef;

    public SimilarFacesSearchFilterer(App app) {
        this.app = app;
    }

    @Override
    public List getDefinedFilters() {
        ArrayList<IFilter> result = new ArrayList<IFilter>();
        if (app.similarFacesRefItem != null) {
            result.add(filter);
        }
        return result;
    }

    public void setItem(IItemId itemId, IItem item) {
        itemRef = item;
        filter = new SimilarFacesSearchFilter(itemId, itemRef);
    }

    public void restore(SimilarFacesSearchFilter restored) {
        itemRef = restored.getItemRef();
        filter = restored;
    }

    @Override
    public IFilter getFilter() {
        return itemRef != null ? filter : null;
    }

    @Override
    public boolean hasFilters() {
        return itemRef != null;
    }

    @Override
    public boolean hasFiltersApplied() {
        return itemRef != null;
    }

    @Override
    public void clearFilter() {
        itemRef = null;
        SimilarFacesFilterActions.clear(false);
    }
}
