package iped.app.ui.filters;

import java.util.ArrayList;
import java.util.List;

import iped.app.ui.App;
import iped.viewers.api.IFilter;
import iped.viewers.api.IResultSetFilter;
import iped.viewers.api.IResultSetFilterer;

public class DuplicatesFilterer implements IResultSetFilterer {
    private final App app;
    private final IResultSetFilter duplicateFilter;

    public DuplicatesFilterer(App app) {
        this.app = app;
        this.duplicateFilter = new DuplicateFilter();
    }

    @Override
    public List getDefinedFilters() {
        ArrayList<IFilter> result = new ArrayList<IFilter>();
        if (app.filterDuplicates.isSelected()) {
            result.add(duplicateFilter);
        }
        return result;
    }

    @Override
    public IFilter getFilter() {
        return app.filterDuplicates.isSelected() ? duplicateFilter : null;
    }

    @Override
    public boolean hasFilters() {
        return app.filterDuplicates.isSelected();
    }

    @Override
    public boolean hasFiltersApplied() {
        return app.filterDuplicates.isSelected();
    }

    @Override
    public void clearFilter() {
        app.appletListener.setClearAllFilters(true);
        if (app.filterDuplicates.isSelected())
            app.filterDuplicates.doClick();
        app.appletListener.setClearAllFilters(false);
    }
}
