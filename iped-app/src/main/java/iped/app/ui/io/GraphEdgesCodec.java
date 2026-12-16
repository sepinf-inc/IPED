package iped.app.ui.io;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.graph.FilterSelectedEdges;
import iped.data.IItemId;
import iped.engine.data.ItemId;
import iped.viewers.api.IFilter;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class GraphEdgesCodec implements StateCodec<IFilter> {
    @Override
    public String typeId() {
        return "graph.edges";
    }

    @Override
    public JsonObject save(IFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("title", filter.toString());
        JsonArray ids = new JsonArray();
        for (IItemId itemId : FilterSelectedEdges.getFilterItemIds(filter)) {
            JsonObject value = new JsonObject();
            value.addProperty("sourceId", itemId.getSourceId());
            value.addProperty("itemId", itemId.getId());
            ids.add(value);
        }
        state.add("items", ids);
        return state;
    }

    @Override
    public IFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        Set<IItemId> ids = new HashSet<>();
        for (JsonElement value : state.getAsJsonArray("items")) {
            JsonObject item = value.getAsJsonObject();
            ids.add(new ItemId(integer(item, "sourceId"), integer(item, "itemId")));
        }
        return new SavedItemSetFilter(string(state, "title"), ids);
    }
}
