package iped.engine.search;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.apache.lucene.analysis.core.WhitespaceAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Collector;
import org.apache.lucene.search.CollectorManager;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.search.TermQuery;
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
        ScoreDoc[] expected = searcher.search(query, DOCS, sort, true).scoreDocs;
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

    @Test
    public void testSearchesTheIndexOnlyOnceIfItIsSmall() throws IOException {
        int[] searches = { 0 };
        IndexSearcher counter = new IndexSearcher(reader) {
            @Override
            public <C extends Collector, T> T search(Query query, CollectorManager<C, T> manager) throws IOException {
                searches[0]++;
                return super.search(query, manager);
            }
        };
        search(counter, term("casa"), DOCS);
        assertEquals(1, searches[0]);
        // the items are counted before
        search(counter, term("casa"), DOCS - 1);
        assertEquals(3, searches[0]);
        // too many items to score
        search(counter, term("casa"), 1);
        assertEquals(4, searches[0]);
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
    public void testCanceledWhileScoring() throws IOException {
        IPEDSearcher ipedSearcher = new IPEDSearcher(null, new MatchAllDocsQuery());
        int[] segments = { 0 };
        // in the current thread, canceled when the second segment starts
        IndexSearcher canceler = new IndexSearcher(reader) {
            @Override
            protected void searchLeaf(LeafReaderContext context, int min, int max, org.apache.lucene.search.Weight weight,
                    Collector collector) throws IOException {
                if (++segments[0] == 2) {
                    ipedSearcher.cancel();
                }
                super.searchLeaf(context, min, max, weight, collector);
            }
        };
        LuceneSearchResult result = ipedSearcher.search(canceler, new MatchAllDocsQuery(), DOCS);
        assertEquals(2, segments[0]);
        assertTrue(result.getLength() > 0);
        assertFalse(result.getLength() > DOCS / SEGMENTS);
    }
}
