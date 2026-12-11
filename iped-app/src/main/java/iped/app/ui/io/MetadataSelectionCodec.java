package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.MetadataPanel;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class MetadataSelectionCodec implements StateCodec<MetadataPanel.MetadataSelectionFilter> {
    @Override
    public String typeId() {
        return "metadata.selection";
    }

    @Override
    public JsonObject save(MetadataPanel.MetadataSelectionFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        return state;
    }

    @Override
    public MetadataPanel.MetadataSelectionFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return App.get().metadataPanel.new MetadataSelectionFilter();
    }
}
