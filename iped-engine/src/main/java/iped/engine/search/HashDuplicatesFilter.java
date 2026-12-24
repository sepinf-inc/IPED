package iped.engine.search;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.ReaderUtil;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.util.FixedBitSet;
import org.roaringbitmap.RoaringBitmap;
import org.roaringbitmap.RoaringBitmapWriter;

import iped.data.IIPEDSource;
import iped.data.IItemId;
import iped.engine.data.IPEDMultiSource;
import iped.properties.BasicProps;
import iped.search.IMultiSearchResult;

/**
 * Filters the duplicates out of search results: keeps the first item of each
 * hash, in result order, and every item without hash or with an empty hash.
 * <p>
 * The hashes of the results are read in parallel, by ranges of results, each
 * range with its own doc values, which only move forward: search results are in
 * Lucene doc order. A hash is identified by its global rank among the hashes of
 * all segments, computed once per index reader with
 * {@link DocValuesSortKeys#getTermRanks}, in parallel, instead of Lucene's
 * OrdinalMap, whose construction is single threaded. The step that keeps the
 * first result of each hash is sequential, a bit per hash. The bitmap of the
 * Lucene docs of the kept results, which the search needs, is built while
 * copying them, in parallel for many results, instead of later in one thread by
 * {@link MultiSearchResult#setIPEDSource}.
 */
public class HashDuplicatesFilter {

    /** Results per parallel task: a multiple of 64, the bits of a long. */
    private static final int RESULTS_PER_TASK = 1 << 16;

    /**
     * Results from which the kept results are copied, with the bitmap of their
     * docs, in parallel: below, one thread takes less than 0.1 s, and the first
     * parallel copies would take longer, before the JIT compiles them.
     */
    private static final int MIN_RESULTS_FOR_PARALLEL_COPY = 1 << 22;

    /** Hash ranks of each index reader, by field. */
    private static final Map<IndexReader, Map<String, HashRanks>> cache = new WeakHashMap<>();

    /**
     * Global ranks of the terms of a sorted doc values field in each segment of an
     * index reader.
     */
    static final class HashRanks {

        /** termRanks[segment][ord]: rank of the term among all terms. */
        final int[][] termRanks;

        /** Number of distinct terms. */
        final int numTerms;

        /** Rank of the empty term, or -1 if no segment has it. */
        final int emptyRank;

        HashRanks(int[][] termRanks, int numTerms, int emptyRank) {
            this.termRanks = termRanks;
            this.numTerms = numTerms;
            this.emptyRank = emptyRank;
        }
    }

    private HashDuplicatesFilter() {
    }

    /**
     * Returns the results without the duplicates by hash, in the same order and
     * with the same scores, with their source and the bitmap of their Lucene docs
     * already set.
     */
    public static MultiSearchResult filter(IPEDMultiSource source, IMultiSearchResult result) throws IOException {
        int n = result.getLength();
        FixedBitSet keep = keep(source.getReader(), BasicProps.HASH, n, i -> source.getLuceneId(result.getItem(i)));
        return select(source, result, keep, n >= MIN_RESULTS_FOR_PARALLEL_COPY);
    }

    /**
     * Returns the results at the positions set in keep, in the same order and with
     * the same scores, with their source and the bitmap of their Lucene docs.
     */
    static MultiSearchResult select(IIPEDSource source, IMultiSearchResult result, FixedBitSet keep, boolean parallel)
            throws IOException {
        int n = result.getLength();
        IItemId[] ids = new IItemId[keep.cardinality()];
        float[] scores = new float[ids.length];
        RoaringBitmap docs;
        if (!parallel) {
            docs = copy(source, result, keep, 0, n, ids, scores, 0);
        } else {
            // each range of results is copied after the results kept from the
            // previous ranges; ranges hold whole words of the bit set
            long[] bits = keep.getBits();
            int ranges = numRanges(n);
            int[] start = new int[ranges + 1];
            for (int r = 0; r < ranges; r++) {
                int count = 0;
                for (int w = (r * RESULTS_PER_TASK) >> 6, end = (end(r, n) + 63) >> 6; w < end; w++) {
                    count += Long.bitCount(bits[w]);
                }
                start[r + 1] = start[r] + count;
            }
            RoaringBitmap[] rangeDocs = new RoaringBitmap[ranges];
            forEachRange(n, (from, to) -> {
                int range = from / RESULTS_PER_TASK;
                rangeDocs[range] = copy(source, result, keep, from, to, ids, scores, start[range]);
            });
            docs = RoaringBitmap.or(Arrays.asList(rangeDocs).iterator());
        }
        MultiSearchResult selected = new MultiSearchResult(ids, scores);
        selected.setIPEDSource(source, docs);
        return selected;
    }

    /**
     * Copies the results kept in [from, to) to ids and scores, from position k, and
     * returns the bitmap of their Lucene docs.
     */
    private static RoaringBitmap copy(IIPEDSource source, IMultiSearchResult result, FixedBitSet keep, int from, int to,
            IItemId[] ids, float[] scores, int k) {
        // fastest when the docs come in order, like search results
        RoaringBitmapWriter<RoaringBitmap> docs = RoaringBitmapWriter.writer().get();
        for (int i = from; i < to; i++) {
            if (keep.get(i)) {
                IItemId id = result.getItem(i);
                ids[k] = id;
                scores[k++] = result.getScore(i);
                docs.add(source.getLuceneId(id));
            }
        }
        return docs.get();
    }

    /**
     * Returns the positions of the results to keep: the first result of each value
     * of a sorted doc values field, and the results without value or with an empty
     * value.
     *
     * @param luceneIdOf
     *            Lucene doc of the result at a position. Results in Lucene doc
     *            order are read fastest, but any order works.
     */
    static FixedBitSet keep(IndexReader reader, String field, int n, IntUnaryOperator luceneIdOf) throws IOException {
        FixedBitSet keep = new FixedBitSet(n);
        if (n == 0) {
            return keep;
        }
        HashRanks ranks = getRanks(reader, field);
        List<LeafReaderContext> leaves = reader.leaves();
        int[] keys = new int[n];
        forEachRange(n, (from, to) -> readKeys(leaves, field, ranks, luceneIdOf, keys, from, to));
        // in result order, a bit per value: faster than in parallel, where the
        // first result of each value needs an int per value
        FixedBitSet seen = new FixedBitSet(Math.max(1, ranks.numTerms));
        for (int i = 0; i < n; i++) {
            int key = keys[i];
            if (key < 0 || !seen.getAndSet(key)) {
                keep.set(i);
            }
        }
        return keep;
    }

    private interface RangeTask {
        void run(int from, int to) throws IOException;
    }

    private static int numRanges(int n) {
        return (int) ((n + (long) RESULTS_PER_TASK - 1) / RESULTS_PER_TASK);
    }

    private static int end(int range, int n) {
        return (int) Math.min(n, (range + 1L) * RESULTS_PER_TASK);
    }

    /**
     * Runs a task over the ranges of {@link #RESULTS_PER_TASK} results of [0, n),
     * in parallel.
     */
    private static void forEachRange(int n, RangeTask task) throws IOException {
        try {
            IntStream.range(0, numRanges(n)).parallel().forEach(r -> {
                try {
                    task.run(r * RESULTS_PER_TASK, end(r, n));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /**
     * Stores in keys[from, to) the rank of the value of each result, or -1 if it
     * has no value or an empty value.
     */
    private static void readKeys(List<LeafReaderContext> leaves, String field, HashRanks ranks,
            IntUnaryOperator luceneIdOf, int[] keys, int from, int to) throws IOException {
        SortedDocValues dv = null;
        int[] termRanks = null;
        int docBase = 0, docEnd = 0, lastDoc = -1;
        for (int i = from; i < to; i++) {
            int doc = luceneIdOf.applyAsInt(i);
            int key = -1;
            if (doc >= 0) {
                // doc values only move forward: get new ones for another segment
                // or for a doc before the last one
                if (doc < lastDoc || doc >= docEnd || doc < docBase) {
                    int leaf = ReaderUtil.subIndex(doc, leaves);
                    LeafReaderContext ctx = leaves.get(leaf);
                    docBase = ctx.docBase;
                    docEnd = docBase + ctx.reader().maxDoc();
                    dv = ctx.reader().getSortedDocValues(field);
                    termRanks = ranks.termRanks[leaf];
                }
                lastDoc = doc;
                if (dv != null && dv.advanceExact(doc - docBase)) {
                    int rank = termRanks[dv.ordValue()];
                    if (rank != ranks.emptyRank) {
                        key = rank;
                    }
                }
            }
            keys[i] = key;
        }
    }

    /**
     * Returns the global ranks of the terms of a field, computed once per index
     * reader.
     */
    static HashRanks getRanks(IndexReader reader, String field) throws IOException {
        synchronized (cache) {
            Map<String, HashRanks> byField = cache.computeIfAbsent(reader, r -> new HashMap<>());
            HashRanks ranks = byField.get(field);
            if (ranks == null) {
                int[] numTerms = new int[1];
                int[][] termRanks = DocValuesSortKeys.getTermRanks(reader, field, false, numTerms);
                // the empty term sorts first: it can only be the first term of a
                // segment
                int emptyRank = -1;
                List<LeafReaderContext> leaves = reader.leaves();
                for (int l = 0; l < leaves.size() && emptyRank < 0; l++) {
                    SortedDocValues dv = leaves.get(l).reader().getSortedDocValues(field);
                    if (dv != null && dv.getValueCount() > 0 && dv.lookupOrd(0).length == 0) {
                        emptyRank = termRanks[l][0];
                    }
                }
                ranks = new HashRanks(termRanks, numTerms[0], emptyRank);
                byField.put(field, ranks);
            }
            return ranks;
        }
    }
}
