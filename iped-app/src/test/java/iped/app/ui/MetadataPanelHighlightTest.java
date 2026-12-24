package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.highlight.Highlighter;
import org.apache.lucene.search.highlight.SimpleHTMLFormatter;
import org.junit.Test;

import iped.engine.lucene.analysis.AnalyzerVersion;
import iped.engine.lucene.analysis.StandardASCIIAnalyzer;

public class MetadataPanelHighlightTest {

    @Test
    public void testValuesWithManyWordsAreHighlighted() throws Exception {
        for (int version : new int[] { AnalyzerVersion.LEGACY, AnalyzerVersion.UNICODE }) {
            assertHighlighted("Silva", "[Silva]", version);
            assertHighlighted("Maria Silva", "[Maria] [Silva]", version);
            assertHighlighted("john@mail.com", "[john]@[mail].[com]", version);
            assertHighlighted("john.smith@mail.com", "[john].[smith]@[mail].[com]", version);
            assertHighlighted("123.456.789-09", "[123].[456].[789]-[09]", version);
            assertHighlighted("john@mail.example.com.br", "[john]@[mail].[example].[com].[br]", version);
        }
    }

    @Test
    public void testValuesInOtherScriptsAreHighlighted() throws Exception {
        // one term for each character
        assertHighlighted("\u4e2d\u56fd \u94f6\u884c", "[\u4e2d][\u56fd] [\u94f6][\u884c]", AnalyzerVersion.UNICODE);
        assertHighlighted("Tokyo \u6771\u4eac 2024", "[Tokyo] [\u6771][\u4eac] [2024]", AnalyzerVersion.UNICODE);
        // combining marks belong to the term
        assertHighlighted("Sa\u0303o Joa\u0303o", "[Sa\u0303o] [Joa\u0303o]", AnalyzerVersion.UNICODE);
        assertHighlighted("\u0645\u064f\u062d\u064e\u0645\u0651\u064e\u062f \u0639\u064e\u0644\u0650\u064a\u0651",
                "[\u0645\u064f\u062d\u064e\u0645\u0651\u064e\u062f] [\u0639\u064e\u0644\u0650\u064a\u0651]",
                AnalyzerVersion.UNICODE);
        // emojis are terms
        assertHighlighted("Silva \ud83d\ude00 Lima", "[Silva] [\ud83d\ude00] [Lima]", AnalyzerVersion.UNICODE);
    }

    @Test
    public void testValueInTheMiddleOfTerms() throws Exception {
        String text = "abc123 456def";
        StandardASCIIAnalyzer analyzer = newAnalyzer(AnalyzerVersion.UNICODE);
        Query query = MetadataPanel.createHighlightQuery("123 456", analyzer);
        assertEquals("[abc123] [456def]", highlight(query, text, analyzer));
        assertNull(MetadataPanel.createHighlightQuery(" - ", analyzer));
    }

    @Test
    public void testValueWithTermsRemovedByTheAnalyzer() throws Exception {
        StandardASCIIAnalyzer analyzer = newAnalyzer(AnalyzerVersion.UNICODE);
        analyzer.setMaxTokenLength(8);
        String text = "See http://example.com/averylongterm/page2 there";
        Query query = MetadataPanel.createHighlightQuery("http://example.com/averylongterm/page2", analyzer);
        assertEquals("See [http]://[example].[com]/averylongterm/[page2] there", highlight(query, text, analyzer));
    }

    @Test
    public void testValueWithExtraCharsInTerms() throws Exception {
        StandardASCIIAnalyzer analyzer = newAnalyzer(AnalyzerVersion.UNICODE);
        analyzer.setExtraCharsToIndex(new int[] { '\\', '*' });
        Query query = MetadataPanel.createHighlightQuery("C:\\Users\\john", analyzer);
        assertEquals("at [C]:[\\Users\\john] there", highlight(query, "at C:\\Users\\john there", analyzer));
        query = MetadataPanel.createHighlightQuery("a*b", analyzer);
        assertEquals("only [a*b], not acb", highlight(query, "only a*b, not acb", analyzer));
    }

    private static void assertHighlighted(String value, String expected, int version) throws Exception {
        StandardASCIIAnalyzer analyzer = newAnalyzer(version);
        Query query = MetadataPanel.createHighlightQuery(value, analyzer);
        assertEquals("Some text " + expected + " and more",
                highlight(query, "Some text " + value + " and more", analyzer));
    }

    private static String highlight(Query query, String text, Analyzer analyzer) throws Exception {
        Highlighter highlighter = new Highlighter(new SimpleHTMLFormatter("[", "]"),
                TextHighlighter.newScorer(query, "content"));
        return highlighter.getBestFragment(analyzer, "content", text);
    }

    private static StandardASCIIAnalyzer newAnalyzer(int version) {
        StandardASCIIAnalyzer analyzer = new StandardASCIIAnalyzer();
        analyzer.setConvertCharsToLower(true);
        analyzer.setConvertCharsToAscii(true);
        analyzer.setAnalyzerVersion(version);
        return analyzer;
    }
}
