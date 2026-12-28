package iped.engine.lucene;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.search.CollectionTerminatedException;
import org.apache.lucene.search.Collector;
import org.apache.lucene.search.CollectorManager;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.LeafCollector;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.Scorer;
import org.apache.lucene.search.Weight;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.engine.search.LuceneSearchResult;

/**
 * Computes the scores of the docs already found by a search without scores. As
 * they are in the order of the index, it is much faster than getting them sorted
 * by Lucene, which uses a priority queue.
 */
public class ScoringCollector implements CollectorManager<Collector, Void> {

    private static final Logger LOGGER = LoggerFactory.getLogger(ScoringCollector.class);

    private final int[] docs;
    private final float[] scores;
    private final AtomicInteger withoutScore = new AtomicInteger();

    private volatile boolean canceled = false;

    /**
     * @param found
     *            docs found by the same query, in the order of the index, whose
     *            scores will be filled
     */
    public ScoringCollector(LuceneSearchResult found) {
        this.docs = found.getLuceneIds();
        this.scores = found.getScores();
    }

    public void cancel() {
        canceled = true;
    }

    /**
     * Collectors may run concurrently on different segments, each one fills the
     * scores of the docs of its own segments.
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
                fillScores(context, weight);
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
        if (withoutScore.get() > 0) {
            LOGGER.warn("{} items found are left without score, Lucene did not find them when computing scores", withoutScore);
        }
        return null;
    }

    /**
     * Goes only through the docs already found, because checking the other ones
     * again may be slow, as in phrases of frequent words.
     * <p>
     * It uses the Scorer, not the BulkScorer that Lucene uses by default. When
     * scores are needed, the BulkScorer of ToParentBlockJoinQuery, used to search
     * the content, checks the docs to skip in the children and not in the items. So
     * it returns deleted items and items excluded by a NOT, loses other ones or
     * throws an ArrayIndexOutOfBoundsException (Lucene 10.6).
     */
    private void fillScores(LeafReaderContext context, Weight weight) throws IOException {
        int end = context.docBase + context.reader().maxDoc();
        int i = Arrays.binarySearch(docs, context.docBase);
        if (i < 0) {
            i = -i - 1;
        }
        if (i == docs.length || docs[i] >= end) {
            return;
        }
        Scorer scorer = weight.scorer(context);
        DocIdSetIterator iterator = scorer != null ? scorer.iterator() : DocIdSetIterator.empty();
        for (; i < docs.length && docs[i] < end; i++) {
            if (canceled)
                throw new InterruptedIOException("Search canceled!");
            int doc = docs[i] - context.docBase;
            if (iterator.docID() < doc) {
                iterator.advance(doc);
            }
            if (iterator.docID() == doc) {
                scores[i] = scorer.score();
            } else {
                withoutScore.incrementAndGet();
            }
        }
    }

}
