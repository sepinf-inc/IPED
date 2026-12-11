package iped.app.ui.filters;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.swing.JComboBox;

import org.apache.lucene.search.Query;

import iped.app.ui.App;
import iped.app.ui.BookmarksController;
import iped.engine.search.QueryBuilder;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.AbstractFilter;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.IQueryFilterer;
import iped.viewers.api.io.StateCodec;

public class SearchFilterer implements IQueryFilterer {
    public static void registerStateLoadListener(StateCodec<IFilterer> codec) {
        codec.addLoadListener((owner, state, ctx) -> {
            List<IFilter> filters = ctx.ownerFilters();
            ((SearchFilterer) owner).queryComboBox.setSelectedItem(filters.isEmpty() ? "" : filters.get(0).toString());
        });
    }

    private final App app;
    private final JComboBox<String> queryComboBox;
    private String currentSearchText = null;
    List<IFilter> currentFilters = Collections.<IFilter>emptyList();

    public SearchFilterer(App app, JComboBox<String> queryComboBox) {
        this.app = app;
        this.queryComboBox = queryComboBox;
    }

    public class SearchQueryFilter extends AbstractFilter implements IQueryFilter {
        private final String title;
        private final Query query;

        SearchQueryFilter(String title, Query query) {
            this.title = title;
            this.query = query;
        }

        @Override
        public Query getQuery() {
            return query;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    @Override
    public List<IFilter> getDefinedFilters() {
        String filterText = (String) queryComboBox.getSelectedItem();

        if (filterText == null
                || filterText.equals(BookmarksController.HISTORY_DIV)
                || filterText.equals(App.SEARCH_TOOL_TIP)) {
            currentFilters = Collections.<IFilter>emptyList();
            currentSearchText = filterText;
            return currentFilters;
        }

        if (filterText.equals(currentSearchText)) {
            return currentFilters;
        }

        currentSearchText = filterText;

        Query query;
        try {
            query = new QueryBuilder(app.appCase).getQuery(filterText);
            currentFilters = Collections.<IFilter>singletonList(new SearchQueryFilter(filterText, query));
        } catch (ParseException | QueryNodeException e) {
            e.printStackTrace();
        }

        return currentFilters;
    }

    @Override
    public boolean hasFilters() {
        if (queryComboBox.getSelectedItem() != null) {
            String searchText = queryComboBox.getSelectedItem().toString();
            if (searchText.equals(BookmarksController.HISTORY_DIV) || searchText.equals(App.SEARCH_TOOL_TIP)) {
                return false;
            }
            if ("".equals(searchText) || "*".equals(searchText) || "*:*".equals(searchText)) {
                return false;
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean hasFiltersApplied() {
        return false;
    }

    @Override
    public Query getQuery() {
        return null;
    }

    @Override
    public void clearFilter() {
        app.appletListener.setClearAllFilters(true);
        queryComboBox.setSelectedItem(""); //$NON-NLS-1$
        app.appletListener.setClearAllFilters(false);
    }
}
