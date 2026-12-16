package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.filters.DuplicateFilter;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class DuplicateCodec implements StateCodec<DuplicateFilter> {
    @Override
    public String typeId() {
        return "duplicates";
    }

    @Override
    public JsonObject save(DuplicateFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public DuplicateFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return new DuplicateFilter();
    }
}
