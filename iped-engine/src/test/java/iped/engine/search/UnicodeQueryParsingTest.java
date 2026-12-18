package iped.engine.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.apache.lucene.index.Term;
import org.apache.lucene.queryparser.flexible.core.processors.QueryNodeProcessorPipeline;
import org.apache.lucene.queryparser.flexible.standard.StandardQueryParser;
import org.apache.lucene.queryparser.flexible.standard.processors.AnalyzerQueryNodeProcessor;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.junit.Test;

import iped.engine.lucene.analysis.AnalyzerVersion;
import iped.engine.lucene.analysis.StandardASCIIAnalyzer;
import iped.localization.LocalizedProperties;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.utils.Messages;

public class UnicodeQueryParsingTest {

    private static Query parse(String text) throws Exception {
        StandardASCIIAnalyzer analyzer = new StandardASCIIAnalyzer();
        analyzer.setConvertCharsToLower(true);
        analyzer.setConvertCharsToAscii(true);
        analyzer.setAnalyzerVersion(AnalyzerVersion.UNICODE);
        StandardQueryParser parser = new StandardQueryParser(analyzer);
        parser.setAllowLeadingWildcard(true);
        QueryNodeProcessorPipeline pipeline = (QueryNodeProcessorPipeline) parser.getQueryNodeProcessor();
        for (int i = 0; i < pipeline.size(); i++) {
            if (pipeline.get(i) instanceof AnalyzerQueryNodeProcessor) {
                pipeline.add(i, new ClusterScriptPhraseQueryNodeProcessor());
                break;
            }
        }
        return parser.parse(text, "content");
    }

    @Test
    public void testScriptsWithoutSpacesBecomePhrases() throws Exception {
        Query query = parse("杂志");
        assertTrue(query instanceof PhraseQuery);
        assertEquals("content:\"杂 志\"", query.toString());
        assertEquals("content:\"ส วั ส ดี\"", parse("สวัสดี").toString());
        assertEquals("content:\"이 름\"", parse("이름").toString());
        // the wildcard workaround needed by legacy cases still works
        assertEquals("content:\"杂 志\"", parse("*杂志*").toString());
    }

    @Test
    public void testOtherScriptsAreSingleTerms() throws Exception {
        assertTrue(parse("Москве") instanceof TermQuery);
        assertEquals("content:בראשית", parse("בְּרֵאשִׁית").toString());
        assertEquals("content:تقرا", parse("تُقرأ").toString());
        assertEquals("content:моск*", parse("Моск*").toString());
    }

    @Test
    public void testLocalizedBooleanTerms() throws Exception {
        QueryBuilder builder = new QueryBuilder(null);
        String deleted = LocalizedProperties.getLocalizedField(BasicProps.DELETED);
        String yes = Messages.getString("Boolean.True");
        String no = Messages.getString("Boolean.False");
        assertEquals(parse("deleted:true"), builder.rewriteQuery(parse(deleted + ":" + yes)));
        assertEquals(parse("deleted:false"), builder.rewriteQuery(parse(deleted + ":\"" + no + "\"")));
        assertEquals(parse("deleted:true AND isDir:false"),
                builder.rewriteQuery(parse(deleted + ":" + yes + " AND isDir:" + no)));
        assertEquals(parse("deleted:false"), builder.rewriteQuery(parse("deleted:false")));
        assertEquals(parse("name:نعم"), builder.rewriteQuery(parse("name:نعم")));
        assertEquals(parse("لا"), builder.rewriteQuery(parse("لا")));

        String edited = ExtraProperties.COMMUNICATION_IS_EDITED.getName();
        assertEquals(new TermQuery(new Term(edited, "true")),
                builder.rewriteQuery(new TermQuery(new Term(edited, yes))));
    }

    @Test
    public void testLocalizedMetadataFields() throws Exception {
        QueryBuilder builder = new QueryBuilder(null);
        for (String field : new String[] { "parentId", "image:Height", "image:Exif SubIFD:Date/Time Original",
                "Message-Subject", "Communication:Date", "common:dc:title", "pdf:docinfo:creator" }) {
            String label = LocalizedProperties.getLocalizedField(field);
            assertEquals(field, LocalizedProperties.getNonLocalizedField(label));
            String escaped = org.apache.lucene.queryparser.classic.QueryParserBase.escape(label).replace(" ", "\\ ");
            assertEquals(new TermQuery(new Term(field, "sample")), builder.rewriteQuery(parse(escaped + ":sample")));
        }
        String event = LocalizedProperties.getLocalizedField("Communication:Date");
        assertEquals(event.equals("Communication:Date") ? "communication:date" : event,
                LocalizedProperties.getLocalizedTimeEvent("communication:date"));
    }

    @Test
    public void testFoldedQuerySyntaxIsReplaced() {
        assertEquals("这是什么 ", QueryBuilder.replaceFoldedQuerySyntax("这是什么？"));
        assertEquals("王明 这是什么", QueryBuilder.replaceFoldedQuerySyntax("王明：这是什么"));
        assertEquals(" 这是书 ", QueryBuilder.replaceFoldedQuerySyntax("（这是书）"));
        assertEquals("Lisboa   Porto", QueryBuilder.replaceFoldedQuerySyntax("Lisboa – Porto"));
        // typographic quotes are kept, they are used as phrase quotes
        assertEquals("“foo bar”", QueryBuilder.replaceFoldedQuerySyntax("“foo bar”"));
        assertEquals("plain ascii: a?b*", QueryBuilder.replaceFoldedQuerySyntax("plain ascii: a?b*"));
    }
}
