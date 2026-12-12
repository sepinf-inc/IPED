package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.metadata.ValueCountQueryFilter;
import iped.app.ui.TableHeaderFilterManager;
import iped.viewers.api.IFilter;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class ValueCountCodec implements StateCodec<IFilter> {
    @Override
    public String typeId() {
        return "metadata.value-count";
    }

    @Override
    public JsonObject save(IFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        String expression = filter instanceof ValueCountQueryFilter
                ? ((ValueCountQueryFilter) filter).getExpression()
                : TableHeaderFilterManager.restoredValueCountExpression(filter);
        state.addProperty("expression", expression);
        return state;
    }

    @Override
    public IFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return TableHeaderFilterManager.restoreValueCountFilter(string(state, "expression"));
    }
}
