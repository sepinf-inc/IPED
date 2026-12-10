package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.viewers.api.IFilterer;

import static iped.app.ui.io.FiltererCodecs.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class CategoriesFiltererCodec implements StateCodec<IFilterer>, ValidatingFiltererCodec {
    @Override
    public String typeId() {
        return "categories";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.add("paths", selectedPaths(App.get().categoryTree));
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        restorePaths(App.get().categoryTree, state.getAsJsonArray("paths"));
        return owner;
    }

    @Override
    public void validate(IFilterer owner, JsonObject state) throws IOException {
        resolvePaths(App.get().categoryTree, state.getAsJsonArray("paths"));
    }
}
