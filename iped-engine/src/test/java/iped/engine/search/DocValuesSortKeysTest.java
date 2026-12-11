package iped.engine.search;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.SortedNumericDocValuesField;
import org.apache.lucene.document.SortedSetDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.MultiDocValues;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.OrdinalMap;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.SortedNumericDocValues;
import org.apache.lucene.index.SortedSetDocValues;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.engine.search.DocValuesSortKeys.DocRanks;
import iped.engine.search.DocValuesSortKeys.Type;
import iped.engine.task.index.IndexItem;
import iped.properties.ExtraProperties;

/**
 * Checks that document ranks sort documents exactly like the comparator the
 * result table used (RowComparator): missing values first, multivalued fields
 * value by value with a shorter list first.
 */
public class DocValuesSortKeysTest {

    private static final String GEO_FIELD = IndexItem.GEO_SSDV_PREFIX + ExtraProperties.LOCATIONS;

    private static DirectoryReader[] cases = new DirectoryReader[2];
    private static IndexReader multiCase;

    @BeforeClass
    public static void setUp() throws IOException {
        Random random = new Random(1079);
        String[] namePool = new String[5000];
        for (int i = 0; i < namePool.length; i++) {
            namePool[i] = randomString(random);
        }
        // two cases with several segments each, the last one without values
        int[][] segmentSizes = { { 3000, 2600, 2900, 400 }, { 2500, 3100, 200 } };
        for (int c = 0; c < cases.length; c++) {
            ByteBuffersDirectory dir = new ByteBuffersDirectory();
            IndexWriterConfig config = new IndexWriterConfig(null);
            config.setMergePolicy(NoMergePolicy.INSTANCE);
            try (IndexWriter writer = new IndexWriter(dir, config)) {
                int[] sizes = segmentSizes[c];
                for (int s = 0; s < sizes.length; s++) {
                    boolean empty = s == sizes.length - 1;
                    for (int i = 0; i < sizes[s]; i++) {
                        writer.addDocument(empty ? emptyDoc() : randomDoc(random, namePool));
                    }
                    writer.commit();
                }
            }
            cases[c] = DirectoryReader.open(dir);
            assertEquals(segmentSizes[c].length, cases[c].leaves().size());
        }
        multiCase = new MultiReader(cases, false);
    }

    @AfterClass
    public static void tearDown() throws IOException {
        for (DirectoryReader reader : cases) {
            reader.close();
        }
    }

    private static String randomString(Random random) {
        char[] chars = new char[1 + random.nextInt(12)];
        for (int i = 0; i < chars.length; i++) {
            int r = random.nextInt(40);
            // some non ASCII chars, whose UTF-8 bytes sort after ASCII
            chars[i] = r < 26 ? (char) ('a' + r)
                    : r < 36 ? (char) ('0' + r - 26) : r == 36 ? 'é' : r == 37 ? 'ж' : r == 38 ? ' ' : '中';
        }
        return new String(chars);
    }

    private static Document emptyDoc() {
        Document doc = new Document();
        doc.add(new StringField("other", "x", Store.NO));
        return doc;
    }

    private static int docCount;

    private static Document randomDoc(Random random, String[] namePool) {
        Document doc = new Document();
        // long tuples: shared prefixes of different depths, equal tuples,
        // tuples that are prefixes of others and one document with 700 values
        int n = docCount++;
        int longTuple = n == 1234 ? 700 : n % 7 == 0 ? 20 + n % 40 : 0;
        for (int i = 0; i < longTuple; i++) {
            doc.add(new SortedSetDocValuesField("recipients", new BytesRef(String.format("p%04d", i))));
        }
        if (longTuple > 0 && n % 3 == 0) {
            doc.add(new SortedSetDocValuesField("recipients", new BytesRef("r" + random.nextInt(5))));
        }
        for (int i = longTuple == 0 ? random.nextInt(4) : 0; i > 0; i--) {
            doc.add(new SortedSetDocValuesField("recipients", new BytesRef("r" + random.nextInt(100000))));
        }
        if (random.nextInt(10) > 0) {
            String name = random.nextInt(3) == 0 ? namePool[random.nextInt(namePool.length)]
                    : randomString(random) + random.nextInt(100000);
            doc.add(new SortedDocValuesField("name", new BytesRef(name)));
        }
        if (random.nextInt(10) > 0) {
            long length = random.nextInt(4) == 0 ? random.nextInt(50) - 10 : random.nextLong() >> random.nextInt(60);
            doc.add(new NumericDocValuesField("length", length));
        }
        if (random.nextInt(50) == 0) {
            doc.add(new SortedDocValuesField("sparse", new BytesRef(namePool[random.nextInt(100)])));
        }
        for (int i = random.nextInt(4); i > 0; i--) {
            doc.add(new SortedSetDocValuesField("tags", new BytesRef("tag" + random.nextInt(30))));
        }
        for (int i = random.nextInt(5); i > 0; i--) {
            doc.add(new SortedSetDocValuesField("dates", new BytesRef("2026-" + random.nextInt(20000))));
        }
        if (random.nextBoolean()) {
            doc.add(new SortedSetDocValuesField("single", new BytesRef(namePool[random.nextInt(namePool.length)])));
        }
        for (int i = random.nextInt(4); i > 0; i--) {
            doc.add(new SortedNumericDocValuesField("nums",
                    random.nextInt() - (long) Integer.MAX_VALUE * random.nextInt(3)));
        }
        for (int i = random.nextInt(3); i > 0; i--) {
            doc.add(new SortedNumericDocValuesField("smallnums", random.nextInt(10)));
        }
        for (int i = random.nextInt(3); i > 0; i--) {
            doc.add(new SortedSetDocValuesField(GEO_FIELD,
                    new BytesRef(random.nextInt(90) + ";" + random.nextInt(180))));
        }
        return doc;
    }

    // ---------------------------------------------------------------------
    // Reference: the values of each document and RowComparator's order
    // ---------------------------------------------------------------------

    /** Values of a field per document: BytesRef, Long, BytesRef[] or long[]. */
    private static Object[] readValues(IndexReader reader, String field, Type type) throws IOException {
        Object[] values = new Object[reader.maxDoc()];
        for (LeafReaderContext ctx : reader.leaves()) {
            for (int d = 0; d < ctx.reader().maxDoc(); d++) {
                Object v = null;
                switch (type) {
                    case SORTED: {
                        SortedDocValues dv = ctx.reader().getSortedDocValues(field);
                        if (dv != null && dv.advanceExact(d)) {
                            v = BytesRef.deepCopyOf(dv.lookupOrd(dv.ordValue()));
                        }
                        break;
                    }
                    case NUMERIC: {
                        NumericDocValues dv = ctx.reader().getNumericDocValues(field);
                        v = dv != null && dv.advanceExact(d) ? dv.longValue() : Long.MIN_VALUE;
                        break;
                    }
                    case SORTED_SET: {
                        SortedSetDocValues dv = ctx.reader().getSortedSetDocValues(field);
                        BytesRef[] terms = new BytesRef[0];
                        if (dv != null && dv.advanceExact(d)) {
                            terms = new BytesRef[dv.docValueCount()];
                            for (int i = 0; i < terms.length; i++) {
                                terms[i] = BytesRef.deepCopyOf(dv.lookupOrd(dv.nextOrd()));
                            }
                        }
                        v = terms;
                        break;
                    }
                    case SORTED_NUMERIC: {
                        SortedNumericDocValues dv = ctx.reader().getSortedNumericDocValues(field);
                        long[] nums = new long[0];
                        if (dv != null && dv.advanceExact(d)) {
                            nums = new long[dv.docValueCount()];
                            for (int i = 0; i < nums.length; i++) {
                                nums[i] = dv.nextValue();
                            }
                        }
                        v = nums;
                        break;
                    }
                    default:
                        throw new IllegalArgumentException();
                }
                values[ctx.docBase + d] = v;
            }
        }
        return values;
    }

    /** RowComparator's order; termRank maps terms when not null. */
    private static Comparator<Object> rowComparatorOrder(Type type, Map<BytesRef, Integer> termRank) {
        switch (type) {
            case SORTED:
                return (a, b) -> a == null ? (b == null ? 0 : -1)
                        : b == null ? 1 : ((BytesRef) a).compareTo((BytesRef) b);
            case NUMERIC:
                return (a, b) -> Long.compare((Long) a, (Long) b);
            case SORTED_SET:
                return (a, b) -> {
                    BytesRef[] x = (BytesRef[]) a, y = (BytesRef[]) b;
                    for (int i = 0; i < Math.min(x.length, y.length); i++) {
                        int c = termRank == null ? x[i].compareTo(y[i])
                                : Integer.compare(termRank.get(x[i]), termRank.get(y[i]));
                        if (c != 0) {
                            return c;
                        }
                    }
                    return Integer.compare(x.length, y.length);
                };
            case SORTED_NUMERIC:
                return (a, b) -> {
                    long[] x = (long[]) a, y = (long[]) b;
                    for (int i = 0; i < Math.min(x.length, y.length); i++) {
                        int c = Long.compare(x[i], y[i]);
                        if (c != 0) {
                            return c;
                        }
                    }
                    return Integer.compare(x.length, y.length);
                };
            default:
                throw new IllegalArgumentException();
        }
    }

    /** Asserts that ranks order the docs exactly like the comparator. */
    private static void assertSameOrder(Object[] values, int[] docs, int[] ranks, Comparator<Object> order,
            String what) {
        Integer[] sorted = new Integer[docs.length];
        for (int i = 0; i < docs.length; i++) {
            sorted[i] = i;
        }
        Arrays.sort(sorted, (a, b) -> order.compare(values[docs[a]], values[docs[b]]));
        int distinct = 1;
        for (int i = 1; i < sorted.length; i++) {
            int a = sorted[i - 1], b = sorted[i];
            int c = order.compare(values[docs[a]], values[docs[b]]);
            if (c == 0) {
                assertEquals(what + ": equal values, docs " + docs[a] + " and " + docs[b], ranks[a], ranks[b]);
            } else {
                assertTrue(what + ": docs " + docs[a] + " < " + docs[b], ranks[a] < ranks[b]);
                distinct++;
            }
        }
        assertTrue(what + ": too few distinct values to be a test", distinct > 2);
    }

    private static int[] allDocs(IndexReader reader) {
        int[] docs = new int[reader.maxDoc()];
        for (int i = 0; i < docs.length; i++) {
            docs[i] = i;
        }
        return docs;
    }

    private static int[] randomDocs(IndexReader reader, int n, long seed) {
        Random random = new Random(seed);
        int[] docs = new int[n];
        for (int i = 0; i < n; i++) {
            docs[i] = random.nextInt(reader.maxDoc());
        }
        return docs;
    }

    private void checkField(IndexReader reader, String field, String dvField, Type type) throws IOException {
        assertEquals(type, DocValuesSortKeys.getType(reader, field));
        Object[] values = readValues(reader, dvField, type);
        Comparator<Object> order = rowComparatorOrder(type, null);

        DocRanks docRanks = DocValuesSortKeys.loadDocRanks(reader, field);
        assertEquals(reader.maxDoc(), docRanks.size());
        int[] docs = allDocs(reader);
        assertSameOrder(values, docs, docRanks.get(docs), order, field + " all docs");

        // a small result set, in random order, with repeated docs
        int[] someDocs = randomDocs(reader, 700, field.hashCode());
        assertSameOrder(values, someDocs, docRanks.get(someDocs), order, field + " doc ranks of some docs");
        int[] ranks = DocValuesSortKeys.getRanks(reader, field, someDocs);
        assertSameOrder(values, someDocs, ranks, order, field + " ranks of some docs only");
    }

    @Test
    public void testSorted() throws IOException {
        checkField(multiCase, "name", "name", Type.SORTED);
        checkField(cases[0], "name", "name", Type.SORTED);
    }

    @Test
    public void testSparseSorted() throws IOException {
        checkField(multiCase, "sparse", "sparse", Type.SORTED);
    }

    @Test
    public void testNumeric() throws IOException {
        checkField(multiCase, "length", "length", Type.NUMERIC);
        checkField(cases[1], "length", "length", Type.NUMERIC);
    }

    @Test
    public void testSortedSetFewValues() throws IOException {
        // few distinct values: ranked as mixed radix numbers
        checkField(multiCase, "tags", "tags", Type.SORTED_SET);
        checkField(multiCase, "single", "single", Type.SORTED_SET);
    }

    @Test
    public void testSortedSetManyValues() throws IOException {
        // too many values for an int: ranked value by value
        checkField(multiCase, "dates", "dates", Type.SORTED_SET);
    }

    @Test
    public void testSortedSetLongTuples() throws IOException {
        // too many values for a mixed radix number: groups of tied documents are
        // refined value by value
        checkField(multiCase, "recipients", "recipients", Type.SORTED_SET);
    }

    @Test
    public void testSortedNumeric() throws IOException {
        checkField(multiCase, "nums", "nums", Type.SORTED_NUMERIC);
        checkField(multiCase, "smallnums", "smallnums", Type.SORTED_NUMERIC);
    }

    @Test
    public void testLocationsUseGeoField() throws IOException {
        checkField(multiCase, ExtraProperties.LOCATIONS, GEO_FIELD, Type.SORTED_SET);
    }

    @Test
    public void testMissingField() throws IOException {
        assertEquals(Type.NONE, DocValuesSortKeys.getType(multiCase, "nofield"));
        assertNull(DocValuesSortKeys.loadDocRanks(multiCase, "nofield"));
        assertNull(DocValuesSortKeys.getRanks(multiCase, "nofield", new int[] { 1, 2 }));
    }

    @Test
    public void testOrdMapping() throws IOException {
        // like localized categories: values sorted by a mapping of their ords,
        // some values mapped to the same rank
        SortedSetDocValues global = MultiDocValues.getSortedSetValues(multiCase, "tags");
        int[] mapping = new int[(int) global.getValueCount()];
        Map<BytesRef, Integer> termRank = new HashMap<>();
        for (int ord = 0; ord < mapping.length; ord++) {
            mapping[ord] = (mapping.length - ord) / 2;
            termRank.put(BytesRef.deepCopyOf(global.lookupOrd(ord)), mapping[ord]);
        }
        DocRanks docRanks = DocValuesSortKeys.loadDocRanks(multiCase, "tags", values -> mapping);
        Object[] values = readValues(multiCase, "tags", Type.SORTED_SET);
        int[] docs = allDocs(multiCase);
        assertSameOrder(values, docs, docRanks.get(docs), rowComparatorOrder(Type.SORTED_SET, termRank), "mapped tags");
    }

    @Test
    public void testTermRanksAreGlobalOrds() throws IOException {
        int[] numTerms = new int[1];
        int[][] termRanks = DocValuesSortKeys.getTermRanks(multiCase, "name", false, numTerms);
        OrdinalMap map = ((MultiDocValues.MultiSortedDocValues) MultiDocValues.getSortedValues(multiCase,
                "name")).mapping;
        assertEquals(map.getValueCount(), numTerms[0]);
        int checked = 0;
        for (int l = 0; l < termRanks.length; l++) {
            for (int ord = 0; ord < termRanks[l].length; ord++, checked++) {
                assertEquals("segment " + l + " ord " + ord, map.getGlobalOrds(l).get(ord), termRanks[l][ord]);
            }
        }
        assertTrue(checked > 10000);
        // the test must merge several ranges of terms
        assertTrue(Arrays.stream(termRanks).mapToInt(tr -> tr.length).max().getAsInt() > 2048);
    }

    @Test
    public void testSortRows() {
        Random random = new Random(42);
        int n = 20000;
        int[] k1 = new int[n], k2 = new int[n], k3 = new int[n];
        for (int i = 0; i < n; i++) {
            k1[i] = random.nextInt(20) - 10;
            k2[i] = random.nextInt(300);
            k3[i] = random.nextBoolean() ? Integer.MIN_VALUE
                    : random.nextBoolean() ? Integer.MAX_VALUE : random.nextInt();
        }
        int[][][] keySets = { { k1 }, { k2 }, { k1, k2 }, { k2, k1 }, { k3, k1 }, { k1, k3, k2 } };
        for (int[][] keys : keySets) {
            for (int mask = 0; mask < 1 << keys.length; mask++) {
                boolean[] desc = new boolean[keys.length];
                for (int k = 0; k < keys.length; k++) {
                    desc[k] = (mask & (1 << k)) != 0;
                }
                Integer[] expected = new Integer[n];
                for (int i = 0; i < n; i++) {
                    expected[i] = i;
                }
                // like ParallelRowSorter.compare(): key by key, then row order
                Arrays.sort(expected, (a, b) -> {
                    for (int k = 0; k < keys.length; k++) {
                        int c = Integer.compare(keys[k][a], keys[k][b]);
                        if (c != 0) {
                            return desc[k] ? -c : c;
                        }
                    }
                    return a - b;
                });
                int[] order = DocValuesSortKeys.sortRows(keys, desc);
                assertArrayEquals(Arrays.stream(expected).mapToInt(Integer::intValue).toArray(), order);
            }
        }
    }

    @Test
    public void testCancel() throws IOException {
        // the result table cancels sorting by interrupting its worker thread
        String[] fields = { "name", "length", "tags", "dates", "nums" };
        for (String field : fields) {
            Thread.currentThread().interrupt();
            try {
                DocValuesSortKeys.loadDocRanks(multiCase, field);
                throw new AssertionError("not canceled: " + field);
            } catch (CancellationException e) {
                // expected
            } finally {
                Thread.interrupted();
            }
        }
        Thread.currentThread().interrupt();
        try {
            DocValuesSortKeys.sortRows(new int[][] { { 3, 1, 2 } }, new boolean[1]);
            throw new AssertionError("not canceled");
        } catch (CancellationException e) {
            // expected
        } finally {
            Thread.interrupted();
        }
        // works again once the interrupted status is cleared
        assertNotNull(DocValuesSortKeys.loadDocRanks(multiCase, "name"));
    }

    @Test
    public void testDenseRanks() {
        long[] values = { 5, Long.MIN_VALUE, 5, -3, Long.MAX_VALUE, -3, 0 };
        assertArrayEquals(new int[] { 3, 0, 3, 1, 4, 1, 2 }, DocValuesSortKeys.denseRanks(values));
        String[] strings = { "b", null, "a", "b" };
        assertArrayEquals(new int[] { 2, 0, 1, 2 },
                DocValuesSortKeys.denseRanks(strings, Comparator.nullsFirst(Comparator.<String>naturalOrder())));
        // values the comparator finds equal get one rank, even if not equals()
        String[] mixedCase = { "b", "A", "a", "B", "c" };
        assertArrayEquals(new int[] { 1, 0, 0, 1, 2 },
                DocValuesSortKeys.denseRanks(mixedCase, String.CASE_INSENSITIVE_ORDER));
    }

    @Test
    public void testDenseRanksOfObjects() {
        Comparator<String> order = Comparator.nullsLast(Comparator.<String>naturalOrder());
        Random random = new Random(11);
        for (int distinct : new int[] { 1, 3, 50, 100_000 }) {
            String[] values = new String[200_000];
            for (int i = 0; i < values.length; i++) {
                values[i] = random.nextInt(20) == 0 ? null : "v" + random.nextInt(distinct);
            }
            // reference: positions of the values among the sorted distinct ones
            TreeSet<String> sorted = new TreeSet<>(order);
            sorted.addAll(Arrays.asList(values));
            Map<String, Integer> position = new HashMap<>();
            for (String value : sorted) {
                position.put(value, position.size());
            }
            int[] ranks = DocValuesSortKeys.denseRanks(values, order);
            for (int i = 0; i < values.length; i++) {
                assertEquals("value " + values[i], (int) position.get(values[i]), ranks[i]);
            }
        }
    }

    @Test
    public void testDenseRanksOfManyDistinctValues() {
        Random random = new Random(13);
        // arrays are distinct keys even when they hold the same values, like the
        // values of multivalued fields: mostly the shared empty array or not
        long[] empty = new long[0];
        Comparator<long[]> byValues = Arrays::compare;
        for (int emptyPercent : new int[] { 0, 99 }) {
            long[][] values = new long[20_000][];
            for (int i = 0; i < values.length; i++) {
                values[i] = random.nextInt(100) < emptyPercent ? empty
                        : new long[] { random.nextInt(3), random.nextInt(3) };
            }
            TreeSet<long[]> sorted = new TreeSet<>(byValues);
            sorted.addAll(Arrays.asList(values));
            int[] ranks = DocValuesSortKeys.denseRanks(values, byValues);
            for (int i = 0; i < values.length; i++) {
                assertEquals(sorted.headSet(values[i]).size(), ranks[i]);
            }
        }
        // many distinct values, equal for the comparator in groups
        String[] words = new String[20_000];
        for (int i = 0; i < words.length; i++) {
            String word = "w" + random.nextInt(300);
            words[i] = random.nextBoolean() ? word : word.toUpperCase();
        }
        TreeSet<String> sorted = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        sorted.addAll(Arrays.asList(words));
        int[] ranks = DocValuesSortKeys.denseRanks(words, String.CASE_INSENSITIVE_ORDER);
        for (int i = 0; i < words.length; i++) {
            assertEquals(words[i], sorted.headSet(words[i]).size(), ranks[i]);
        }
    }

    @Test
    public void testDistinctTermsSpanSegments() throws IOException {
        // sanity check of the test data: names repeat across segments
        TreeSet<BytesRef> seen = new TreeSet<>();
        List<Integer> repeated = new ArrayList<>();
        for (LeafReaderContext ctx : multiCase.leaves()) {
            SortedDocValues dv = ctx.reader().getSortedDocValues("name");
            if (dv == null) {
                continue;
            }
            int count = 0;
            for (int ord = 0; ord < dv.getValueCount(); ord++) {
                if (!seen.add(BytesRef.deepCopyOf(dv.lookupOrd(ord)))) {
                    count++;
                }
            }
            repeated.add(count);
        }
        assertNotNull(repeated);
        assertTrue(repeated.stream().mapToInt(Integer::intValue).sum() > 1000);
    }
}
