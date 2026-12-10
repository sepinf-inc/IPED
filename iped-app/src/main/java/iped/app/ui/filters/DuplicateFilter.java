package iped.app.ui.filters;

import iped.viewers.api.AbstractFilter;

import java.io.IOException;

import iped.app.ui.App;
import iped.app.ui.DynamicDuplicateFilter;
import iped.app.ui.Messages;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.search.IMultiSearchResult;
import iped.viewers.api.IMutableFilter;
import iped.viewers.api.IResultSetFilter;

public class DuplicateFilter extends AbstractFilter implements IResultSetFilter, IMutableFilter {
    @Override
    public String toString() {
        return Messages.get("FilterValue.Duplicates");
    }

    @Override
    public IMultiSearchResult filterResult(IMultiSearchResult src)
            throws ParseException, QueryNodeException, IOException {
        IMultiSearchResult result = src;
        DynamicDuplicateFilter duplicateFilter = new DynamicDuplicateFilter(App.get().appCase);
        result = duplicateFilter.filter(src);
        return result;
    }
}
