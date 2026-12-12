package iped.app.ui.io;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.ui.filters.SimilarFacesSearchFilter;
import iped.engine.search.SimilarFacesSearch;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class SimilarFacesCodec implements StateCodec<SimilarFacesSearchFilter> {
    @Override
    public String typeId() {
        return "similar.faces";
    }

    @Override
    public JsonObject save(SimilarFacesSearchFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        ctx.itemReference(state, filter, SimilarFacesSearch.FACE_FEATURES);
        state.addProperty("minScore", filter.getQuantityValue());
        state.addProperty("mode", filter.getSavedMode());
        JsonArray selectedFaces = new JsonArray();
        for (Integer face : filter.getSavedSelectedIdxs()) selectedFaces.add(face);
        state.add("selectedFaces", selectedFaces);
        return state;
    }

    @Override
    public SimilarFacesSearchFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        Set<Integer> selectedFaces = new HashSet<>();
        for (JsonElement face : state.getAsJsonArray("selectedFaces")) selectedFaces.add(face.getAsInt());
        return new SimilarFacesSearchFilter(ctx.itemId(state, SimilarFacesSearch.FACE_FEATURES),
                ctx.reference(state, SimilarFacesSearch.FACE_FEATURES), integer(state, "minScore"),
                integer(state, "mode"), selectedFaces);
    }
}
