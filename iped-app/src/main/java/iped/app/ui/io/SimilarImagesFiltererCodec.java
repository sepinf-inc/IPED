package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.filters.SimilarImagesQueryFilterer;
import iped.app.ui.filters.SimilarImageFilter;
import iped.viewers.api.IFilterer;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class SimilarImagesFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "similar-images";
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
            SimilarImageFilter filter = (SimilarImageFilter) ctx.ownerFilters().get(0);
            App.get().setSimilarImagesQueryRefItem(filter.getItemRefId(), filter.getItemRef());
            ((SimilarImagesQueryFilterer) owner).restore(filter);
            App.get().similarImageFilterPanel.setCurrentItem(filter.getItemRef(), filter.getItemRefId() == null);
            App.get().similarImageFilterPanel.setVisible(filter.getItemRef() != null);
        }
        return owner;
    }
}
