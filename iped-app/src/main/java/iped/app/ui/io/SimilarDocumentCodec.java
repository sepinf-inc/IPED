package iped.app.ui.io;

import static iped.app.ui.io.FilterStateRegistry.integer;

import java.io.IOException;

import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.ui.filters.SimilarDocumentFilter;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;

public final class SimilarDocumentCodec implements StateCodec<SimilarDocumentFilter> {
    @Override
    public String typeId() {
        return "similar.document";
    }

    @Override
    public JsonObject save(SimilarDocumentFilter filter, StateSaveContext ctx) throws IOException {
        JsonObject state = new JsonObject();
        ctx.itemReference(state, filter, null);
        state.addProperty("percent", filter.getPercent());
        Query query = filter.getQuery();
        if (!(query instanceof BooleanQuery))
            throw new IOException("Similar-document filter has no term vector");
        JsonArray terms = new JsonArray();
        for (BooleanClause clause : ((BooleanQuery) query).clauses()) {
            if (!(clause.query() instanceof TermQuery))
                throw new IOException("Unexpected similar-document term vector");
            Term term = ((TermQuery) clause.query()).getTerm();
            terms.add(term.text());
        }
        state.add("terms", terms);
        state.addProperty("minimumShouldMatch", ((BooleanQuery) query).getMinimumNumberShouldMatch());
        return state;
    }

    @Override
    public SimilarDocumentFilter load(JsonObject state, StateLoadContext ctx) throws IOException {
        SimilarDocumentFilter filter = new SimilarDocumentFilter(ctx.itemId(state, null),
                ctx.reference(state, null), integer(state, "percent"));
        JsonArray terms = state.getAsJsonArray("terms");
        if (terms == null)
            throw new IOException("Missing similar-document term vector");
        BooleanQuery.Builder query = new BooleanQuery.Builder();
        for (JsonElement term : terms) {
            query.add(new TermQuery(new Term(iped.engine.task.index.IndexItem.CONTENT, term.getAsString())),
                    BooleanClause.Occur.SHOULD);
        }
        query.setMinimumNumberShouldMatch(integer(state, "minimumShouldMatch"));
        filter.query = query.build();
        return filter;
    }
}
