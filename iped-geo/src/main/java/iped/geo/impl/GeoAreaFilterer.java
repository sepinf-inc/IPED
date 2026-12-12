package iped.geo.impl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import org.apache.lucene.search.Query;

import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.IQueryFilterer;
import iped.viewers.api.io.StateCodec;

public final class GeoAreaFilterer implements IQueryFilterer {
    public static void registerStateLoadListener(StateCodec<IFilterer> codec) {
        codec.addLoadListener((owner, state, ctx) -> {
            owner.clearFilter();
            for (IFilter filter : ctx.ownerFilters())
                ((GeoAreaFilterer) owner).restoreFilter((IQueryFilter) filter);
        });
    }

    ArrayList<IQueryFilter> filters = new ArrayList<IQueryFilter>();
    private Runnable changeListener;
    private Consumer<IQueryFilter> restorationListener;

    public void setChangeListener(Runnable changeListener) {
        this.changeListener = changeListener;
    }

    public void setRestorationListener(Consumer<IQueryFilter> restorationListener) {
        this.restorationListener = restorationListener;
    }

    @Override
    public List<IFilter> getDefinedFilters() {
        return filters.isEmpty() ? Collections.emptyList() : new ArrayList<IFilter>(filters);
    }

    @Override
    public boolean hasFilters() {
        return filters.size() > 0;
    }

    @Override
    public boolean hasFiltersApplied() {
        return hasFilters();
    }

    @Override
    public String toString() {
        return "Map area filterer";
    }

    @Override
    public void clearFilter() {
        if (!filters.isEmpty()) {
            filters.clear();
            notifyChange();
        }
    }

    @Override
    public Query getQuery() {
        if (filters.isEmpty()) {
            return null;
        }
        if (filters.size() == 1) {
            return filters.get(0).getQuery();
        }
        org.apache.lucene.search.BooleanQuery.Builder builder = new org.apache.lucene.search.BooleanQuery.Builder();
        for (IQueryFilter filter : filters) {
            builder.add(filter.getQuery(), org.apache.lucene.search.BooleanClause.Occur.SHOULD);
        }
        return builder.build();
    }

    public void addFilter(IQueryFilter filter) {
        filters.clear();// just one filter at a time, so clear the previous one
        filters.add(filter);
        notifyChange();
    }

    public void restoreFilter(IQueryFilter filter) {
        addFilter(filter);
        if (restorationListener != null) {
            restorationListener.accept(filter);
        }
    }

    private void notifyChange() {
        if (changeListener != null) {
            changeListener.run();
        }
    }
}
