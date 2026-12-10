package iped.app.ui.io;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

import iped.data.IItem;
import iped.data.IItemId;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.io.StateLoadContext;

public final class LoadContext implements StateLoadContext {
    private final FilterStateIO.Decoder decoder;
    private final IFilterer owner;
    private final List<IFilter> ownerFilters;

    LoadContext(FilterStateIO.Decoder decoder) {
        this(decoder, null, Collections.emptyList());
    }

    LoadContext(FilterStateIO.Decoder decoder, IFilterer owner, List<IFilter> ownerFilters) {
        this.decoder = decoder;
        this.owner = owner;
        this.ownerFilters = ownerFilters;
    }

    @Override
    public IFilter filter(String id) throws IOException {
        return decoder.filter(id);
    }

    @Override
    public IItemId itemId(com.google.gson.JsonObject state, String vectorName) {
        return decoder.itemId(state, vectorName);
    }

    @Override
    public IItem reference(com.google.gson.JsonObject state, String vectorName) throws IOException {
        return decoder.reference(state, vectorName);
    }

    @Override
    public IFilterer owner() {
        return owner;
    }

    @Override
    public List<IFilter> ownerFilters() {
        return ownerFilters;
    }
}
