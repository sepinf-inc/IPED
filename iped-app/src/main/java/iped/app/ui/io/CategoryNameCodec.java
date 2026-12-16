package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.filters.QueryFilter;
import iped.engine.search.QueryBuilder;
import iped.viewers.api.IFilter;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class CategoryNameCodec implements StateCodec<IFilter> {
    @Override
    public String typeId() {
        return "category.name";
    }

    @Override
    public JsonObject save(IFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("name", filter.toString());
        return state;
    }

    @Override
    public IFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        try {
            String name = string(state, "name");
            String expression = "category:\"" + QueryBuilder.escape(name) + "\"";
            return new QueryFilter(name, new QueryBuilder(App.get().appCase).getQuery(expression));
        } catch (Exception e) {
            throw new IOException("Cannot restore category filter", e);
        }
    }
}
