package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.viewers.api.IFilter;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class ChartDateRangeCodec implements StateCodec<IFilter> {
    @Override
    public String typeId() {
        return "chart.date-range";
    }

    @Override
    public JsonObject save(IFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("expression", "timeStamp:[" + filter.toString() + "]");
        return state;
    }

    @Override
    public IFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return parseQuery(string(state, "expression"), "Cannot restore chart date-range filter");
    }
}
