package iped.app.ui.io;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.ui.MetadataPanel;
import iped.app.ui.TableHeaderFilterManager;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IResultSetFilter;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class MetadataFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "metadata";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        MetadataPanel panel = (MetadataPanel) owner;
        String property = panel.getSelectedPropertyName();
        if (property != null) state.addProperty("property", property);
        JsonArray values = new JsonArray();
        for (String value : panel.getSelectedValueNames()) values.add(value);
        state.add("values", values);
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        return owner;
    }
}
