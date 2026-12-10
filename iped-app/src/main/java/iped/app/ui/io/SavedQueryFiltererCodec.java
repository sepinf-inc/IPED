package iped.app.ui.io;

import java.io.IOException;
import java.util.List;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.ComboFilterer;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class SavedQueryFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "saved-query";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        List<IFilter> filters = ctx.ownerFilters();
        App app = App.get();
        if (!filters.isEmpty() && filters.get(0) instanceof ComboFilterer.SavedQueryFilter) {
            ComboFilterer.SavedQueryFilter saved = (ComboFilterer.SavedQueryFilter) filters.get(0);
            app.getFilterManager().ensureSavedFilter(saved.toString(), saved.getFilterExpression());
        }
        app.filterComboBox.setSelectedItem(filters.isEmpty() ? App.FILTER_NO_FILTER : filters.get(0).toString());
        return owner;
    }
}
