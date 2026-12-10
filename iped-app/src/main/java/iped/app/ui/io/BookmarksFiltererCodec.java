package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.viewers.api.IFilterer;

import static iped.app.ui.io.FiltererCodecs.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class BookmarksFiltererCodec implements StateCodec<IFilterer>, ValidatingFiltererCodec {
    @Override
    public String typeId() {
        return "bookmarks";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.add("paths", selectedPaths(App.get().bookmarksTree));
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        restorePaths(App.get().bookmarksTree, state.getAsJsonArray("paths"));
        return owner;
    }

    @Override
    public void validate(IFilterer owner, JsonObject state) throws IOException {
        JsonArray paths = state.getAsJsonArray("paths");
        for (JsonElement path : paths) {
            JsonArray components = path.getAsJsonArray();
            if (components.size() > 1) {
                String key = components.get(components.size() - 1).getAsString();
                if (!"@none".equals(key)) {
                    String name = key.startsWith("string:") ? key.substring("string:".length()) : key;
                    if (!App.get().appCase.getMultiBookmarks().getBookmarkSet().contains(name)) {
                        throw new IOException("Bookmark does not exist in this case: " + name);
                    }
                }
            }
        }
        resolvePaths(App.get().bookmarksTree, paths);
    }
}
