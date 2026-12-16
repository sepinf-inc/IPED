package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.filters.SimilarDocumentFilterer;
import iped.app.ui.filters.SimilarDocumentFilter;
import iped.viewers.api.IFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class SimilarDocumentsFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "similar-documents";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        owner.clearFilter();
        if (!ctx.ownerFilters().isEmpty()) {
            ((SimilarDocumentFilterer) owner).restore((SimilarDocumentFilter) ctx.ownerFilters().get(0));
        }
        return owner;
    }
}
