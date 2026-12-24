package iped.engine.webapi;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.ws.rs.DefaultValue;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import org.apache.lucene.index.DocValues;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.util.BytesRef;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.data.IIPEDSource;
import iped.engine.data.IPEDSource;
import iped.engine.search.QueryBuilder;
import iped.engine.webapi.json.CaseSummaryJSON;
import iped.properties.BasicProps;

/**
 * CaseSummary answers "what is in this case?" in a single request: item counts
 * per category ranked by count, totals and the min/max of the modified field.
 * It is intended as the first call an LLM agent makes against the API.
 *
 * The categories are the terms of the category field, which is indexed with
 * whole category names. For each one, the items having exactly that term are
 * counted with IndexSearcher.count(Query), which does not materialize any id
 * list, so the cost is proportional to the number of categories. Unlike the
 * category filter of /search, a parent category does not include the items of
 * its subcategories, otherwise they would be counted twice. Items with more
 * than one category are counted in each of them.
 *
 * The body has only index metadata; it says nothing about the extracted text.
 */
@Api(value = "CaseSummary")
@Path("case-summary")
public class CaseSummary {

    /**
     * Default number of categories returned.
     */
    static final int DEFAULT_TOP = 10;

    /**
     * Upper bound accepted for the top parameter. Greater values are rejected with
     * 400, never silently clamped.
     */
    static final int MAX_TOP = 256;

    /**
     * Synthetic bucket for documents in scope whose category is absent or is not
     * one of the counted categories.
     */
    static final String UNCATEGORIZED = "uncategorized";

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @ApiOperation(value = "Aggregated case portrait in one request: item counts per category (top-N by count, descending), totals and modified-date period", notes = "Cost is proportional to the taxonomy size, never to a full item listing. categories omits empty buckets; residual marks buckets whose name starts with 'other' plus the synthetic uncategorized entry. The body is index metadata only and makes no promise about extracted text availability.")
    @ApiResponses({ @ApiResponse(code = 400, message = "invalid top parameter (expected 1.." + MAX_TOP + ")"),
            @ApiResponse(code = 404, message = "sourceID does not exist") })
    public Response summary(
            @ApiParam(value = "Restrict the summary to this source (case). Omit or empty to summarize ALL loaded sources (sources listed lexicographically). 404 if source does not exist.") @DefaultValue("") @QueryParam("sourceID") String sourceID,
            @ApiParam(value = "Number of top categories (by item count, descending) to return, 1 to " + MAX_TOP
                    + ". Omit or empty for the default 10. 400 if invalid.") @DefaultValue("") @QueryParam("top") String top)
            throws Exception {
        // The source (404) is validated before top (400), same order as /search, and
        // both before reading the index.
        List<String> names = new ArrayList<>();
        List<IPEDSource> scope = new ArrayList<>();
        if (sourceID != null && !sourceID.equals("")) {
            // Sources.getSource throws a 404 WebApplicationException (text/plain "source
            // not found: <id>"), as in /search and /docs.
            scope.add((IPEDSource) Sources.getSource(sourceID));
            names.add(sourceID);
        } else {
            // snapshot of the sources taken at the start of the request (addSource may add
            // more while it runs; the next request sees them)
            TreeMap<String, IPEDSource> byName = new TreeMap<>();
            for (IIPEDSource s : Sources.multiSource.getAtomicSources()) {
                // The canonical id of every loaded source is always in the
                // Sources maps (openCase/addSource populate them); the
                // synthetic fallback below is defensive only.
                String name = Sources.sourceIntToString.get(s.getSourceId());
                if (name == null) {
                    name = "source-" + s.getSourceId();
                }
                byName.put(name, (IPEDSource) s);
            }
            names.addAll(byName.keySet());
            scope.addAll(byName.values());
        }
        int topN;
        try {
            topN = parseTopParam(top);
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).type(MediaType.TEXT_PLAIN).entity(e.getMessage())
                    .build();
        }
        List<String> candidates = Sources.multiSource.getLeafCategories();
        if (candidates == null) {
            candidates = Collections.emptyList();
        }
        Map<String, Long> counts = new TreeMap<>();
        long totalItems = 0;
        BytesRef min = null;
        BytesRef max = null;
        for (IPEDSource src : scope) {
            totalItems += countItems(src);
            countCategories(src.getSearcher(), candidates, counts);
            BytesRef[] bounds = modifiedBounds(src.getReader());
            if (bounds != null) {
                if (min == null || bounds[0].compareTo(min) < 0) {
                    min = bounds[0];
                }
                if (max == null || bounds[1].compareTo(max) > 0) {
                    max = bounds[1];
                }
            }
        }
        String from = min == null ? null : min.utf8ToString();
        String to = max == null ? null : max.utf8ToString();
        CaseSummaryJSON body = buildBody(names, totalItems, topN, counts, from, to);
        return Response.ok(body).build();
    }

    /**
     * Validates the raw top parameter: omitted/empty gives the default value;
     * anything else must be an integer in [1..MAX_TOP]. Invalid values throw an
     * IllegalArgumentException with the message of the 400 response.
     */
    static int parseTopParam(String top) {
        if (top == null || top.trim().isEmpty()) {
            return DEFAULT_TOP;
        }
        String raw = top.trim();
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(invalidTopMessage(raw));
        }
        if (value < 1 || value > MAX_TOP) {
            throw new IllegalArgumentException(invalidTopMessage(raw));
        }
        return value;
    }

    static String invalidTopMessage(String raw) {
        return "case-summary: invalid 'top' value '" + raw + "' (expected 1.." + MAX_TOP + ")";
    }

    /**
     * Number of real items in one source, with the same query /search uses for an
     * empty q: QueryBuilder.getMatchAllItemsQuery() plus the exclusion of tree
     * nodes done by IPEDSearcher, counted with IndexSearcher.count(Query). maxDoc
     * is not used because the index also has tree nodes and other structural
     * documents, which are not items.
     */
    static long countItems(IPEDSource src) throws Exception {
        BooleanQuery.Builder scoped = new BooleanQuery.Builder();
        scoped.add(QueryBuilder.getMatchAllItemsQuery(), Occur.MUST);
        scoped.add(new TermQuery(new Term(BasicProps.TREENODE, "true")), Occur.MUST_NOT);
        return src.getSearcher().count(scoped.build());
    }

    /**
     * Counts the items of each candidate category, without the ones of its
     * subcategories. Tree nodes are excluded, as in IPEDSearcher, since they are
     * not items. Categories without items are omitted.
     */
    static void countCategories(IndexSearcher searcher, List<String> candidates, Map<String, Long> counts)
            throws IOException {
        for (String category : candidates) {
            BooleanQuery.Builder query = new BooleanQuery.Builder();
            query.add(new TermQuery(new Term(BasicProps.CATEGORY, category)), Occur.MUST);
            query.add(new TermQuery(new Term(BasicProps.TREENODE, "true")), Occur.MUST_NOT);
            long count = searcher.count(query.build());
            if (count > 0) {
                counts.merge(category, count, Long::sum);
            }
        }
    }

    /**
     * Min/max of the modified field, read from the first/last non-empty ordinals of
     * the SortedDocValues of each segment (documents without a date have an empty
     * term, which is skipped). Ordinals are assigned in lexicographic order and the
     * canonical yyyy-MM-dd'T'HH:mm:ss'Z' format is lexicographically sortable, so
     * this is the chronological min/max, without reading all items. Returns null on
     * any problem reading the field: the period is null and the request still
     * returns 200.
     */
    static BytesRef[] modifiedBounds(IndexReader reader) {
        BytesRef min = null;
        BytesRef max = null;
        try {
            for (LeafReaderContext leaf : reader.leaves()) {
                SortedDocValues values = DocValues.getSorted(leaf.reader(), BasicProps.MODIFIED);
                int count = values.getValueCount();
                if (count <= 0) {
                    continue;
                }
                BytesRef low = values.lookupOrd(0);
                if (low != null && low.length == 0) {
                    // Ord 0 can be the empty term, stored by documents without a modified date. It
                    // is the first one in lexicographic order and must not be returned as
                    // period.from. In this case ord 1 is the real minimum of the segment; count ==
                    // 1
                    // means the segment has only the empty term and contributes nothing.
                    low = count > 1 ? values.lookupOrd(1) : null;
                }
                if (low != null) {
                    // lookupOrd may return a reused BytesRef, overwritten by the next call, so low
                    // must be copied before the lookup of high.
                    low = BytesRef.deepCopyOf(low);
                }
                BytesRef high = values.lookupOrd(count - 1);
                if (high != null && high.length == 0) {
                    high = null; // the segment only holds the empty term
                }
                if (low != null && (min == null || low.compareTo(min) < 0)) {
                    min = BytesRef.deepCopyOf(low);
                }
                if (high != null && (max == null || high.compareTo(max) > 0)) {
                    max = BytesRef.deepCopyOf(high);
                }
            }
        } catch (Exception e) {
            return null;
        }
        if (min == null || max == null) {
            return null;
        }
        return new BytesRef[] { min, max };
    }

    /**
     * Assembles the body, without needing an index: ranks categories by count desc
     * (ties by name asc), adds the synthetic uncategorized bucket when totalItems
     * exceeds the sum of the categories, cuts to top-N and reports the cut in
     * omittedCategories/itemsOutsideTop. distinctCategories/omittedCategories
     * consider only real categories (uncategorized is a synthetic row).
     */
    static CaseSummaryJSON buildBody(List<String> sources, long totalItems, int top, Map<String, Long> counts,
            String from, String to) {
        List<CaseSummaryJSON.CategoryCountJSON> entries = new ArrayList<>();
        long sum = 0;
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            // empty buckets are never returned
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) {
                continue;
            }
            // residual marks aggregated buckets by label prefix
            entries.add(
                    new CaseSummaryJSON.CategoryCountJSON(e.getKey(), e.getValue(), e.getKey().startsWith("other")));
            sum += e.getValue();
        }
        int distinctCategories = entries.size();
        // documents in scope without a counted category are returned as a bucket
        // instead of silently disappearing
        if (totalItems > sum) {
            entries.add(new CaseSummaryJSON.CategoryCountJSON(UNCATEGORIZED, totalItems - sum, true));
        }
        Collections.sort(entries, (a, b) -> {
            int cmp = Long.compare(b.getItems(), a.getItems());
            return cmp != 0 ? cmp : a.getCategory().compareTo(b.getCategory());
        });
        int shown = Math.min(top, entries.size());
        long itemsOutsideTop = 0;
        int omittedCategories = 0;
        for (int i = shown; i < entries.size(); i++) {
            itemsOutsideTop += entries.get(i).getItems();
            if (!UNCATEGORIZED.equals(entries.get(i).getCategory())) {
                omittedCategories++;
            }
        }
        CaseSummaryJSON.PeriodJSON period = (from == null || to == null) ? null
                : new CaseSummaryJSON.PeriodJSON(from, to);
        return new CaseSummaryJSON(new ArrayList<String>(sources), totalItems, top,
                new ArrayList<CaseSummaryJSON.CategoryCountJSON>(entries.subList(0, shown)), distinctCategories,
                omittedCategories, Math.max(0, itemsOutsideTop), period);
    }
}
