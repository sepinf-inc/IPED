package iped.engine.lucene;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.search.Collector;
import org.apache.lucene.search.CollectorManager;
import org.apache.lucene.search.LeafCollector;
import org.apache.lucene.search.Scorable;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.util.ArrayUtil;

import iped.engine.search.LuceneSearchResult;

/**
 * Collects all the docs found and their scores, in the order of the index. As the
 * docs of each segment are already collected in this order, it is much faster
 * than getting them sorted by Lucene, which uses a priority queue.
 */
public class ScoringCollector implements CollectorManager<Collector, Void> {

    private final List<Hits> segments = new ArrayList<>();

    private volatile boolean canceled = false;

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
            @Override
            public LeafCollector getLeafCollector(LeafReaderContext context) {
                return new Hits(context.docBase);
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

    private final class Hits implements LeafCollector {

        private final int docBase;
        private Scorable scorer;
        private int[] docs = {};
        private float[] scores = {};
        private int length = 0;

        Hits(int docBase) {
            this.docBase = docBase;
        }

        @Override
        public void setScorer(Scorable scorer) {
            this.scorer = scorer;
        }

        @Override
        public void collect(int doc) throws IOException {
            if (canceled)
                throw new InterruptedIOException("Search canceled!");
            if (length == docs.length) {
                docs = ArrayUtil.grow(docs, length + 1);
                scores = ArrayUtil.growExact(scores, docs.length);
            }
            docs[length] = docBase + doc;
            scores[length++] = scorer.score();
        }

        @Override
        public void finish() {
            scorer = null;
            if (length > 0) {
                synchronized (segments) {
                    segments.add(this);
                }
            }
        }
    }

    /**
     * @return the docs of the segments already searched, which are not all of them
     *         if the search was canceled
     */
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
