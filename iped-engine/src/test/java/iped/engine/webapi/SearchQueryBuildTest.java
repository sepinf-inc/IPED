package iped.engine.webapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

/**
 * Unit tests for {@link Search#buildStructuredQuery} (design 06c, feature F-2,
 * R5-2 rework after the PR #2961 review). The method is package-private on
 * purpose (testable without a server); these tests pin the composed Lucene
 * query for every filter combination, the leading-dot stripping of type, the
 * inclusive date range built exclusively from parsed LocalDate values over the
 * configurable dateField (allowlist modified/accessed/created, default
 * modified), the quote/escape behaviour (QueryBuilder.escape) and the
 * 400-mapped IllegalArgumentException contract for malformed dates, reversed
 * ranges and dateField values outside the allowlist. No HTTP server or index is
 * needed.
 */
public class SearchQueryBuildTest {

    // ---- no filters: byte-identical to the legacy behaviour (AC of 06c) ----

    @Test
    public void noFiltersReturnsQueryUnchanged() {
        assertEquals("trafico", Search.buildStructuredQuery("trafico", null, null, null, null, null, null));
    }

    @Test
    public void nullQueryWithoutFiltersIsEmpty() {
        assertEquals("", Search.buildStructuredQuery(null, null, null, null, null, null, null));
    }

    @Test
    public void slashReplacementStillAppliesWithoutFilters() {
        // legacy behaviour kept byte-identical: '/' -> '\/'
        assertEquals("a\\/b", Search.buildStructuredQuery("a/b", null, null, null, null, null, null));
    }

    // ---- category: single value, repeatable with OR, trimmed, blanks ignored ----

    @Test
    public void singleCategoryBuildsQuotedClause() {
        assertEquals("category:\"whatsapp\"",
                Search.buildStructuredQuery("", Collections.singletonList("whatsapp"), null, null, null, null, null));
    }

    @Test
    public void repeatedCategoriesAreOrGrouped() {
        assertEquals("(category:\"whatsapp\" OR category:\"email\")",
                Search.buildStructuredQuery("", Arrays.asList("whatsapp", "email"), null, null, null, null, null));
    }

    @Test
    public void categoryValuesAreTrimmed() {
        assertEquals("category:\"whatsapp\"", Search.buildStructuredQuery("", Collections.singletonList("  whatsapp  "),
                null, null, null, null, null));
    }

    @Test
    public void blankCategoryValuesAreIgnoredLeavingQueryAlone() {
        assertEquals("q1", Search.buildStructuredQuery("q1", Arrays.asList("", "   "), null, null, null, null, null));
    }

    // ---- contentType (exact value; '/' inside the value gets escaped) ----

    @Test
    public void contentTypeClauseEscapesSlash() {
        assertEquals("contentType:\"image\\/jpeg\"",
                Search.buildStructuredQuery("", null, Collections.singletonList("image/jpeg"), null, null, null, null));
    }

    // ---- type (R5-2, replaces ext): leading dot optional, repeatable with OR ----

    @Test
    public void typeStripsLeadingDot() {
        assertEquals("type:\"jpg\"",
                Search.buildStructuredQuery("", null, null, Collections.singletonList(".jpg"), null, null, null));
    }

    @Test
    public void typeWithoutDotIsEquivalent() {
        assertEquals("type:\"jpg\"",
                Search.buildStructuredQuery("", null, null, Collections.singletonList("jpg"), null, null, null));
    }

    @Test
    public void repeatedTypesAreOrGrouped() {
        assertEquals("(type:\"jpg\" OR type:\"hot\")",
                Search.buildStructuredQuery("", null, null, Arrays.asList(".jpg", "hot"), null, null, null));
    }

    // ---- dateFrom/dateTo on the default 'modified' field ----

    @Test
    public void dateRangeIsInclusiveOnModifiedField() {
        assertEquals("modified:[2024-01-02T00:00:00Z TO 2024-01-03T23:59:59Z]",
                Search.buildStructuredQuery("", null, null, null, null, "2024-01-02", "2024-01-03"));
    }

    @Test
    public void dateFromOnlyOpensUpperBound() {
        assertEquals("modified:[2024-01-02T00:00:00Z TO *]",
                Search.buildStructuredQuery("", null, null, null, null, "2024-01-02", null));
    }

    @Test
    public void dateToOnlyExcludesItemsWithoutDate() {
        // an open lower bound would match the empty value of items without the date
        assertEquals("modified:[0000-01-01T00:00:00Z TO 2024-01-02T23:59:59Z]",
                Search.buildStructuredQuery("", null, null, null, null, null, "2024-01-02"));
    }

    @Test
    public void sameDateFromAndToYieldsSingleDayRange() {
        assertEquals("modified:[2024-01-02T00:00:00Z TO 2024-01-02T23:59:59Z]",
                Search.buildStructuredQuery("", null, null, null, null, "2024-01-02", "2024-01-02"));
    }

    @Test
    public void blankDatesAreTreatedAsAbsent() {
        assertEquals("q", Search.buildStructuredQuery("q", null, null, null, null, "  ", ""));
    }

    @Test
    public void malformedDateFromThrowsIllegalArgumentNamingParam() {
        try {
            Search.buildStructuredQuery("", null, null, null, null, "02/01/2024", null);
            fail("expected IllegalArgumentException for malformed dateFrom");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("dateFrom"));
            assertTrue(e.getMessage(), e.getMessage().contains("YYYY-MM-DD"));
        }
    }

    @Test
    public void signedYearsAreRejected() {
        for (String date : new String[] { "+12024-01-01", "-0001-01-01" }) {
            try {
                Search.buildStructuredQuery("", null, null, null, null, date, null);
                fail("expected IllegalArgumentException for " + date);
            } catch (IllegalArgumentException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("dateFrom"));
            }
        }
    }

    @Test
    public void malformedDateToThrowsIllegalArgumentNamingParam() {
        try {
            Search.buildStructuredQuery("", null, null, null, null, null, "2024-13-01");
            fail("expected IllegalArgumentException for malformed dateTo");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("dateTo"));
        }
    }

    @Test
    public void reversedDateRangeThrowsIllegalArgument() {
        try {
            Search.buildStructuredQuery("", null, null, null, null, "2024-01-03", "2024-01-02");
            fail("expected IllegalArgumentException for reversed range");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("invalid range"));
        }
    }

    // ---- dateField (R5-2): configurable field, fixed allowlist, default modified
    // ----

    @Test
    public void dateFieldAccessedBuildsRangeOnAccessed() {
        assertEquals("accessed:[2024-01-02T00:00:00Z TO *]",
                Search.buildStructuredQuery("", null, null, null, "accessed", "2024-01-02", null));
    }

    @Test
    public void dateFieldCreatedBuildsRangeOnCreated() {
        assertEquals("created:[2024-01-02T00:00:00Z TO 2024-01-03T23:59:59Z]",
                Search.buildStructuredQuery("", null, null, null, "created", "2024-01-02", "2024-01-03"));
    }

    @Test
    public void dateFieldIsTrimmed() {
        assertEquals("accessed:[2024-01-02T00:00:00Z TO *]",
                Search.buildStructuredQuery("", null, null, null, "  accessed  ", "2024-01-02", null));
    }

    @Test
    public void blankDateFieldFallsBackToModified() {
        assertEquals("modified:[0000-01-01T00:00:00Z TO 2024-01-02T23:59:59Z]",
                Search.buildStructuredQuery("", null, null, null, "   ", null, "2024-01-02"));
    }

    @Test
    public void invalidDateFieldThrowsNamingParamAndAllowlist() {
        try {
            Search.buildStructuredQuery("", null, null, null, "banana", "2024-01-02", null);
            fail("expected IllegalArgumentException for dateField outside the allowlist");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("dateField"));
            assertTrue(e.getMessage(), e.getMessage().contains("banana"));
            assertTrue(e.getMessage(), e.getMessage().contains("modified, accessed, created"));
        }
    }

    @Test
    public void invalidDateFieldRejectedWithoutDateRange() {
        // the value is never silently ignored: 400 even without dateFrom/dateTo
        try {
            Search.buildStructuredQuery("q", null, null, null, "banana", null, null);
            fail("expected IllegalArgumentException for dateField outside the allowlist");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("dateField"));
        }
    }

    @Test
    public void dateFieldIsCaseSensitive() {
        try {
            Search.buildStructuredQuery("", null, null, null, "Modified", "2024-01-02", null);
            fail("expected IllegalArgumentException for non-lowercase dateField");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("dateField"));
        }
    }

    @Test
    public void resolveDateFieldDefaultsAndPassthrough() {
        assertEquals("modified", Search.resolveDateField(null));
        assertEquals("modified", Search.resolveDateField(""));
        assertEquals("modified", Search.resolveDateField("   "));
        assertEquals("accessed", Search.resolveDateField("accessed"));
        assertEquals("created", Search.resolveDateField("created"));
    }

    // ---- escaping: filter values never reach the query raw ----

    @Test
    public void doubleQuoteInsideFilterValueIsEscaped() {
        // QueryParserUtil.escape prefixes the quote with a backslash
        assertEquals("category:\"a\\\"b\"",
                Search.buildStructuredQuery("", Collections.singletonList("a\"b"), null, null, null, null, null));
    }

    @Test
    public void backslashInsideFilterValueIsEscaped() {
        assertEquals("category:\"a\\\\b\"",
                Search.buildStructuredQuery("", Collections.singletonList("a\\b"), null, null, null, null, null));
    }

    @Test
    public void typographicQuotesAreNormalizedThenEscaped() {
        // QueryBuilder.escape maps curved/other quotes to '"' before escaping
        assertEquals("category:\"a\\\"\\\"\\\"\\\"z\"", Search.buildStructuredQuery("",
                Collections.singletonList("a\u201C\u201D\u201E\uFF02z"), null, null, null, null, null));
    }

    // ---- full composition order: ( q ) AND category AND contentType AND type AND
    // date ----

    @Test
    public void allFiltersComposeInDocumentedOrder() {
        assertEquals(
                "( a ) AND category:\"w\" AND contentType:\"t\" AND type:\"e\""
                        + " AND modified:[2020-01-01T00:00:00Z TO *]",
                Search.buildStructuredQuery("a", Collections.singletonList("w"), Collections.singletonList("t"),
                        Collections.singletonList(".e"), null, "2020-01-01", null));
    }

    @Test
    public void compositionUsesSelectedDateField() {
        assertEquals("( a ) AND contentType:\"t\" AND accessed:[2020-01-01T00:00:00Z TO 2020-12-31T23:59:59Z]",
                Search.buildStructuredQuery("a", null, Collections.singletonList("t"), null, "accessed", "2020-01-01",
                        "2020-12-31"));
    }

    @Test
    public void blankQueryIsNotWrappedWhenFiltersExist() {
        assertEquals("category:\"w\"",
                Search.buildStructuredQuery("   ", Collections.singletonList("w"), null, null, null, null, null));
    }
}
