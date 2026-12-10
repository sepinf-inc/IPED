package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import iped.app.graph.FilterSelectedEdges;
import iped.viewers.api.IFilterer;

import static iped.app.ui.io.FiltererCodecs.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

final class GraphEdgesFiltererCodec implements StateCodec<IFilterer>, ValidatingFiltererCodec {
    @Override
    public String typeId() {
        return "graph-edges";
    }

    @Override
    public JsonObject save(IFilterer owner, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        JsonArray edges = new JsonArray();
        for (String[] edge : ((FilterSelectedEdges) owner).getSelectedEdgeState()) {
            JsonArray values = new JsonArray();
            for (String value : edge) values.add(value);
            edges.add(values);
        }
        state.add("edges", edges);
        return state;
    }

    @Override
    public IFilterer load(JsonObject state, StateLoadContext ctx) throws IOException {
        IFilterer owner = ctx.owner();
        ((FilterSelectedEdges) owner).restoreSelectedEdgeState(edgeStates(state));
        return owner;
    }

    @Override
    public void validate(IFilterer owner, JsonObject state) throws IOException {
        ((FilterSelectedEdges) owner).validateSelectedEdgeState(edgeStates(state));
    }
}
