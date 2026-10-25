package iped.engine.rag;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.search.ConstantScoreScorer;
import org.apache.lucene.search.ConstantScoreWeight;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.QueryVisitor;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.Scorer;
import org.apache.lucene.search.ScorerSupplier;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.Weight;
import org.apache.lucene.util.BytesRef;

import iped.data.IIPEDSource;
import iped.data.IItemId;

/** A selection snapshot that preserves the source of every selected item. */
public class RAGSearchScope {

    private final Map<Integer, IIPEDSource> sources = new HashMap<>();
    private final Map<Integer, Set<Integer>> items = new HashMap<>();

    public RAGSearchScope(List<? extends IIPEDSource> sources, Collection<IItemId> selectedItems) {
        for (IIPEDSource source : sources) {
            this.sources.put(source.getSourceId(), source);
        }
        for (IItemId item : selectedItems) {
            if (item == null || !this.sources.containsKey(item.getSourceId()) || item.getId() < 0) {
                throw new IllegalArgumentException("Invalid item in RAG search scope");
            }
            items.computeIfAbsent(item.getSourceId(), key -> new HashSet<>()).add(item.getId());
        }
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    Query createLuceneFilter() {
        Map<LeafReader, Query> filters = new IdentityHashMap<>();
        for (Map.Entry<Integer, Set<Integer>> entry : items.entrySet()) {
            List<BytesRef> ids = new ArrayList<>();
            for (int id : entry.getValue()) {
                ids.add(new BytesRef(Integer.toString(id)));
            }
            Query filter = new TermInSetQuery(iped.engine.task.index.IndexTask.FRAG_PARENT_NUMERIC_ID, ids);
            for (LeafReaderContext leaf : sources.get(entry.getKey()).getReader().leaves()) {
                filters.put(leaf.reader(), filter);
            }
        }
        return filters.isEmpty() ? new MatchNoDocsQuery() : new SourceItemsQuery(filters);
    }

    /** Applies each numeric ID filter only to the Lucene readers of its source. */
    private static class SourceItemsQuery extends Query {

        private final Map<LeafReader, Query> filters;

        private SourceItemsQuery(Map<LeafReader, Query> filters) {
            this.filters = filters;
        }

        @Override
        public Weight createWeight(IndexSearcher searcher, ScoreMode scoreMode, float boost) throws IOException {
            Map<Query, Weight> weights = new IdentityHashMap<>();
            for (Query filter : filters.values()) {
                if (!weights.containsKey(filter)) {
                    weights.put(filter, searcher.createWeight(searcher.rewrite(filter), ScoreMode.COMPLETE_NO_SCORES, 1f));
                }
            }
            return new ConstantScoreWeight(this, boost) {
                @Override
                public ScorerSupplier scorerSupplier(LeafReaderContext context) throws IOException {
                    Query filter = filters.get(context.reader());
                    ScorerSupplier supplier = filter == null ? null : weights.get(filter).scorerSupplier(context);
                    if (supplier == null) {
                        return null;
                    }
                    float constantScore = score();
                    return new ScorerSupplier() {
                        @Override
                        public Scorer get(long leadCost) throws IOException {
                            Scorer scorer = supplier.get(leadCost);
                            return scorer.twoPhaseIterator() == null
                                    ? new ConstantScoreScorer(constantScore, scoreMode, scorer.iterator())
                                    : new ConstantScoreScorer(constantScore, scoreMode, scorer.twoPhaseIterator());
                        }

                        @Override
                        public long cost() {
                            return supplier.cost();
                        }
                    };
                }

                @Override
                public boolean isCacheable(LeafReaderContext context) {
                    return false;
                }
            };
        }

        @Override
        public void visit(QueryVisitor visitor) {
            visitor.visitLeaf(this);
        }

        @Override
        public String toString(String field) {
            return "RAG source selection";
        }

        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }
}
