package iped.app.ui.io;

import java.io.IOException;
import java.util.List;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class SearchFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "search";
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
        App.get().queryComboBox.setSelectedItem(filters.isEmpty() ? "" : filters.get(0).toString());
        return owner;
    }
}
