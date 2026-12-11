package iped.app.ui.io;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.ui.TableHeaderFilterManager;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class TableHeaderFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "table-header";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        TableHeaderFilterManager header = (TableHeaderFilterManager) owner;
        JsonObject fields = new JsonObject();
        for (Map.Entry<String, IFilter> entry : header.getDefinedFiltersByField().entrySet()) {
            fields.addProperty(entry.getKey(), ctx.filterId(entry.getValue()));
        }
        state.add("fields", fields);
        JsonObject selectedValues = new JsonObject();
        for (Map.Entry<String, Set<String>> entry : header.getSelectedValueNames().entrySet()) {
            JsonArray names = new JsonArray();
            for (String name : entry.getValue()) names.add(name);
            selectedValues.add(entry.getKey(), names);
        }
        state.add("selectedValues", selectedValues);
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        return owner;
    }
}
