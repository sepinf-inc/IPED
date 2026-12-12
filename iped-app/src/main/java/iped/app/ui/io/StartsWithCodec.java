package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.filters.StartsWithFilter;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class StartsWithCodec implements StateCodec<StartsWithFilter> {
    @Override
    public String typeId() {
        return "value.starts-with";
    }

    @Override
    public JsonObject save(StartsWithFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("field", filter.getField());
        state.addProperty("value", filter.getValue());
        return state;
    }

    @Override
    public StartsWithFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return new StartsWithFilter(string(state, "field"), string(state, "value"));
    }
}
