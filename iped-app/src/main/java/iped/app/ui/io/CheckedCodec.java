package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.ComboFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class CheckedCodec implements StateCodec<ComboFilterer.CheckedFilter> {
    @Override
    public String typeId() {
        return "checked";
    }

    @Override
    public JsonObject save(ComboFilterer.CheckedFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public ComboFilterer.CheckedFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return App.get().getFilterManager().getComboFilterer().new CheckedFilter();
    }
}
