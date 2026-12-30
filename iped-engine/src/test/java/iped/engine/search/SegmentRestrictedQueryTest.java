package iped.engine.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.engine.lucene.analysis.AnalyzerVersion;
import iped.engine.lucene.analysis.StandardASCIIAnalyzer;
import iped.properties.BasicProps;

/**
 * A multicase with a legacy case and a case of the Unicode analysis, as
 * QueryBuilder searches it: the query is parsed with each analysis, and each
 * parse must only search the case indexed with that analysis.
 */
public class SegmentRestrictedQueryTest {

    private static final StandardASCIIAnalyzer[] analyzers = new StandardASCIIAnalyzer[2];
    private static final DirectoryReader[] readers = new DirectoryReader[2];
    private static IndexSearcher searcher;

    @BeforeClass
    public static void setUp() throws IOException {
        int[] versions = { AnalyzerVersion.LEGACY, AnalyzerVersion.UNICODE };
        int id = 0;
        for (int i = 0; i < 2; i++) {
            StandardASCIIAnalyzer analyzer = new StandardASCIIAnalyzer();
            analyzer.setConvertCharsToLower(true);
            analyzer.setConvertCharsToAscii(true);
            analyzer.setAnalyzerVersion(versions[i]);
            analyzers[i] = analyzer;
            ByteBuffersDirectory dir = new ByteBuffersDirectory();
            try (IndexWriter writer = new IndexWriter(dir, new IndexWriterConfig(analyzer))) {
                // documents A1 and B1 in the legacy case, A2 and B2 in the other one
                writer.addDocument(doc(id++, "A" + (i + 1), "Новогодняя ёлка в Москве"));
                writer.addDocument(doc(id++, "B" + (i + 1), "Новогодний праздник в Москве"));
            }
            readers[i] = DirectoryReader.open(dir);
        }
        searcher = new IndexSearcher(new MultiReader(readers));
    }

    @AfterClass
    public static void tearDown() throws IOException {
        searcher.getIndexReader().close();
    }

    private static Document doc(int id, String name, String content) {
        Document doc = new Document();
        doc.add(new IntPoint(BasicProps.ID, id));
        doc.add(new StoredField(BasicProps.NAME, name));
        doc.add(new TextField(BasicProps.CONTENT, content, Field.Store.NO));
        return doc;
    }

    /** @return the term of a word with the analysis of case i */
    private static Term term(int i, String word) throws IOException {
        try (TokenStream ts = analyzers[i].tokenStream(BasicProps.CONTENT, word)) {
            CharTermAttribute attribute = ts.addAttribute(CharTermAttribute.class);
            ts.reset();
            assertTrue(ts.incrementToken());
            Term term = new Term(BasicProps.CONTENT, attribute.toString());
            ts.end();
            return term;
        }
    }

    /**
     * @return what QueryBuilder makes of a negated clause: all documents but those
     *         matching it
     */
    private static Query negated(Query query) {
        return new BooleanQuery.Builder().add(new MatchAllDocsQuery(), Occur.SHOULD).add(query, Occur.MUST_NOT).build();
    }

    /**
     * @return the parses of the two analyses combined, each restricted to its case
     *         or not
     */
    private static Query combine(Query legacyParse, Query unicodeParse, boolean restricted) {
        Query[] parses = { legacyParse, unicodeParse };
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (int i = 0; i < 2; i++) {
            Query query = restricted
                    ? new SegmentRestrictedQuery(parses[i], SegmentRestrictedQuery.getSegmentKeys(readers[i]))
                    : parses[i];
            builder.add(query, Occur.SHOULD);
        }
        return builder.build();
    }

    private static String search(Query query) throws IOException {
        List<String> names = new ArrayList<>();
        for (ScoreDoc scoreDoc : searcher.search(query, 10).scoreDocs) {
            names.add(searcher.storedFields().document(scoreDoc.doc).get(BasicProps.NAME));
        }
        names.sort(null);
        assertEquals(names.size(), searcher.count(query));
        return names.toString();
    }

    @Test
    public void testTheAnalysesIndexDifferentTerms() throws IOException {
        // what the other tests rely on: only the Unicode analysis folds ё
        assertEquals("ёлка", term(0, "ёлка").text());
        assertEquals("елка", term(1, "ёлка").text());
    }

    @Test
    public void testNegatedTermExcludesItsDocumentsInEveryCase() throws IOException {
        Query legacy = negated(new TermQuery(term(0, "ёлка")));
        Query unicode = negated(new TermQuery(term(1, "ёлка")));
        // unrestricted, each parse lets through the documents of the other case
        assertEquals("[A1, A2, B1, B2]", search(combine(legacy, unicode, false)));
        assertEquals("[B1, B2]", search(combine(legacy, unicode, true)));
    }

    @Test
    public void testTermFindsItsDocumentsInEveryCase() throws IOException {
        Query legacy = new TermQuery(term(0, "ёлка"));
        Query unicode = new TermQuery(term(1, "ёлка"));
        assertEquals("[A1, A2]", search(combine(legacy, unicode, true)));
    }

    @Test
    public void testQueriesRewrittenBySearcherStayRestricted() throws IOException {
        Query legacy = new PrefixQuery(new Term(BasicProps.CONTENT, "ёл"));
        Query unicode = new PrefixQuery(new Term(BasicProps.CONTENT, "ел"));
        assertEquals("[A1, A2]", search(combine(legacy, unicode, true)));
        assertEquals("[B1, B2]", search(combine(negated(legacy), negated(unicode), true)));
    }

    @Test
    public void testQueryBuilderRewriteKeepsTheRestriction() throws IOException {
        Set<Object> keys = SegmentRestrictedQuery.getSegmentKeys(readers[1]);
        Query rewritten = new QueryBuilder(null).rewriteQuery(new SegmentRestrictedQuery(new MatchAllDocsQuery(), keys),
                false);
        assertTrue(rewritten instanceof SegmentRestrictedQuery);
        assertEquals(keys, ((SegmentRestrictedQuery) rewritten).getSegmentKeys());
        assertEquals(QueryBuilder.getMatchAllItemsQuery(), ((SegmentRestrictedQuery) rewritten).getQuery());
        assertEquals("[A2, B2]", search(rewritten));
    }

    @Test
    public void testEqualsAndHashCode() {
        Query term = new TermQuery(new Term(BasicProps.CONTENT, "елка"));
        Set<Object> keys = SegmentRestrictedQuery.getSegmentKeys(readers[1]);
        Query query = new SegmentRestrictedQuery(term, keys);
        assertEquals(query, new SegmentRestrictedQuery(term, keys));
        assertEquals(query.hashCode(), new SegmentRestrictedQuery(term, keys).hashCode());
        assertNotEquals(query, new SegmentRestrictedQuery(term, SegmentRestrictedQuery.getSegmentKeys(readers[0])));
        assertEquals(term.toString(), query.toString());
    }
}
