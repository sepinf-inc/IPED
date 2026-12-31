package iped.engine.search;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.lucene.analysis.core.WhitespaceAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Collector;
import org.apache.lucene.search.ConstantScoreScorer;
import org.apache.lucene.search.ConstantScoreWeight;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.QueryVisitor;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.ScorerSupplier;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TwoPhaseIterator;
import org.apache.lucene.search.Weight;
import org.apache.lucene.search.join.QueryBitSetProducer;
import org.apache.lucene.search.join.ScoreMode;
import org.apache.lucene.search.join.ToParentBlockJoinQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

public class IPEDSearcherTest {

    private static final int SEGMENTS = 30;
    private static final int DOCS = SEGMENTS * 100;
    private static final int DELETED = 50;

    private static DirectoryReader reader;
    private static ExecutorService threads;
    private static IndexSearcher searcher;

    @BeforeClass
    public static void setUp() throws IOException {
        String[] words = { "casa", "carro", "rua", "de", "que", "documento" };
        Random random = new Random(1);
        ByteBuffersDirectory dir = new ByteBuffersDirectory();
        IndexWriterConfig config = new IndexWriterConfig(new WhitespaceAnalyzer()).setMergePolicy(NoMergePolicy.INSTANCE);
        try (IndexWriter writer = new IndexWriter(dir, config)) {
            for (int i = 0; i < DOCS; i++) {
                StringBuilder text = new StringBuilder();
                for (int j = random.nextInt(20); j >= 0; j--) {
                    text.append(words[(int) (words.length * random.nextDouble() * random.nextDouble())]).append(' ');
                }
                String name = String.format("%05d", random.nextInt(100000));
                Document doc = new Document();
                doc.add(new TextField("content", text.toString(), Store.NO));
                doc.add(new StringField("id", String.valueOf(i), Store.NO));
                doc.add(new SortedDocValuesField("name", new BytesRef(name)));
                writer.addDocument(doc);
                if ((i + 1) % (DOCS / SEGMENTS) == 0) {
                    writer.commit();
                }
            }
            for (int i = 0; i < DELETED; i++) {
                writer.deleteDocuments(new Term("id", String.valueOf(i * 7)));
            }
        }
        reader = DirectoryReader.open(dir);
        assertEquals(SEGMENTS, reader.leaves().size());
        assertEquals(DOCS - DELETED, reader.numDocs());
        threads = Executors.newFixedThreadPool(4);
        // one task for each segment, so they end in any order
        searcher = new IndexSearcher(reader, threads) {
            @Override
            protected LeafSlice[] slices(List<LeafReaderContext> leaves) {
                return slices(leaves, 1, 1, false);
            }
        };
    }

    @AfterClass
    public static void tearDown() throws IOException {
        reader.close();
        threads.shutdown();
    }

    private static Query term(String word) {
        return new TermQuery(new Term("content", word));
    }

    private static Query[] queries() {
        return new Query[] { new MatchAllDocsQuery(), new MatchNoDocsQuery(), term("casa"), term("documento"),
                term("missing"), new PrefixQuery(new Term("content", "ca")), new PhraseQuery(2, "content", "de", "casa"),
                new BooleanQuery.Builder().add(term("casa"), Occur.SHOULD).add(term("rua"), Occur.SHOULD)
                        .add(term("que"), Occur.MUST_NOT).build() };
    }

    private static LuceneSearchResult search(IndexSearcher searcher, Query query, int maxSizeToScore) throws IOException {
        return new IPEDSearcher(null, query).search(searcher, query, maxSizeToScore);
    }

    private static void assertSameAsLucene(Query query, Sort sort, LuceneSearchResult result) throws IOException {
        assertSameAsLucene(searcher, query, sort, result);
    }

    private static void assertSameAsLucene(IndexSearcher searcher, Query query, Sort sort, LuceneSearchResult result)
            throws IOException {
        ScoreDoc[] expected = searcher.search(query, searcher.getIndexReader().maxDoc(), sort, true).scoreDocs;
        assertEquals(expected.length, result.getLength());
        for (int i = 0; i < expected.length; i++) {
            assertEquals(query.toString(), expected[i].doc, result.getLuceneIds()[i]);
            assertEquals(query.toString(), expected[i].score, result.getScores()[i], 0);
        }
    }

    @Test
    public void testSameItemsAndScoresOfTheSortedSearch() throws IOException {
        for (Query query : queries()) {
            assertSameAsLucene(query, new Sort(SortField.FIELD_DOC), search(searcher, query, DOCS));
            // without threads
            assertSameAsLucene(query, new Sort(SortField.FIELD_DOC), search(new IndexSearcher(reader), query, DOCS));
        }
        assertEquals(DOCS - DELETED, search(searcher, new MatchAllDocsQuery(), DOCS).getLength());
    }

    /**
     * As in the index of a case, the text of an item is in other docs, before the
     * one with its properties, which is the item found by the searches.
     */
    @Test
    public void testItemsFoundByTheirText() throws IOException {
        int items = 5000;
        ByteBuffersDirectory dir = new ByteBuffersDirectory();
        IndexWriterConfig config = new IndexWriterConfig(new WhitespaceAnalyzer()).setMergePolicy(NoMergePolicy.INSTANCE);
        Query item = new TermQuery(new Term("item", "true"));
        try (IndexWriter writer = new IndexWriter(dir, config)) {
            for (int i = 0; i < items; i++) {
                List<Document> docs = new ArrayList<>();
                for (int j = 0; j < 2; j++) {
                    Document text = new Document();
                    text.add(new TextField("content", i % 3 == 0 ? "casa casa rua" : i % 3 == 1 ? "casa" : "rua", Store.NO));
                    docs.add(text);
                }
                Document properties = new Document();
                properties.add(new StringField("item", "true", Store.NO));
                properties.add(new StringField("type", i % 5 == 0 ? "txt" : "pdf", Store.NO));
                properties.add(new StringField("evidence", i % 7 == 0 ? "removed" : "kept", Store.NO));
                docs.add(properties);
                writer.addDocuments(docs);
            }
            Query casa = new ToParentBlockJoinQuery(term("casa"), new QueryBitSetProducer(item), ScoreMode.Total);
            Query rua = new ToParentBlockJoinQuery(term("rua"), new QueryBitSetProducer(item), ScoreMode.Total);
            Query any = new ToParentBlockJoinQuery(new PrefixQuery(new Term("content", "")), new QueryBitSetProducer(item),
                    ScoreMode.Total);
            Query txt = new TermQuery(new Term("type", "txt"));
            Query[] queries = { casa, not(casa, txt), not(casa, rua), not(txt, casa), not(not(casa, rua), txt), not(any, txt),
                    new BooleanQuery.Builder().add(casa, Occur.SHOULD).add(rua, Occur.SHOULD).add(txt, Occur.MUST_NOT).build() };

            // the second time without the items of an evidence, whose text is not deleted
            for (int removed = 0; removed < 2; removed++) {
                if (removed == 1) {
                    writer.deleteDocuments(new Term("evidence", "removed"));
                }
                writer.commit();
                try (DirectoryReader reader = DirectoryReader.open(dir)) {
                    assertEquals(removed == 1, reader.hasDeletions());
                    IndexSearcher searcher = new IndexSearcher(reader);
                    for (Query query : queries) {
                        for (int limit : new int[] { reader.maxDoc(), items }) {
                            LuceneSearchResult result = search(searcher, query, limit);
                            assertTrue(result.getLength() > 0);
                            assertSameAsLucene(searcher, query, new Sort(SortField.FIELD_DOC), result);
                        }
                    }
                }
            }
        }
    }

    private static Query not(Query query, Query excluded) {
        return new BooleanQuery.Builder().add(query, Occur.MUST).add(excluded, Occur.MUST_NOT).build();
    }

    @Test
    public void testScoresOnlyUpToTheLimit() throws IOException {
        for (Query query : queries()) {
            LuceneSearchResult scored = search(searcher, query, DOCS);
            int hits = scored.getLength();
            // the index is larger than the limit, but not the result
            if (hits > 0 && hits < DOCS - DELETED) {
                assertSameAsLucene(query, new Sort(SortField.FIELD_DOC), search(searcher, query, hits));
            }
            if (hits > 1) {
                LuceneSearchResult large = search(searcher, query, hits - 1);
                assertArrayEquals(scored.getLuceneIds(), large.getLuceneIds());
                assertArrayEquals(new float[hits], large.getScores(), 0);
            }
        }
    }

    @Test
    public void testNoScoring() throws IOException {
        for (Query query : queries()) {
            LuceneSearchResult scored = search(searcher, query, DOCS);
            IPEDSearcher noScoring = new IPEDSearcher(null, query);
            noScoring.setNoScoring(true);
            LuceneSearchResult result = noScoring.search(searcher, query, DOCS);
            assertArrayEquals(scored.getLuceneIds(), result.getLuceneIds());
            assertArrayEquals(new float[scored.getLength()], result.getScores(), 0);
        }
    }

    @Test
    public void testSortedByField() throws IOException {
        Sort sort = new Sort(new SortField("name", SortField.Type.STRING));
        for (int limit : new int[] { DOCS, DOCS - DELETED }) {
            for (Query query : queries()) {
                assertSameAsLucene(query, sort, new IPEDSearcher(null, query, "name").search(searcher, query, limit));
            }
        }
    }

    /**
     * Finds only 2 docs, but checks all the docs of the index one by one, as a
     * phrase of frequent words does.
     */
    private static class SlowQuery extends Query {

        private final AtomicInteger checked = new AtomicInteger();

        @Override
        public Weight createWeight(IndexSearcher searcher, org.apache.lucene.search.ScoreMode scoreMode, float boost)
                throws IOException {
            return new ConstantScoreWeight(this, boost) {
                @Override
                public ScorerSupplier scorerSupplier(LeafReaderContext context) {
                    DocIdSetIterator docs = DocIdSetIterator.all(context.reader().maxDoc());
                    TwoPhaseIterator check = new TwoPhaseIterator(docs) {
                        @Override
                        public boolean matches() {
                            checked.incrementAndGet();
                            int doc = context.docBase + docs.docID();
                            return doc == 302 || doc == 599;
                        }

                        @Override
                        public float matchCost() {
                            return 1;
                        }
                    };
                    return new DefaultScorerSupplier(new ConstantScoreScorer(score(), scoreMode, check));
                }

                @Override
                public boolean isCacheable(LeafReaderContext context) {
                    return false;
                }
            };
        }

        @Override
        public void visit(QueryVisitor visitor) {
        }

        @Override
        public String toString(String field) {
            return "slow";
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

    @Test
    public void testScoresOnlyTheItemsFound() throws IOException {
        int[] found = { 302, 599 };
        SlowQuery query = new SlowQuery();
        IPEDSearcher noScoring = new IPEDSearcher(null, query);
        noScoring.setNoScoring(true);
        assertArrayEquals(found, noScoring.search(searcher, query, DOCS).getLuceneIds());
        int checked = query.checked.getAndSet(0);

        LuceneSearchResult result = search(searcher, query, DOCS);
        assertArrayEquals(found, result.getLuceneIds());
        assertArrayEquals(new float[] { 1, 1 }, result.getScores(), 0);
        // the docs that were not found are not checked again
        assertEquals(checked + found.length, query.checked.get());
    }

    /**
     * If Lucene does not find the same items when it computes scores, as its
     * BulkScorer does, they must stay in the result, without score.
     */
    @Test
    public void testItemsNotFoundWithScores() throws IOException {
        Query query = new SlowQuery() {
            @Override
            public Weight createWeight(IndexSearcher searcher, org.apache.lucene.search.ScoreMode scoreMode, float boost)
                    throws IOException {
                return scoreMode.needsScores() ? new MatchNoDocsQuery().createWeight(searcher, scoreMode, boost)
                        : super.createWeight(searcher, scoreMode, boost);
            }
        };
        LuceneSearchResult result = search(searcher, query, DOCS);
        assertArrayEquals(new int[] { 302, 599 }, result.getLuceneIds());
        assertArrayEquals(new float[2], result.getScores(), 0);
    }

    /**
     * The last case is different from the other ones, with only one segment, so that
     * the items of a case are not taken for the ones of another.
     */
    @Test
    public void testSeveralCasesTogether() throws IOException {
        IndexReader lastCase = reader.leaves().get(5).reader();
        IndexReader cases = new MultiReader(new IndexReader[] { reader, reader, reader, lastCase }, false);
        IndexSearcher searcher = new IndexSearcher(cases, threads);
        for (Query query : queries()) {
            assertSameAsLucene(searcher, query, new Sort(SortField.FIELD_DOC), search(searcher, query, cases.maxDoc()));
        }
    }

    @Test
    public void testHasDocId() throws IOException {
        for (int limit : new int[] { DOCS, 1 }) {
            IPEDSearcher ipedSearcher = new IPEDSearcher(null, term("casa"));
            LuceneSearchResult result = ipedSearcher.search(searcher, term("casa"), limit);
            boolean[] found = new boolean[DOCS];
            for (int doc : result.getLuceneIds()) {
                found[doc] = true;
            }
            for (int doc = 0; doc < DOCS; doc++) {
                assertEquals(found[doc], ipedSearcher.hasDocId(doc));
            }
        }
    }

    @Test
    public void testCanceled() throws IOException {
        for (int limit : new int[] { DOCS, 1 }) {
            IPEDSearcher canceled = new IPEDSearcher(null, term("casa"));
            canceled.cancel();
            assertEquals(0, canceled.search(searcher, term("casa"), limit).getLength());
        }
    }

    @Test
    public void testCanceledWhileSearching() throws IOException {
        // while the items are searched, only the ones of the first segment were found
        LuceneSearchResult result = searchAndCancel(2);
        assertTrue(result.getLength() > 0);
        assertFalse(result.getLength() > DOCS / SEGMENTS);
        // while their scores are computed, all of them were already found
        result = searchAndCancel(SEGMENTS + 2);
        assertEquals(DOCS - DELETED, result.getLength());
        assertArrayEquals(new float[DOCS - DELETED], result.getScores(), 0);
    }

    private static LuceneSearchResult searchAndCancel(int segment) throws IOException {
        IPEDSearcher ipedSearcher = new IPEDSearcher(null, new MatchAllDocsQuery());
        int[] segments = { 0 };
        // in the current thread, canceled when the given segment starts
        IndexSearcher canceler = new IndexSearcher(reader) {
            @Override
            protected void searchLeaf(LeafReaderContext context, int min, int max, Weight weight, Collector collector)
                    throws IOException {
                if (++segments[0] == segment) {
                    ipedSearcher.cancel();
                }
                super.searchLeaf(context, min, max, weight, collector);
            }
        };
        LuceneSearchResult result = ipedSearcher.search(canceler, new MatchAllDocsQuery(), DOCS);
        assertEquals(segment, segments[0]);
        return result;
    }
}
