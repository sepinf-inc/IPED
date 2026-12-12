package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.viewers.api.IFilter;
import iped.viewers.api.IItemRef;
import iped.viewers.api.io.StateSaveContext;

public final class SaveContext implements StateSaveContext {
    private final FilterStateIO.Encoder encoder;

    SaveContext(FilterStateIO.Encoder encoder) {
        this.encoder = encoder;
    }

    @Override
    public String filterId(IFilter filter) throws IOException {
        return encoder.filterId(filter);
    }

    @Override
    public void itemReference(JsonObject state, IItemRef reference, String vectorName) throws IOException {
        encoder.itemReference(state, reference, vectorName);
    }
}
