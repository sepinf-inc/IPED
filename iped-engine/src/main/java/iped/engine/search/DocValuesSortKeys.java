package iped.engine.search;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import org.apache.lucene.index.DocValuesType;
import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.MultiDocValues;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.SortedNumericDocValues;
import org.apache.lucene.index.SortedSetDocValues;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.BytesRefBuilder;
import org.apache.lucene.util.PriorityQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.engine.localization.CategoryLocalization;
import iped.engine.task.index.IndexItem;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

/**
 * Sort keys of indexed fields, to sort large result sets quickly (#1079).
 * <p>
 * {@link #loadDocRanks} computes once, for all documents of an index, an int
 * rank per document whose order is the order of the field's doc values, the
 * order the result table always used: a missing value sorts first, and
 * multivalued fields compare their values one by one, a shorter list first.
 * Sorting rows by such ranks with {@link #sortRows} is much faster than
 * comparing doc values, and the ranks are computed in parallel, segment by
 * segment, without Lucene's OrdinalMap, whose single threaded construction took
 * most of the time of the first sort by a string field.
 * <p>
 * {@link #getRanks(IndexReader, String, int[])} ranks a few documents only,
 * reading just their doc values: small result sets don't need the ranks of the
 * whole index.
 * <p>
 * The methods check the interrupted status of the calling thread between their
 * steps and throw a {@link CancellationException} when it is set.
 */
public class DocValuesSortKeys {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocValuesSortKeys.class);

    /** Documents per parallel task when reading the doc values of a segment. */
    private static final int DOCS_PER_TASK = 1 << 20;

    /** Minimum number of terms per range when merging term dictionaries. */
    private static final int MIN_TERMS_PER_RANGE = 1024;

    /** The doc values a field is sorted by. */
    public enum Type {
        NUMERIC, SORTED_NUMERIC, SORTED_SET, SORTED, NONE
    }

    /**
     * Ranks of all documents of an index by one field: documents compare as their
     * ranks.
     */
    public static final class DocRanks {

        private final int[] ranks;

        private DocRanks(int[] ranks) {
            this.ranks = ranks;
        }

        public int get(int luceneId) {
            return ranks[luceneId];
        }

        public int[] get(int[] luceneIds) {
            int[] result = new int[luceneIds.length];
            IntStream.range(0, luceneIds.length).parallel().forEach(i -> result[i] = ranks[luceneIds[i]]);
            return result;
        }

        public int size() {
            return ranks.length;
        }
    }

    /**
     * Returns the doc values a field is sorted by: numeric ones first, unless the
     * field holds strings, then sorted set and then sorted ones.
     */
    public static Type getType(IndexReader reader, String field) {
        Class<?> type = IndexItem.getMetadataTypes().get(field);
        if (type == null || !type.equals(String.class)) {
            if (hasDocValues(reader, field, DocValuesType.NUMERIC)) {
                return Type.NUMERIC;
            }
            if (hasDocValues(reader, field, DocValuesType.SORTED_NUMERIC)) {
                return Type.SORTED_NUMERIC;
            }
        }
        if (hasDocValues(reader, getSortedSetField(field), DocValuesType.SORTED_SET)) {
            return Type.SORTED_SET;
        }
        if (hasDocValues(reader, field, DocValuesType.SORTED)) {
            return Type.SORTED;
        }
        return Type.NONE;
    }

    private static String getSortedSetField(String field) {
        return ExtraProperties.LOCATIONS.equals(field) ? IndexItem.GEO_SSDV_PREFIX + field : field;
    }

    private static boolean hasDocValues(IndexReader reader, String field, DocValuesType type) {
        for (LeafReaderContext ctx : reader.leaves()) {
            FieldInfo fi = ctx.reader().getFieldInfos().fieldInfo(field);
            if (fi != null && fi.getDocValuesType() == type) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCategory(String field) {
        return BasicProps.CATEGORY.equals(field);
    }

    /**
     * Ranks all documents of the reader by a field, or returns null if the field
     * has no doc values. Categories are ranked by their localized names.
     */
    public static DocRanks loadDocRanks(IndexReader reader, String field) throws IOException {
        return loadDocRanks(reader, field, isCategory(field) ? DocValuesSortKeys::getLocalizedCategoryOrd : null);
    }

    /** Maps the global ords of sorted set doc values to the ranks to sort by. */
    interface OrdMapping {
        int[] map(SortedSetDocValues globalValues) throws IOException;
    }

    static DocRanks loadDocRanks(IndexReader reader, String field, OrdMapping ordMapping) throws IOException {
        long t = System.currentTimeMillis();
        Type type = getType(reader, field);
        int[] ranks;
        switch (type) {
            case NUMERIC:
                ranks = rankNumeric(reader, field);
                break;
            case SORTED_NUMERIC:
                ranks = rankSortedNumeric(reader, field);
                break;
            case SORTED_SET:
                ranks = rankSortedSet(reader, getSortedSetField(field), ordMapping);
                break;
            case SORTED:
                ranks = rankSorted(reader, field);
                break;
            default:
                return null;
        }
        LOGGER.info("Ranking {} documents by {} ({}) took {}ms", ranks.length, field, type,
                System.currentTimeMillis() - t);
        return new DocRanks(ranks);
    }

    /**
     * Ranks some documents by a field, reading only their doc values, or returns
     * null if the field has no doc values or is the category, which must be ranked
     * with {@link #loadDocRanks}. Ranks are only comparable among the given
     * documents.
     */
    public static int[] getRanks(IndexReader reader, String field, int[] luceneIds) throws IOException {
        Type type = getType(reader, field);
        if (type == Type.NONE || (type == Type.SORTED_SET && isCategory(field))) {
            return null;
        }
        int n = luceneIds.length;
        // documents in increasing id order, as doc values are read
        long[] byDoc = new long[n];
        for (int i = 0; i < n; i++) {
            byDoc[i] = ((long) luceneIds[i] << 32) | i;
        }
        Arrays.parallelSort(byDoc);
        List<LeafReaderContext> leaves = reader.leaves();
        int[] leafStart = new int[leaves.size() + 1];
        for (int l = 0, i = 0; l < leaves.size(); l++) {
            int end = l + 1 < leaves.size() ? leaves.get(l + 1).docBase : reader.maxDoc();
            leafStart[l] = i;
            while (i < n && (int) (byDoc[i] >>> 32) < end) {
                i++;
            }
            leafStart[l + 1] = i;
        }
        checkInterrupted();
        switch (type) {
            case NUMERIC: {
                long[] values = new long[n];
                Arrays.fill(values, Long.MIN_VALUE);
                forEachLeaf(leaves, (l, ctx) -> {
                    NumericDocValues dv = ctx.reader().getNumericDocValues(field);
                    for (int i = leafStart[l]; dv != null && i < leafStart[l + 1]; i++) {
                        if (dv.advanceExact((int) (byDoc[i] >>> 32) - ctx.docBase)) {
                            values[(int) byDoc[i]] = dv.longValue();
                        }
                    }
                });
                return denseRanks(values);
            }
            case SORTED_NUMERIC: {
                long[][] values = new long[n][];
                forEachLeaf(leaves, (l, ctx) -> {
                    SortedNumericDocValues dv = ctx.reader().getSortedNumericDocValues(field);
                    for (int i = leafStart[l]; i < leafStart[l + 1]; i++) {
                        long[] v = EMPTY_LONGS;
                        if (dv != null && dv.advanceExact((int) (byDoc[i] >>> 32) - ctx.docBase)) {
                            v = new long[dv.docValueCount()];
                            for (int j = 0; j < v.length; j++) {
                                v[j] = dv.nextValue();
                            }
                        }
                        values[(int) byDoc[i]] = v;
                    }
                });
                return denseRanks(values, DocValuesSortKeys::compareLongs);
            }
            case SORTED_SET: {
                String ssdvField = getSortedSetField(field);
                BytesRef[][] values = new BytesRef[n][];
                forEachLeaf(leaves, (l, ctx) -> {
                    SortedSetDocValues dv = ctx.reader().getSortedSetDocValues(ssdvField);
                    for (int i = leafStart[l]; i < leafStart[l + 1]; i++) {
                        BytesRef[] v = EMPTY_TERMS;
                        if (dv != null && dv.advanceExact((int) (byDoc[i] >>> 32) - ctx.docBase)) {
                            v = new BytesRef[dv.docValueCount()];
                            for (int j = 0; j < v.length; j++) {
                                v[j] = BytesRef.deepCopyOf(dv.lookupOrd(dv.nextOrd()));
                            }
                        }
                        values[(int) byDoc[i]] = v;
                    }
                });
                return denseRanks(values, DocValuesSortKeys::compareTerms);
            }
            default: {
                BytesRef[] values = new BytesRef[n];
                forEachLeaf(leaves, (l, ctx) -> {
                    SortedDocValues dv = ctx.reader().getSortedDocValues(field);
                    if (dv == null) {
                        return;
                    }
                    // look the terms up in ord order, a sequential read
                    int from = leafStart[l], to = leafStart[l + 1];
                    long[] byOrd = new long[to - from];
                    int found = 0;
                    for (int i = from; i < to; i++) {
                        if (dv.advanceExact((int) (byDoc[i] >>> 32) - ctx.docBase)) {
                            byOrd[found++] = ((long) dv.ordValue() << 32) | (int) byDoc[i];
                        }
                    }
                    Arrays.sort(byOrd, 0, found);
                    TermsEnum te = dv.termsEnum();
                    long lastOrd = -1;
                    BytesRef term = null;
                    for (int i = 0; i < found; i++) {
                        long ord = byOrd[i] >>> 32;
                        if (ord != lastOrd) {
                            te.seekExact(ord);
                            term = BytesRef.deepCopyOf(te.term());
                            lastOrd = ord;
                        }
                        values[(int) byOrd[i]] = term;
                    }
                });
                return denseRanks(values, Comparator.nullsFirst(Comparator.naturalOrder()));
            }
        }
    }

    private static final long[] EMPTY_LONGS = new long[0];
    private static final BytesRef[] EMPTY_TERMS = new BytesRef[0];

    private static int compareLongs(long[] a, long[] b) {
        for (int i = 0, n = Math.min(a.length, b.length); i < n; i++) {
            int c = Long.compare(a[i], b[i]);
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    private static int compareTerms(BytesRef[] a, BytesRef[] b) {
        for (int i = 0, n = Math.min(a.length, b.length); i < n; i++) {
            int c = a[i].compareTo(b[i]);
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    /**
     * Sorts rows by up to a few keys, in priority order, ties in row order.
     * keys[k][row] is the key k of the row, desc[k] reverses its order. Returns the
     * rows in sorted order.
     */
    public static int[] sortRows(int[][] keys, boolean[] desc) {
        if (keys.length == 0) {
            throw new IllegalArgumentException("No sort keys");
        }
        int n = keys[0].length;
        long[] packed = new long[n];
        int[] order = null; // order[position] = row
        int[] position = null; // position[row] after sorting by later keys
        // least significant key first: each pass breaks ties by the position
        // the previous one gave
        for (int k = keys.length - 1; k >= 0; k--) {
            int[] key = keys[k];
            boolean reverse = desc[k];
            int[] pos = position;
            IntStream.range(0, n).parallel().forEach(row -> {
                int v = reverse ? ~key[row] : key[row];
                packed[row] = ((long) v << 32) | (pos == null ? row : pos[row]);
            });
            checkInterrupted();
            Arrays.parallelSort(packed);
            checkInterrupted();
            int[] newOrder = new int[n];
            int[] prev = order;
            IntStream.range(0, n).parallel().forEach(p -> {
                int low = (int) packed[p];
                newOrder[p] = prev == null ? low : prev[low];
            });
            order = newOrder;
            if (k > 0) {
                int[] o = order;
                int[] newPos = new int[n];
                IntStream.range(0, n).parallel().forEach(p -> newPos[o[p]] = p);
                position = newPos;
            }
        }
        return order;
    }

    /** Dense ranks of values: equal values get equal ranks, from 0. */
    public static int[] denseRanks(long[] values) {
        long[] sorted = values.clone();
        Arrays.parallelSort(sorted);
        int distinct = 0;
        for (int i = 0; i < sorted.length; i++) {
            if (distinct == 0 || sorted[i] != sorted[distinct - 1]) {
                sorted[distinct++] = sorted[i];
            }
        }
        checkInterrupted();
        int d = distinct;
        int[] ranks = new int[values.length];
        IntStream.range(0, values.length).parallel()
                .forEach(i -> ranks[i] = Arrays.binarySearch(sorted, 0, d, values[i]));
        checkInterrupted();
        return ranks;
    }

    /** Values sampled to see if few of the values to rank are distinct. */
    private static final int RANK_SAMPLES = 1024;

    /**
     * Dense ranks of values by a comparator: equal values get equal ranks. If a
     * sample shows few distinct values, like the bookmark lists of the items, sorts
     * each distinct value once, otherwise sorts the rows by their values, much
     * faster for mostly distinct values, like names, and for arrays, like the
     * values of multivalued fields, which are distinct keys even when equal.
     */
    public static <T> int[] denseRanks(T[] values, Comparator<? super T> comparator) {
        int samples = Math.min(values.length, RANK_SAMPLES);
        Set<T> sampled = new HashSet<>();
        for (int i = 0; i < samples; i++) {
            T value = values[(int) ((long) i * values.length / samples)];
            if (value != null) {
                sampled.add(value);
            }
        }
        if (sampled.size() > RANK_SAMPLES / 16) {
            return denseRanksOfRows(values, comparator);
        }
        // sorts each distinct value once
        Map<T, Integer> rankOf = new ConcurrentHashMap<>();
        AtomicBoolean hasNull = new AtomicBoolean();
        IntStream.range(0, values.length).parallel().forEach(i -> {
            if (values[i] == null) {
                hasNull.set(true);
            } else {
                rankOf.putIfAbsent(values[i], 0);
            }
        });
        checkInterrupted();
        List<T> distinct = new ArrayList<>(rankOf.keySet());
        if (hasNull.get()) {
            distinct.add(null);
        }
        distinct.sort(comparator);
        checkInterrupted();
        int rank = 0, nullRank = 0;
        for (int i = 0; i < distinct.size(); i++) {
            T value = distinct.get(i);
            if (i > 0 && comparator.compare(distinct.get(i - 1), value) != 0) {
                rank++;
            }
            if (value == null) {
                nullRank = rank;
            } else {
                rankOf.put(value, rank);
            }
        }
        int[] ranks = new int[values.length];
        int nr = nullRank;
        IntStream.range(0, values.length).parallel()
                .forEach(i -> ranks[i] = values[i] == null ? nr : rankOf.get(values[i]));
        return ranks;
    }

    /** Dense ranks of values by a comparator, sorting the rows by their values. */
    private static <T> int[] denseRanksOfRows(T[] values, Comparator<? super T> comparator) {
        Integer[] rows = new Integer[values.length];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = i;
        }
        Arrays.parallelSort(rows, (a, b) -> comparator.compare(values[a], values[b]));
        checkInterrupted();
        int[] ranks = new int[values.length];
        int rank = 0;
        for (int i = 0; i < rows.length; i++) {
            if (i > 0 && comparator.compare(values[rows[i - 1]], values[rows[i]]) != 0) {
                rank++;
            }
            ranks[rows[i]] = rank;
        }
        return ranks;
    }

    /**
     * Maps category ords to the positions of their localized names, sorted with a
     * primary strength collator.
     */
    public static int[] getLocalizedCategoryOrd(SortedSetDocValues ssdv) throws IOException {
        int[] localizedOrds = new int[(int) ssdv.getValueCount()];
        ArrayList<String> localizedVals = new ArrayList<>();
        for (int i = 0; i < localizedOrds.length; i++) {
            String val = ssdv.lookupOrd(i).utf8ToString();
            String localizedVal = CategoryLocalization.getInstance().getLocalizedCategory(val);
            localizedVals.add(localizedVal);
        }
        ArrayList<String> sortedLocalizedVals = new ArrayList<>(localizedVals);
        Collator collator = Collator.getInstance();
        collator.setStrength(Collator.PRIMARY);
        Collections.sort(sortedLocalizedVals, collator);
        for (int i = 0; i < localizedOrds.length; i++) {
            localizedOrds[i] = sortedLocalizedVals.indexOf(localizedVals.get(i));
        }
        return localizedOrds;
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Sorting canceled");
        }
    }

    // ---------------------------------------------------------------------
    // Ranks of all documents
    // ---------------------------------------------------------------------

    private interface LeafTask {
        void run(int leafIndex, LeafReaderContext ctx) throws IOException;
    }

    private interface DocsTask {
        void run(int leafIndex, LeafReaderContext ctx, int fromDoc, int toDoc) throws IOException;
    }

    private static void forEachLeaf(List<LeafReaderContext> leaves, LeafTask task) throws IOException {
        try {
            IntStream.range(0, leaves.size()).parallel().forEach(l -> {
                try {
                    task.run(l, leaves.get(l));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        checkInterrupted();
    }

    /**
     * Runs a task over every range of documents of every segment, ranges of at most
     * {@link #DOCS_PER_TASK} documents, in parallel. Each run must get its own doc
     * values: they are not thread safe.
     */
    private static void forEachDocs(IndexReader reader, DocsTask task) throws IOException {
        List<LeafReaderContext> leaves = reader.leaves();
        List<int[]> ranges = new ArrayList<>();
        for (int l = 0; l < leaves.size(); l++) {
            int maxDoc = leaves.get(l).reader().maxDoc();
            for (int from = 0; from < maxDoc; from += DOCS_PER_TASK) {
                ranges.add(new int[] { l, from, Math.min(maxDoc, from + DOCS_PER_TASK) });
            }
        }
        try {
            ranges.parallelStream().forEach(r -> {
                try {
                    task.run(r[0], leaves.get(r[0]), r[1], r[2]);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        checkInterrupted();
    }

    private static int start(DocIdSetIterator it, int fromDoc) throws IOException {
        return fromDoc == 0 ? it.nextDoc() : it.advance(fromDoc);
    }

    private static int[] rankNumeric(IndexReader reader, String field) throws IOException {
        long[] values = new long[reader.maxDoc()];
        Arrays.fill(values, Long.MIN_VALUE);
        forEachDocs(reader, (l, ctx, from, to) -> {
            NumericDocValues dv = ctx.reader().getNumericDocValues(field);
            if (dv == null) {
                return;
            }
            for (int d = start(dv, from); d < to; d = dv.nextDoc()) {
                values[ctx.docBase + d] = dv.longValue();
            }
        });
        return denseRanks(values);
    }

    private static int[] rankSorted(IndexReader reader, String field) throws IOException {
        int[][] termRanks = getTermRanks(reader, field, false, new int[1]);
        int[] ranks = new int[reader.maxDoc()];
        forEachDocs(reader, (l, ctx, from, to) -> {
            SortedDocValues dv = ctx.reader().getSortedDocValues(field);
            if (dv == null) {
                return;
            }
            int[] tr = termRanks[l];
            for (int d = start(dv, from); d < to; d = dv.nextDoc()) {
                ranks[ctx.docBase + d] = tr[dv.ordValue()] + 1;
            }
        });
        return ranks;
    }

    private static int[] rankSortedSet(IndexReader reader, String field, OrdMapping ordMapping) throws IOException {
        int[] numValues = new int[1];
        int[][] termRanks = getTermRanks(reader, field, true, numValues);
        if (ordMapping != null && numValues[0] > 0) {
            // global term ranks are the global ords of the composite doc values
            int[] mapping = ordMapping.map(MultiDocValues.getSortedSetValues(reader, field));
            for (int[] tr : termRanks) {
                for (int i = 0; i < tr.length; i++) {
                    tr[i] = mapping[tr[i]];
                }
            }
            numValues[0] = IntStream.of(mapping).max().getAsInt() + 1;
        }
        int maxDoc = reader.maxDoc();
        int[] count = new int[maxDoc];
        forEachDocs(reader, (l, ctx, from, to) -> {
            SortedSetDocValues dv = ctx.reader().getSortedSetDocValues(field);
            if (dv == null) {
                return;
            }
            for (int d = start(dv, from); d < to; d = dv.nextDoc()) {
                count[ctx.docBase + d] = dv.docValueCount();
            }
        });
        int maxLen = maxLength(count);
        int[] ranks = new int[maxDoc];
        int[] radix = mixedRadix(numValues[0], maxLen);
        if (radix != null) {
            // few values: the tuple of value ranks is its own rank
            forEachDocs(reader, (l, ctx, from, to) -> {
                SortedSetDocValues dv = ctx.reader().getSortedSetDocValues(field);
                if (dv == null) {
                    return;
                }
                int[] tr = termRanks[l];
                for (int d = start(dv, from); d < to; d = dv.nextDoc()) {
                    int key = 0;
                    for (int j = 0, c = dv.docValueCount(); j < c; j++) {
                        key += (tr[(int) dv.nextOrd()] + 1) * radix[j];
                    }
                    ranks[ctx.docBase + d] = key;
                }
            });
            return ranks;
        }
        int[] offsets = offsets(count);
        int[] values = new int[offsets[maxDoc]];
        forEachDocs(reader, (l, ctx, from, to) -> {
            SortedSetDocValues dv = ctx.reader().getSortedSetDocValues(field);
            if (dv == null) {
                return;
            }
            int[] tr = termRanks[l];
            for (int d = start(dv, from); d < to; d = dv.nextDoc()) {
                for (int j = 0, c = dv.docValueCount(), off = offsets[ctx.docBase + d]; j < c; j++) {
                    values[off + j] = tr[(int) dv.nextOrd()];
                }
            }
        });
        return rankTuples(count, offsets, values, maxLen);
    }

    private static int[] rankSortedNumeric(IndexReader reader, String field) throws IOException {
        int maxDoc = reader.maxDoc();
        int[] count = new int[maxDoc];
        forEachDocs(reader, (l, ctx, from, to) -> {
            SortedNumericDocValues dv = ctx.reader().getSortedNumericDocValues(field);
            if (dv == null) {
                return;
            }
            for (int d = start(dv, from); d < to; d = dv.nextDoc()) {
                count[ctx.docBase + d] = dv.docValueCount();
            }
        });
        int maxLen = maxLength(count);
        int[] offsets = offsets(count);
        int[] values = rankSortedNumericValues(reader, field, offsets);
        int numValues = 0;
        for (int v : values) {
            numValues = Math.max(numValues, v + 1);
        }
        int[] radix = mixedRadix(numValues, maxLen);
        if (radix != null) {
            int[] ranks = new int[maxDoc];
            IntStream.range(0, maxDoc).parallel().forEach(d -> {
                int key = 0;
                for (int j = 0, off = offsets[d]; j < count[d]; j++) {
                    key += (values[off + j] + 1) * radix[j];
                }
                ranks[d] = key;
            });
            return ranks;
        }
        return rankTuples(count, offsets, values, maxLen);
    }

    /** Dense ranks of all values of all documents, at the given offsets. */
    private static int[] rankSortedNumericValues(IndexReader reader, String field, int[] offsets) throws IOException {
        long[] values = new long[offsets[offsets.length - 1]];
        forEachDocs(reader, (l, ctx, from, to) -> {
            SortedNumericDocValues dv = ctx.reader().getSortedNumericDocValues(field);
            if (dv == null) {
                return;
            }
            for (int d = start(dv, from); d < to; d = dv.nextDoc()) {
                for (int j = 0, c = dv.docValueCount(), off = offsets[ctx.docBase + d]; j < c; j++) {
                    values[off + j] = dv.nextValue();
                }
            }
        });
        return denseRanks(values);
    }

    private static int maxLength(int[] count) {
        return IntStream.of(count).parallel().max().orElse(0);
    }

    private static int[] offsets(int[] count) {
        int[] offsets = new int[count.length + 1];
        long sum = 0;
        for (int d = 0; d < count.length; d++) {
            sum += count[d];
            offsets[d + 1] = Math.toIntExact(sum);
        }
        return offsets;
    }

    /**
     * Place values of a mixed radix number with maxLen digits from 0 to numValues,
     * most significant first, or null if it overflows an int. Value ranks plus one
     * are the digits, 0 is a missing value, so tuples compare like their numbers.
     */
    private static int[] mixedRadix(int numValues, int maxLen) {
        int[] radix = new int[Math.max(maxLen, 1)];
        long r = 1;
        for (int j = radix.length - 1; j >= 0; j--) {
            if (r > Integer.MAX_VALUE) {
                return null;
            }
            radix[j] = (int) r;
            r *= numValues + 1L;
        }
        return r - 1 <= Integer.MAX_VALUE ? radix : null;
    }

    /**
     * Ranks documents by their tuples of value ranks. The documents with values are
     * sorted by their first value, then each group of documents with the same
     * values so far is sorted by the next value, as long as some document of the
     * group has one: the work is bounded by the values of the documents still tied,
     * not by the longest tuple of the index (a document can have thousands of
     * values).
     */
    private static int[] rankTuples(int[] count, int[] offsets, int[] values, int maxLen) {
        int maxDoc = count.length;
        int[] docs = IntStream.range(0, maxDoc).filter(d -> count[d] > 0).toArray();
        int n = docs.length;
        long[] packed = new long[n];
        IntStream.range(0, n).parallel().forEach(i -> packed[i] = ((long) values[offsets[docs[i]]] << 32) | docs[i]);
        Arrays.parallelSort(packed);
        checkInterrupted();
        int[] order = new int[n];
        // groupStart[i]: the document at order[i] has other values than the
        // previous one
        boolean[] groupStart = new boolean[n];
        IntStream.range(0, n).parallel().forEach(i -> {
            order[i] = (int) packed[i];
            groupStart[i] = i == 0 || (packed[i] >>> 32) != (packed[i - 1] >>> 32);
        });
        int[][] groups = tiedGroups(new int[] { 0 }, new int[] { n }, groupStart, order, count, 1);
        for (int pos = 1; groups[0].length > 0; pos++) {
            int p = pos;
            int[] from = groups[0], to = groups[1];
            IntStream.range(0, from.length).parallel()
                    .forEach(g -> sortGroup(from[g], to[g], p, packed, order, groupStart, count, offsets, values));
            checkInterrupted();
            groups = tiedGroups(from, to, groupStart, order, count, pos + 1);
        }
        int[] ranks = new int[maxDoc];
        int rank = 0;
        for (int i = 0; i < n; i++) {
            if (groupStart[i]) {
                rank++;
            }
            ranks[order[i]] = rank;
        }
        return ranks;
    }

    /** Sorts the tied documents order[from, to) by their value at pos. */
    private static void sortGroup(int from, int to, int pos, long[] packed, int[] order, boolean[] groupStart,
            int[] count, int[] offsets, int[] values) {
        for (int i = from; i < to; i++) {
            int d = order[i];
            long key = count[d] > pos ? values[offsets[d] + pos] + 1L : 0;
            packed[i] = (key << 32) | d;
        }
        if (to - from > 1 << 16) {
            Arrays.parallelSort(packed, from, to);
        } else {
            Arrays.sort(packed, from, to);
        }
        for (int i = from; i < to; i++) {
            order[i] = (int) packed[i];
            if (i > from && (packed[i] >>> 32) != (packed[i - 1] >>> 32)) {
                groupStart[i] = true;
            }
        }
    }

    /**
     * Returns the groups of the given ranges that are still tied: more than one
     * document, some of them with a value at pos.
     */
    private static int[][] tiedGroups(int[] from, int[] to, boolean[] groupStart, int[] order, int[] count, int pos) {
        IntStream.Builder starts = IntStream.builder(), ends = IntStream.builder();
        for (int g = 0; g < from.length; g++) {
            int start = from[g];
            boolean hasValue = false;
            for (int i = from[g]; i <= to[g]; i++) {
                if (i == to[g] || (i > start && groupStart[i])) {
                    if (i - start > 1 && hasValue) {
                        starts.add(start);
                        ends.add(i);
                    }
                    start = i;
                    hasValue = false;
                }
                if (i < to[g] && count[order[i]] > pos) {
                    hasValue = true;
                }
            }
        }
        return new int[][] { starts.build().toArray(), ends.build().toArray() };
    }

    // ---------------------------------------------------------------------
    // Global ranks of terms, without OrdinalMap
    // ---------------------------------------------------------------------

    private static TermsEnum termsEnum(LeafReader reader, String field, boolean set) throws IOException {
        if (set) {
            SortedSetDocValues dv = reader.getSortedSetDocValues(field);
            return dv == null ? null : dv.termsEnum();
        }
        SortedDocValues dv = reader.getSortedDocValues(field);
        return dv == null ? null : dv.termsEnum();
    }

    private static long valueCount(LeafReader reader, String field, boolean set) throws IOException {
        if (set) {
            SortedSetDocValues dv = reader.getSortedSetDocValues(field);
            return dv == null ? 0 : dv.getValueCount();
        }
        SortedDocValues dv = reader.getSortedDocValues(field);
        return dv == null ? 0 : dv.getValueCount();
    }

    private static final class TermsCursor {
        final int leaf;
        final TermsEnum termsEnum;
        final int end;
        int ord;

        TermsCursor(int leaf, TermsEnum termsEnum, int ord, int end) {
            this.leaf = leaf;
            this.termsEnum = termsEnum;
            this.ord = ord;
            this.end = end;
        }
    }

    /**
     * Returns, for each segment, the global rank of each of its terms: the rank of
     * the term among the distinct terms of all segments, the global ord of an
     * OrdinalMap. The term space is split in ranges merged in parallel. numTerms[0]
     * receives the number of distinct terms.
     */
    static int[][] getTermRanks(IndexReader reader, String field, boolean set, int[] numTerms) throws IOException {
        List<LeafReaderContext> leaves = reader.leaves();
        int numLeaves = leaves.size();
        int[] valueCount = new int[numLeaves];
        int biggest = 0;
        for (int l = 0; l < numLeaves; l++) {
            valueCount[l] = Math.toIntExact(valueCount(leaves.get(l).reader(), field, set));
            if (valueCount[l] > valueCount[biggest]) {
                biggest = l;
            }
        }
        int[][] termRanks = new int[numLeaves][];
        for (int l = 0; l < numLeaves; l++) {
            termRanks[l] = new int[valueCount[l]];
        }
        numTerms[0] = 0;
        if (numLeaves == 0 || valueCount[biggest] == 0) {
            return termRanks;
        }
        // split the terms of the biggest segment in ranges
        int cores = Runtime.getRuntime().availableProcessors();
        int numRanges = (int) Math.max(1, Math.min(4L * cores, valueCount[biggest] / MIN_TERMS_PER_RANGE));
        BytesRef[] splits = new BytesRef[numRanges - 1];
        TermsEnum te = termsEnum(leaves.get(biggest).reader(), field, set);
        for (int r = 1; r < numRanges; r++) {
            te.seekExact((long) r * valueCount[biggest] / numRanges);
            splits[r - 1] = BytesRef.deepCopyOf(te.term());
        }
        // bounds[l][r] = first ord of range r in segment l
        int[][] bounds = new int[numLeaves][numRanges + 1];
        forEachLeaf(leaves, (l, ctx) -> {
            bounds[l][numRanges] = valueCount[l];
            if (valueCount[l] == 0) {
                return;
            }
            TermsEnum lte = termsEnum(ctx.reader(), field, set);
            for (int r = 1; r < numRanges; r++) {
                TermsEnum.SeekStatus status = lte.seekCeil(splits[r - 1]);
                bounds[l][r] = status == TermsEnum.SeekStatus.END ? valueCount[l] : (int) lte.ord();
            }
        });
        // merge each range, ranking its distinct terms from 0
        int[] rangeTerms = new int[numRanges];
        try {
            IntStream.range(0, numRanges).parallel().forEach(r -> {
                try {
                    rangeTerms[r] = mergeRange(leaves, field, set, bounds, r, termRanks);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        checkInterrupted();
        int[] rangeStart = new int[numRanges + 1];
        for (int r = 0; r < numRanges; r++) {
            rangeStart[r + 1] = Math.addExact(rangeStart[r], rangeTerms[r]);
        }
        IntStream.range(0, numLeaves).parallel().forEach(l -> {
            int[] tr = termRanks[l];
            for (int r = 1; r < numRanges; r++) {
                int start = rangeStart[r];
                for (int ord = bounds[l][r], end = bounds[l][r + 1]; ord < end; ord++) {
                    tr[ord] += start;
                }
            }
        });
        numTerms[0] = rangeStart[numRanges];
        return termRanks;
    }

    private static int mergeRange(List<LeafReaderContext> leaves, String field, boolean set, int[][] bounds, int range,
            int[][] termRanks) throws IOException {
        PriorityQueue<TermsCursor> queue = new PriorityQueue<TermsCursor>(leaves.size()) {
            @Override
            protected boolean lessThan(TermsCursor a, TermsCursor b) {
                try {
                    int c = a.termsEnum.term().compareTo(b.termsEnum.term());
                    return c < 0 || (c == 0 && a.leaf < b.leaf);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
        for (int l = 0; l < leaves.size(); l++) {
            int start = bounds[l][range], end = bounds[l][range + 1];
            if (start < end) {
                TermsEnum te = termsEnum(leaves.get(l).reader(), field, set);
                te.seekExact(start);
                queue.add(new TermsCursor(l, te, start, end));
            }
        }
        BytesRefBuilder last = new BytesRefBuilder();
        int rank = -1;
        while (queue.size() > 0) {
            TermsCursor top = queue.top();
            BytesRef term = top.termsEnum.term();
            if (rank < 0 || !term.bytesEquals(last.get())) {
                rank++;
                last.copyBytes(term);
            }
            termRanks[top.leaf][top.ord] = rank;
            if (++top.ord < top.end) {
                top.termsEnum.next();
                queue.updateTop();
            } else {
                queue.pop();
            }
        }
        return rank + 1;
    }
}
