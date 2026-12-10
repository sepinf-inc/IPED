package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.viewers.api.IFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class DuplicatesFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "duplicates";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        boolean selected = !ctx.ownerFilters().isEmpty();
        if (App.get().filterDuplicates.isSelected() != selected) App.get().filterDuplicates.doClick();
        return owner;
    }
}
