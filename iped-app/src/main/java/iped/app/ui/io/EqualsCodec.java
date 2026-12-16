package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.filters.EqualsFilter;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class EqualsCodec implements StateCodec<EqualsFilter> {
    @Override
    public String typeId() {
        return "value.equals";
    }

    @Override
    public JsonObject save(EqualsFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("field", filter.getField());
        state.addProperty("value", filter.getValue());
        return state;
    }

    @Override
    public EqualsFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return new EqualsFilter(string(state, "field"), string(state, "value"));
    }
}
