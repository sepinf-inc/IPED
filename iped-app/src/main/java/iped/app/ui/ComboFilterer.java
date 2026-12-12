package iped.app.ui;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import javax.swing.JComboBox;

import org.apache.lucene.search.Query;

import iped.engine.search.MultiSearchResult;
import iped.engine.search.QueryBuilder;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.search.IMultiSearchResult;
import iped.viewers.api.AbstractFilter;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IMutableFilter;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.IQueryFilterer;
import iped.viewers.api.IResultSetFilter;
import iped.viewers.api.IResultSetFilterer;
import iped.viewers.api.io.StateCodec;

public class ComboFilterer implements IQueryFilterer, IResultSetFilterer {
    public static void registerStateLoadListener(StateCodec<IFilterer> codec) {
        codec.addLoadListener((owner, state, ctx) -> {
            ComboFilterer filterer = (ComboFilterer) owner;
            List<IFilter> filters = ctx.ownerFilters();
            if (!filters.isEmpty() && filters.get(0) instanceof SavedQueryFilter) {
                SavedQueryFilter saved = (SavedQueryFilter) filters.get(0);
                filterer.fm.ensureSavedFilter(saved.toString(), saved.getFilterExpression());
            }
            filterer.comboFilter.setSelectedItem(filters.isEmpty() ? App.FILTER_NO_FILTER : filters.get(0).toString());
        });
    }

    public class SavedQueryFilter extends AbstractFilter implements IQueryFilter {
        private final String filterName;
        private final String filterExpression;
        private Query query;
        private Object queryCase;

        public SavedQueryFilter(String filterName, String filterExpression) {
            this.filterName = filterName;
            this.filterExpression = filterExpression;
        }

        public String getFilterExpression() {
            return filterExpression;
        }

        @Override
        public synchronized Query getQuery() {
            Object appCase = App.get().appCase;
            if (query == null || queryCase != appCase) {
                query = null;
                queryCase = appCase;
                try {
                    query = new QueryBuilder(App.get().appCase).getQuery(filterExpression);
                } catch (ParseException | QueryNodeException e) {
                    e.printStackTrace();
                }
            }
            return query;
        }

        @Override
        public String toString() {
            return filterName;
        }
    }

    private JComboBox<String> comboFilter;
    FilterManager fm;
    private Object currentCase;
    private String currentFilterName;
    private String currentFilterExpression;
    private CheckedFilter checkedFilter = new CheckedFilter();
    private ChatsSelMessagesFilter chatsFilter = new ChatsSelMessagesFilter();
    private List<IFilter> currentFilters = Collections.emptyList();

    public ComboFilterer(FilterManager fm, JComboBox<String> comboFilter) {
        this.comboFilter = comboFilter;
        this.fm = fm;
    }

    @Override
    public synchronized List<IFilter> getDefinedFilters() {
        Object appCase = App.get().appCase;
        String filterName = comboFilter.getSelectedIndex() == -1 ? null : (String) comboFilter.getSelectedItem();
        boolean savedQuery = filterName != null && !App.FILTER_NO_FILTER.equals(filterName)
                && !App.FILTER_CHECKED.equals(filterName)
                && !App.FILTER_CHATS_CHECKED_MESSAGES.equals(filterName);
        String filterExpression = savedQuery ? fm.getFilterExpression(filterName) : null;
        if (currentCase == appCase && Objects.equals(currentFilterName, filterName)
                && Objects.equals(currentFilterExpression, filterExpression)) {
            return currentFilters;
        }
        if (currentCase != appCase) {
            checkedFilter = new CheckedFilter();
            chatsFilter = new ChatsSelMessagesFilter();
        }
        currentCase = appCase;
        currentFilterName = filterName;
        currentFilterExpression = filterExpression;
        if (savedQuery) {
            currentFilters = Collections.singletonList(new SavedQueryFilter(filterName, filterExpression));
        } else if (App.FILTER_CHECKED.equals(filterName)) {
            currentFilters = Collections.singletonList(checkedFilter);
        } else if (App.FILTER_CHATS_CHECKED_MESSAGES.equals(filterName)) {
            currentFilters = Collections.singletonList(chatsFilter);
        } else {
            currentFilters = Collections.emptyList();
        }
        return currentFilters;
    }

    public class CheckedFilter extends AbstractFilter implements IResultSetFilter, IMutableFilter {
        @Override
        public IMultiSearchResult filterResult(IMultiSearchResult src)
                throws ParseException, QueryNodeException, IOException {
            return (MultiSearchResult) App.get().appCase.getMultiBookmarks().filterChecked(src);
        }

        public String toString() {
            return App.FILTER_CHECKED;
        }
    }

    public class ChatsSelMessagesFilter extends AbstractFilter implements IResultSetFilter, IMutableFilter {
        @Override
        public IMultiSearchResult filterResult(IMultiSearchResult src)
                throws ParseException, QueryNodeException, IOException {
            return (MultiSearchResult) App.get().appCase.getMultiBookmarks().filterChatsWithSelectedMessages(src);
        }

        public String toString() {
            return App.FILTER_CHATS_CHECKED_MESSAGES;
        }
    }

    @Override
    public IFilter getFilter() {
        if (comboFilter.getSelectedIndex() != -1 && (App.FILTER_CHECKED.equals(comboFilter.getSelectedItem())
                || App.FILTER_CHATS_CHECKED_MESSAGES.equals(comboFilter.getSelectedItem()))) {
            return getDefinedFilters().get(0);
        }
        return null;
    }

    @Override
    public boolean hasFiltersApplied() {
        return comboFilter.getSelectedIndex() != -1;
    }

    @Override
    public Query getQuery() {
        List<IFilter> filters = getDefinedFilters();
        return filters.isEmpty() || !(filters.get(0) instanceof SavedQueryFilter)
                ? null
                : ((SavedQueryFilter) filters.get(0)).getQuery();
    }

    @Override
    public boolean hasFilters() {
        return comboFilter.getSelectedIndex() != -1 && !App.FILTER_NO_FILTER.equals(comboFilter.getSelectedItem());
    }

    @Override
    public void clearFilter() {
        App.get().appletListener.clearAllFilters = true;
        App.get().filterComboBox.setSelectedIndex(0);
        App.get().appletListener.clearAllFilters = false;
    }
}
