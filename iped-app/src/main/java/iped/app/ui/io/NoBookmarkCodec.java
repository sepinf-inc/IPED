package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.NoBookMarkFilter;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class NoBookmarkCodec implements StateCodec<NoBookMarkFilter> {
    @Override
    public String typeId() {
        return "bookmark.none";
    }

    @Override
    public JsonObject save(NoBookMarkFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public NoBookMarkFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return new NoBookMarkFilter();
    }
}
