package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Collections;

import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.RegexpQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TermRangeQuery;
import org.apache.lucene.search.WildcardQuery;
import org.apache.lucene.search.highlight.Highlighter;
import org.apache.lucene.search.highlight.QueryScorer;
import org.apache.lucene.search.highlight.SimpleHTMLFormatter;
import org.junit.Test;

import iped.engine.lucene.analysis.AnalyzerVersion;
import iped.engine.lucene.analysis.StandardASCIIAnalyzer;
import iped.engine.search.SegmentRestrictedQuery;

public class TextHighlighterTest {

    @Test
    public void testHitsOfAMulticaseMixingAnalysisVersionsAreHighlighted() throws Exception {
        StandardASCIIAnalyzer analyzer = new StandardASCIIAnalyzer();
        analyzer.setConvertCharsToLower(true);
        analyzer.setConvertCharsToAscii(true);
        analyzer.setAnalyzerVersion(AnalyzerVersion.UNICODE);
        // what QueryBuilder makes of ёлка in a multicase of a legacy case and a new
        // one: the parse of each analysis, restricted to the cases indexed with it
        Query legacy = new TermQuery(new Term("content", "ёлка"));
        Query unicode = new TermQuery(new Term("content", "елка"));
        Query query = new BooleanQuery.Builder()
                .add(new SegmentRestrictedQuery(legacy, Collections.singleton("legacy case")), Occur.SHOULD)
                .add(new SegmentRestrictedQuery(unicode, Collections.singleton("new case")), Occur.SHOULD).build();
        String text = "Новогодняя ёлка в Москве";
        SimpleHTMLFormatter formatter = new SimpleHTMLFormatter("[", "]");

        // Lucene's own scorer finds no term in it
        Highlighter lucene = new Highlighter(formatter, new QueryScorer(query, "content"));
        assertNull(lucene.getBestFragment(analyzer, "content", text));

        Highlighter iped = new Highlighter(formatter, TextHighlighter.newScorer(query, "content"));
        assertEquals("Новогодняя [ёлка] в Москве", iped.getBestFragment(analyzer, "content", text));

        Query[] queries = { new PrefixQuery(new Term("content", "елк")),
                new WildcardQuery(new Term("content", "*лка")), new RegexpQuery(new Term("content", "елк[аи]")),
                TermRangeQuery.newStringRange("content", "ел", "ем", true, true) };
        for (Query q : queries) {
            query = new SegmentRestrictedQuery(q, Collections.singleton("new case"));
            iped = new Highlighter(formatter, TextHighlighter.newScorer(query, "content"));
            assertEquals("Новогодняя [ёлка] в Москве", iped.getBestFragment(analyzer, "content", text));
        }
    }
}
