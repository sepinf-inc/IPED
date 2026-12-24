package iped.engine.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.ToIntFunction;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.FixedBitSet;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.roaringbitmap.RoaringBitmap;

import iped.data.IIPEDSource;
import iped.data.IItemId;
import iped.engine.data.ItemId;
import iped.engine.lucene.SlowCompositeReaderWrapper;

/**
 * The duplicates filter must keep the same results as the algorithm it
 * replaced: in result order, the first result of each hash, and every result
 * without hash or with an empty hash, in a multicase whose cases and segments
 * share hashes.
 */
public class HashDuplicatesFilterTest {

    private static final String HASH = "hash";

    private static final int ITEMS_PER_SEGMENT = 20000;

    // 3 cases: 3 segments, 3 segments the last without hashes, 1 without the
    // field at all
    private static DirectoryReader[] cases = new DirectoryReader[3];

    private static IndexReader multicase;

    @BeforeClass
    public static void setUp() throws IOException {
        Random random = new Random(1079);
        for (int c = 0; c < cases.length; c++) {
            ByteBuffersDirectory dir = new ByteBuffersDirectory();
            IndexWriterConfig config = new IndexWriterConfig(null);
            config.setMergePolicy(NoMergePolicy.INSTANCE);
            try (IndexWriter writer = new IndexWriter(dir, config)) {
                int segments = c == 2 ? 1 : 3;
                for (int s = 0; s < segments; s++) {
                    boolean withHashes = c == 0 || (c == 1 && s < 2);
                    for (int i = 0; i < ITEMS_PER_SEGMENT; i++) {
                        // like IPED: a content document without hash, then the item
                        Document content = new Document();
                        content.add(new NumericDocValuesField("content", i));
                        writer.addDocument(content);
                        Document item = new Document();
                        item.add(new NumericDocValuesField("id", i));
                        int r = random.nextInt(100);
                        if (withHashes && r >= 5) {
                            String hash;
                            if (r < 10) {
                                hash = "";
                            } else if (r < 30) {
                                hash = "unique" + c + "_" + s + "_" + i;
                            } else {
                                // shared by other items, segments and cases
                                hash = "hash" + random.nextInt(ITEMS_PER_SEGMENT / 2);
                            }
                            item.add(new SortedDocValuesField(HASH, new BytesRef(hash)));
                        }
                        writer.addDocument(item);
                    }
                    writer.commit();
                }
            }
            cases[c] = DirectoryReader.open(dir);
        }
        // like IPEDMultiSource
        multicase = new MultiReader(cases, false);
    }

    @AfterClass
    public static void tearDown() throws IOException {
        for (DirectoryReader reader : cases) {
            reader.close();
        }
    }

    /**
     * The replaced algorithm (DynamicDuplicateFilter): the global ords of the
     * composite reader's doc values, an ord seen once filters the next results with
     * it, except ord 0 when it is the empty hash.
     */
    private static FixedBitSet reference(IndexReader reader, int[] docs) throws IOException {
        SortedDocValues dv = SlowCompositeReaderWrapper.wrap(reader).getSortedDocValues(HASH);
        // the ord of every doc, read in doc order: the results can be in any order
        int[] ordOf = new int[reader.maxDoc()];
        Arrays.fill(ordOf, -1);
        boolean filterOrdZero = false;
        if (dv != null) {
            for (int d = dv.nextDoc(); d != DocIdSetIterator.NO_MORE_DOCS; d = dv.nextDoc()) {
                ordOf[d] = dv.ordValue();
            }
            filterOrdZero = dv.getValueCount() > 0 && dv.lookupOrd(0).length > 0;
        }
        BitSet ordSet = new BitSet();
        FixedBitSet keep = new FixedBitSet(docs.length);
        for (int i = 0; i < docs.length; i++) {
            int ord = ordOf[docs[i]];
            if (ord < 0 || !ordSet.get(ord)) {
                keep.set(i);
                if (ord > 0 || (ord == 0 && filterOrdZero)) {
                    ordSet.set(ord);
                }
            }
        }
        return keep;
    }

    private static void check(IndexReader reader, int[] docs) throws IOException {
        assertEquals(reference(reader, docs), HashDuplicatesFilter.keep(reader, HASH, docs.length, i -> docs[i]));
    }

    private static int[] range(int from, int to) {
        int[] docs = new int[to - from];
        for (int i = 0; i < docs.length; i++) {
            docs[i] = from + i;
        }
        return docs;
    }

    private static int[] subset(int maxDoc, double density, Random random) {
        return Arrays.stream(range(0, maxDoc)).filter(d -> random.nextDouble() < density).toArray();
    }

    @Test
    public void testAllDocsInDocOrder() throws IOException {
        int[] docs = range(0, multicase.maxDoc());
        check(multicase, docs);
        // the results really have duplicates, empty hashes and no hashes
        FixedBitSet keep = HashDuplicatesFilter.keep(multicase, HASH, docs.length, i -> docs[i]);
        assertTrue(keep.cardinality() < docs.length * 0.8);
        assertTrue(keep.cardinality() > docs.length / 2);
    }

    @Test
    public void testSubsetsInDocOrder() throws IOException {
        Random random = new Random(3112);
        for (double density : new double[] { 0.0001, 0.01, 0.2, 0.5, 0.9 }) {
            check(multicase, subset(multicase.maxDoc(), density, random));
        }
    }

    @Test
    public void testAnyOrder() throws IOException {
        Random random = new Random(3166);
        for (double density : new double[] { 0.01, 0.3, 1 }) {
            List<Integer> list = new ArrayList<>();
            for (int doc : subset(multicase.maxDoc(), density, random)) {
                list.add(doc);
            }
            Collections.shuffle(list, random);
            // a result twice is a duplicate of itself
            list.add(list.get(list.size() / 2));
            check(multicase, list.stream().mapToInt(Integer::intValue).toArray());
        }
    }

    @Test
    public void testSingleCase() throws IOException {
        check(cases[0], range(0, cases[0].maxDoc()));
    }

    @Test
    public void testWithoutHashes() throws IOException {
        // a case processed without hashes: nothing is a duplicate
        int[] docs = range(0, cases[2].maxDoc());
        FixedBitSet keep = HashDuplicatesFilter.keep(cases[2], HASH, docs.length, i -> docs[i]);
        assertEquals(docs.length, keep.cardinality());
        check(cases[2], docs);
    }

    @Test
    public void testNoResults() throws IOException {
        assertEquals(0, HashDuplicatesFilter.keep(multicase, HASH, 0, i -> i).length());
        IIPEDSource source = luceneIds(id -> id.getId());
        for (boolean parallel : new boolean[] { false, true }) {
            MultiSearchResult selected = HashDuplicatesFilter.select(source, new MultiSearchResult(),
                    new FixedBitSet(0), parallel);
            assertEquals(0, selected.getLength());
            assertTrue(selected.getDocIdBitSet().isEmpty());
        }
    }

    @Test
    public void testSmallExample() throws IOException {
        // h1, "", h1, no hash, "", h2, h2, h1
        ByteBuffersDirectory dir = new ByteBuffersDirectory();
        try (IndexWriter writer = new IndexWriter(dir, new IndexWriterConfig(null))) {
            for (String hash : new String[] { "h1", "", "h1", null, "", "h2", "h2", "h1" }) {
                Document doc = new Document();
                doc.add(new NumericDocValuesField("id", 0));
                if (hash != null) {
                    doc.add(new SortedDocValuesField(HASH, new BytesRef(hash)));
                }
                writer.addDocument(doc);
            }
        }
        try (DirectoryReader reader = DirectoryReader.open(dir)) {
            int[] docs = range(0, reader.maxDoc());
            FixedBitSet keep = HashDuplicatesFilter.keep(reader, HASH, docs.length, i -> docs[i]);
            List<Integer> kept = new ArrayList<>();
            for (int i = 0; i < docs.length; i++) {
                if (keep.get(i)) {
                    kept.add(i);
                }
            }
            assertEquals(Arrays.asList(0, 1, 3, 4, 5), kept);
            check(reader, docs);
        }
    }

    @Test
    public void testRanksCachedPerReader() throws IOException {
        HashDuplicatesFilter.HashRanks ranks = HashDuplicatesFilter.getRanks(multicase, HASH);
        assertSame(ranks, HashDuplicatesFilter.getRanks(multicase, HASH));
        // a reopened case has another reader
        IndexReader other = new MultiReader(cases, false);
        assertNotSame(ranks, HashDuplicatesFilter.getRanks(other, HASH));
        // the empty hash sorts first
        assertEquals(0, ranks.emptyRank);
    }

    @Test
    public void testSelect() throws IOException {
        Random random = new Random(2543);
        int n = 200_000;
        IItemId[] ids = new IItemId[n];
        float[] scores = new float[n];
        for (int i = 0; i < n; i++) {
            ids[i] = new ItemId(random.nextInt(3), i);
            scores[i] = random.nextFloat();
        }
        // Lucene docs in result order, but not in the last results
        IIPEDSource source = luceneIds(
                id -> id.getId() < n - 1000 ? 3 * id.getId() + id.getSourceId() : (n - id.getId()) * 7);
        MultiSearchResult result = new MultiSearchResult(ids, scores);
        for (double density : new double[] { 0, 0.001, 0.5, 1 }) {
            FixedBitSet keep = new FixedBitSet(n);
            List<Integer> expected = new ArrayList<>();
            RoaringBitmap expectedDocs = new RoaringBitmap();
            for (int i = 0; i < n; i++) {
                if (random.nextDouble() < density) {
                    keep.set(i);
                    expected.add(i);
                    expectedDocs.add(source.getLuceneId(ids[i]));
                }
            }
            for (boolean parallel : new boolean[] { false, true }) {
                MultiSearchResult selected = HashDuplicatesFilter.select(source, result, keep, parallel);
                assertEquals(expected.size(), selected.getLength());
                for (int k = 0; k < expected.size(); k++) {
                    assertSame(ids[expected.get(k)], selected.getItem(k));
                    assertEquals(scores[expected.get(k)], selected.getScore(k), 0f);
                }
                assertSame(source, selected.getIPEDSource());
                assertEquals(expectedDocs, selected.getDocIdBitSet());
                // the search must not build it again
                RoaringBitmap docs = selected.getDocIdBitSet();
                selected.setIPEDSource(source);
                assertSame(docs, selected.getDocIdBitSet());
            }
        }
    }

    /** A source whose only method is the Lucene doc of an item. */
    private static IIPEDSource luceneIds(ToIntFunction<IItemId> luceneId) {
        return (IIPEDSource) Proxy.newProxyInstance(IIPEDSource.class.getClassLoader(),
                new Class<?>[] { IIPEDSource.class }, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getLuceneId":
                            if (args[0] instanceof IItemId) {
                                return luceneId.applyAsInt((IItemId) args[0]);
                            }
                            break;
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "toString":
                            return "source";
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
