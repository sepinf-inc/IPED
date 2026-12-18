package iped.engine.search;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.Explanation;
import org.apache.lucene.search.FilterWeight;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Matches;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.QueryVisitor;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.ScorerSupplier;
import org.apache.lucene.search.Weight;

/**
 * A query that only matches documents in some segments of the index, e.g. those
 * of the cases of a multicase indexed with one text analysis version. In the
 * other segments it matches nothing, so a negated clause of the wrapped query
 * can't let their documents through.
 */
public class SegmentRestrictedQuery extends Query {

    private final Query query;
    private final Set<Object> segmentKeys;

    /**
     * @param segmentKeys
     *            keys of the segments to search, see {@link #getSegmentKeys}
     */
    public SegmentRestrictedQuery(Query query, Set<Object> segmentKeys) {
        this.query = Objects.requireNonNull(query);
        this.segmentKeys = Collections.unmodifiableSet(new HashSet<>(segmentKeys));
    }

    /**
     * @return the key of a segment: its core cache key, which the readers of the
     *         same segment share when the index is reopened
     */
    public static Object getSegmentKey(LeafReader reader) {
        IndexReader.CacheHelper helper = reader.getCoreCacheHelper();
        return helper != null ? helper.getKey() : reader;
    }

    /** @return the keys of all segments of a reader */
    public static Set<Object> getSegmentKeys(IndexReader reader) {
        Set<Object> keys = new HashSet<>();
        for (LeafReaderContext context : reader.leaves()) {
            keys.add(getSegmentKey(context.reader()));
        }
        return keys;
    }

    public Query getQuery() {
        return query;
    }

    public Set<Object> getSegmentKeys() {
        return segmentKeys;
    }

    private boolean isSearched(LeafReaderContext context) {
        return segmentKeys.contains(getSegmentKey(context.reader()));
    }

    @Override
    public Query rewrite(IndexSearcher searcher) throws IOException {
        Query rewritten = query.rewrite(searcher);
        return rewritten == query ? this : new SegmentRestrictedQuery(rewritten, segmentKeys);
    }

    @Override
    public Weight createWeight(IndexSearcher searcher, ScoreMode scoreMode, float boost) throws IOException {
        Weight weight = query.createWeight(searcher, scoreMode, boost);
        return new FilterWeight(this, weight) {

            @Override
            public ScorerSupplier scorerSupplier(LeafReaderContext context) throws IOException {
                return isSearched(context) ? in.scorerSupplier(context) : null;
            }

            @Override
            public Explanation explain(LeafReaderContext context, int doc) throws IOException {
                return isSearched(context) ? in.explain(context, doc)
                        : Explanation.noMatch("segment not searched by this query");
            }

            @Override
            public Matches matches(LeafReaderContext context, int doc) throws IOException {
                return isSearched(context) ? in.matches(context, doc) : null;
            }

            @Override
            public int count(LeafReaderContext context) throws IOException {
                return isSearched(context) ? in.count(context) : 0;
            }
        };
    }

    @Override
    public void visit(QueryVisitor visitor) {
        query.visit(visitor.getSubVisitor(Occur.MUST, this));
    }

    @Override
    public String toString(String field) {
        return query.toString(field);
    }

    @Override
    public boolean equals(Object other) {
        return sameClassAs(other) && query.equals(((SegmentRestrictedQuery) other).query)
                && segmentKeys.equals(((SegmentRestrictedQuery) other).segmentKeys);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * classHash() + query.hashCode()) + segmentKeys.hashCode();
    }
}
