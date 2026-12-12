package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.ComboFilterer;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class SavedQueryCodec implements StateCodec<ComboFilterer.SavedQueryFilter> {
    @Override
    public String typeId() {
        return "saved.query";
    }

    @Override
    public JsonObject save(ComboFilterer.SavedQueryFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("name", filter.toString());
        state.addProperty("expression", filter.getFilterExpression());
        return state;
    }

    @Override
    public ComboFilterer.SavedQueryFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return App.get().getFilterManager().getComboFilterer().new SavedQueryFilter(
                        string(state, "name"), string(state, "expression"));
    }
}
