package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.viewers.api.IFilter;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class ChartExcludedEventCodec implements StateCodec<IFilter> {
    @Override
    public String typeId() {
        return "chart.excluded-event";
    }

    @Override
    public JsonObject save(IFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("event", filter.toString().substring("-eventType:".length()));
        return state;
    }

    @Override
    public IFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return parseQuery("-eventType:" + string(state, "event"), "Cannot restore chart event filter");
    }
}
