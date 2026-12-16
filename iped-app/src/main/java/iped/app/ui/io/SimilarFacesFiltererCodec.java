package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.filters.SimilarFacesSearchFilterer;
import iped.app.ui.filters.SimilarFacesSearchFilter;
import iped.engine.search.SimilarFacesSearch;
import iped.viewers.api.IFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class SimilarFacesFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "similar-faces";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        return owner;
    }
}
