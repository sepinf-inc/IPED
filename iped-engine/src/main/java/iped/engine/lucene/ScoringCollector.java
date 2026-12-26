package iped.engine.lucene;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.search.CollectionTerminatedException;
import org.apache.lucene.search.Collector;
import org.apache.lucene.search.CollectorManager;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.LeafCollector;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.Scorer;
import org.apache.lucene.search.Weight;
import org.apache.lucene.util.ArrayUtil;
import org.apache.lucene.util.Bits;

import iped.engine.search.LuceneSearchResult;

/**
 * Collects all the docs found and their scores, in the order of the index. As the
 * docs of each segment are already collected in this order, it is much faster
 * than getting them sorted by Lucene, which uses a priority queue.
 */
public class ScoringCollector implements CollectorManager<Collector, Void> {

    private final BitSet found;

    private final List<Hits> segments = new ArrayList<>();

    private volatile boolean canceled = false;

    /**
     * @param found
     *            docs already found by the same query without scores, segments
     *            without them are not searched again
     */
    public ScoringCollector(BitSet found) {
        this.found = found;
    }

    public void cancel() {
        canceled = true;
    }

    /**
     * Collectors may run concurrently on different segments, each one has its own
     * hits.
     */
    @Override
    public Collector newCollector() {
        return new Collector() {

            private Weight weight;

            @Override
            public void setWeight(Weight weight) {
                this.weight = weight;
            }

            @Override
            public LeafCollector getLeafCollector(LeafReaderContext context) throws IOException {
                int first = found.nextSetBit(context.docBase);
                if (first >= 0 && first < context.docBase + context.reader().maxDoc()) {
                    collect(context, weight.scorer(context));
                }
                // the segment is done, so Lucene goes to the next one
                throw new CollectionTerminatedException();
            }

            @Override
            public ScoreMode scoreMode() {
                return ScoreMode.COMPLETE;
            }
        };
    }

    @Override
    public Void reduce(Collection<Collector> collectors) {
        return null;
    }

    /**
     * Gets the docs from the Scorer, not from the BulkScorer that Lucene uses by
     * default. When scores are needed, the BulkScorer of ToParentBlockJoinQuery,
     * used to search the content, checks the docs to skip in the children and not in
     * the items. So it returns deleted items and items excluded by a NOT, loses
     * other ones or throws an ArrayIndexOutOfBoundsException (Lucene 10.6).
     */
    private void collect(LeafReaderContext context, Scorer scorer) throws IOException {
        if (scorer == null) {
            return;
        }
        Hits hits = new Hits();
        Bits liveDocs = context.reader().getLiveDocs();
        DocIdSetIterator iterator = scorer.iterator();
        int doc;
        while ((doc = iterator.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS) {
            if (canceled)
                throw new InterruptedIOException("Search canceled!");
            if (liveDocs == null || liveDocs.get(doc)) {
                hits.add(context.docBase + doc, scorer.score());
            }
        }
        if (hits.length > 0) {
            synchronized (segments) {
                segments.add(hits);
            }
        }
    }

    private static final class Hits {

        private int[] docs = {};
        private float[] scores = {};
        private int length = 0;

        void add(int doc, float score) {
            if (length == docs.length) {
                docs = ArrayUtil.grow(docs, length + 1);
                scores = ArrayUtil.growExact(scores, docs.length);
            }
            docs[length] = doc;
            scores[length++] = score;
        }
    }

    public LuceneSearchResult getSearchResults() {
        synchronized (segments) {
            segments.sort(Comparator.comparingInt(hits -> hits.docs[0]));
            LuceneSearchResult results = new LuceneSearchResult(segments.stream().mapToInt(hits -> hits.length).sum());
            int pos = 0;
            for (Hits hits : segments) {
                System.arraycopy(hits.docs, 0, results.getLuceneIds(), pos, hits.length);
                System.arraycopy(hits.scores, 0, results.getScores(), pos, hits.length);
                pos += hits.length;
            }
            return results;
        }
    }

}
