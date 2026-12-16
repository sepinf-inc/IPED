package iped.app.ui.io;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.BookMarkFilter;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class NamedBookmarkCodec implements StateCodec<BookMarkFilter> {
    @Override
    public String typeId() {
        return "bookmark.named";
    }

    @Override
    public JsonObject save(BookMarkFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        JsonArray names = new JsonArray();
        for (String name : filter.getBookmarkNames()) names.add(name);
        state.add("names", names);
        return state;
    }

    @Override
    public BookMarkFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        Set<String> names = new LinkedHashSet<>();
        for (JsonElement name : state.getAsJsonArray("names")) names.add(name.getAsString());
        Set<String> available = App.get().appCase.getMultiBookmarks().getBookmarkSet();
        for (String name : names) {
            if (!available.contains(name)) throw new IOException("Bookmark does not exist in this case: " + name);
        }
        return new BookMarkFilter(names);
    }
}
