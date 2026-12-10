package iped.geo.impl.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.geo.impl.GeoAreaFilterer;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class GeoAreaFiltererCodec implements StateCodec<IFilterer> {
    @Override
    public String typeId() {
        return "geo-area";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        return new JsonObject();
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        owner.clearFilter();
        for (IFilter filter : ctx.ownerFilters()) {
            ((GeoAreaFilterer) owner).restoreFilter((IQueryFilter) filter);
        }
        return owner;
    }
}
