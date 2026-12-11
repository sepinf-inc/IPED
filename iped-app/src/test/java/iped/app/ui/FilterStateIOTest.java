package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.lucene.index.Term;
import org.apache.lucene.search.TermQuery;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import iped.app.ui.filterdecisiontree.CombinedFilterer;
import iped.app.ui.filterdecisiontree.FilterNode;
import iped.app.ui.filterdecisiontree.OperandNode;
import iped.app.ui.filterdecisiontree.OperandNode.Operand;
import iped.app.ui.filters.QueryFilter;
import iped.app.ui.io.FilterStateIO;

public class FilterStateIOTest {

    @Test
    public void combinedStateKeepsOrderInversionAndSharedFilterReferences() throws Exception {
        CombinedFilterer combined = new CombinedFilterer();
        CombinedFilterTreeModel model = new CombinedFilterTreeModel(combined);
        OperandNode root = combined.getRootNode();
        QueryFilter shared = new QueryFilter("name:photo", new TermQuery(new Term("name", "photo")));
        FilterNode first = new FilterNode(shared, model);
        root.addFilter(first);
        OperandNode and = new OperandNode(Operand.AND, model);
        and.setInverted(true);
        root.addDecisionNode(and);
        FilterNode second = new FilterNode(shared, model);
        second.setInverted(true);
        and.addFilter(second);

        Path file = Files.createTempFile("iped-combined-filter-", ".ipedfilter");
        try {
            FilterStateIO.saveCombined(file.toFile(), combined, true, "Case review filters",
                    FilterManager.createFilterStateRegistry());
            JsonObject saved;
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                saved = JsonParser.parseReader(reader).getAsJsonObject();
            }
            assertEquals(1, saved.get("version").getAsInt());
            assertEquals("combined", saved.get("kind").getAsString());
            assertEquals("Case review filters", saved.get("name").getAsString());
            assertEquals("Case review filters", FilterStateIO.readName(file.toFile(), true));
            assertTrue(saved.get("enabled").getAsBoolean());
            assertEquals(1, saved.getAsJsonObject("filters").size());
            JsonObject tree = saved.getAsJsonObject("tree");
            assertEquals("OR", tree.get("operand").getAsString());
            JsonArray children = tree.getAsJsonArray("children");
            assertEquals("AND", children.get(1).getAsJsonObject().get("operand").getAsString());
            assertTrue(children.get(1).getAsJsonObject().get("inverted").getAsBoolean());
            JsonObject nested = children.get(1).getAsJsonObject().getAsJsonArray("children").get(0).getAsJsonObject();
            assertTrue(nested.get("inverted").getAsBoolean());
            assertEquals(children.get(0).getAsJsonObject().get("filter").getAsString(), nested.get("filter").getAsString());
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
