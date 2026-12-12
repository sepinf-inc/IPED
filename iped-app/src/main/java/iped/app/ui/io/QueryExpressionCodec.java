package iped.app.ui.io;

import java.io.IOException;

import com.google.gson.JsonObject;
import org.apache.lucene.search.Query;

import iped.app.ui.App;
import iped.app.ui.filters.QueryFilter;
import iped.engine.search.QueryBuilder;
import iped.viewers.api.IFilter;
import iped.viewers.api.IQueryFilter;

import static iped.app.ui.io.FilterStateRegistry.*;

import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class QueryExpressionCodec implements StateCodec<IFilter> {
    @Override
    public String typeId() {
        return "query.expression";
    }

    @Override
    public JsonObject save(IFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        state.addProperty("title", filter.toString());
        Query query = ((IQueryFilter) filter).getQuery();
        if (query == null) throw new IOException("Filter has no query: " + filter);
        state.addProperty("query", query.toString());
        return state;
    }

    @Override
    public IFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        try {
            return new QueryFilter(string(state, "title"),
                    new QueryBuilder(App.get().appCase).getQuery(string(state, "query")));
        } catch (Exception e) {
            throw new IOException("Cannot restore query filter", e);
        }
    }
}
