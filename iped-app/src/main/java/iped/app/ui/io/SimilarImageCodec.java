package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;

import iped.app.ui.filters.SimilarImageFilter;
import iped.engine.task.similarity.ImageSimilarityTask;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class SimilarImageCodec implements StateCodec<SimilarImageFilter> {
    @Override
    public String typeId() {
        return "similar.image";
    }

    @Override
    public JsonObject save(SimilarImageFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        ctx.itemReference(state, filter, ImageSimilarityTask.IMAGE_FEATURES);
        return state;
    }

    @Override
    public SimilarImageFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        return new SimilarImageFilter(ctx.itemId(state, ImageSimilarityTask.IMAGE_FEATURES),
                        ctx.reference(state, ImageSimilarityTask.IMAGE_FEATURES));
    }
}
