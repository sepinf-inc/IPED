package iped.app.ui.io;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.JTree;
import javax.swing.tree.TreeModel;
import javax.swing.tree.TreePath;

import org.apache.lucene.document.Document;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.graph.FilterSelectedEdges;
import iped.app.timelinegraph.IpedChartPanel;
import iped.app.timelinegraph.IpedChartsPanel;
import iped.app.ui.App;
import iped.app.ui.BookmarksTreeListener;
import iped.app.ui.BookmarksTreeModel;
import iped.app.ui.CategoryTreeListener;
import iped.app.ui.ComboFilterer;
import iped.app.ui.FilterManager;
import iped.app.ui.MetadataPanel;
import iped.app.ui.TableHeaderFilterManager;
import iped.app.ui.TimelineListener;
import iped.app.ui.TreeListener;
import iped.app.ui.TreeViewModel;
import iped.app.ui.ai.AIFiltersTreeListener;
import iped.app.ui.filters.DuplicatesFilterer;
import iped.app.ui.filters.SearchFilterer;
import iped.app.ui.filters.SimilarDocumentFilterer;
import iped.app.ui.filters.SimilarFacesSearchFilterer;
import iped.app.ui.filters.SimilarImagesQueryFilterer;
import iped.app.ui.filters.SimilarImageFilter;
import iped.app.ui.filters.SimilarFacesSearchFilter;
import iped.engine.data.Category;
import iped.engine.data.SimpleFilterNode;
import iped.engine.search.SimilarFacesSearch;
import iped.geo.impl.GeoAreaFilterer;
import iped.geo.impl.io.GeoAreaFiltererCodec;
import iped.viewers.api.IFilter;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadListener;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.IResultSetFilter;

/** State codecs for filter owners, including their UI selections. */
final class FiltererCodecs {
    private static final List<Entry> ENCODERS = new ArrayList<>();
    private static final Map<String, Entry> DECODERS = new HashMap<>();

    static {
        register(ComboFilterer.class, new SavedQueryFiltererCodec(), (owner, state, ctx) -> {
            List<IFilter> filters = ctx.ownerFilters();
            App app = App.get();
            if (!filters.isEmpty() && filters.get(0) instanceof ComboFilterer.SavedQueryFilter) {
                ComboFilterer.SavedQueryFilter saved = (ComboFilterer.SavedQueryFilter) filters.get(0);
                app.getFilterManager().ensureSavedFilter(saved.toString(), saved.getFilterExpression());
            }
            app.filterComboBox.setSelectedItem(filters.isEmpty() ? App.FILTER_NO_FILTER : filters.get(0).toString());
        });
        register(SearchFilterer.class, new SearchFiltererCodec(), (owner, state, ctx) -> {
            List<IFilter> filters = ctx.ownerFilters();
            App.get().queryComboBox.setSelectedItem(filters.isEmpty() ? "" : filters.get(0).toString());
        });
        register(DuplicatesFilterer.class, new DuplicatesFiltererCodec(), (owner, state, ctx) -> {
            boolean selected = !ctx.ownerFilters().isEmpty();
            if (App.get().filterDuplicates.isSelected() != selected)
                App.get().filterDuplicates.doClick();
        });
        register(SimilarImagesQueryFilterer.class, new SimilarImagesFiltererCodec(), (owner, state, ctx) -> {
            owner.clearFilter();
            if (!ctx.ownerFilters().isEmpty()) {
                SimilarImageFilter filter = (SimilarImageFilter) ctx.ownerFilters().get(0);
                App.get().setSimilarImagesQueryRefItem(filter.getItemRefId(), filter.getItemRef());
                ((SimilarImagesQueryFilterer) owner).restore(filter);
                App.get().similarImageFilterPanel.setCurrentItem(filter.getItemRef(), filter.getItemRefId() == null);
                App.get().similarImageFilterPanel.setVisible(filter.getItemRef() != null);
            }
        });
        register(SimilarFacesSearchFilterer.class, new SimilarFacesFiltererCodec(), (owner, state, ctx) -> {
            owner.clearFilter();
            if (!ctx.ownerFilters().isEmpty()) {
                SimilarFacesSearchFilter filter = (SimilarFacesSearchFilter) ctx.ownerFilters().get(0);
                SimilarFacesSearch.setMinScore(filter.getQuantityValue());
                SimilarFacesSearch.setMode(filter.getSavedMode());
                SimilarFacesSearch.setSelectedIdxs(filter.getSavedSelectedIdxs());
                App.get().similarFacesRefItem = filter.getItemRef();
                ((SimilarFacesSearchFilterer) owner).restore(filter);
                App.get().similarFacesFilterPanel.setCurrentItem(filter.getItemRef(), filter.getItemRefId() == null);
            }
        });
        register(SimilarDocumentFilterer.class, new SimilarDocumentsFiltererCodec());
        register(BookmarksTreeListener.class, new BookmarksFiltererCodec(),
                (owner, state, ctx) -> restorePaths(App.get().bookmarksTree, state.getAsJsonArray("paths")));
        register(CategoryTreeListener.class, new CategoriesFiltererCodec(),
                (owner, state, ctx) -> restorePaths(App.get().categoryTree, state.getAsJsonArray("paths")));
        register(AIFiltersTreeListener.class, new AiFiltererCodec(),
                (owner, state, ctx) -> restorePaths(App.get().aiFiltersTree, state.getAsJsonArray("paths")));
        register(TreeListener.class, new EvidenceFiltererCodec(), (owner, state, ctx) -> {
            App.get().recursiveTreeList.setSelected(state.get("recursive").getAsBoolean());
            restorePaths(App.get().tree, state.getAsJsonArray("paths"));
        });
        register(TimelineListener.class, new TimelineFiltererCodec(),
                (owner, state, ctx) -> ((TimelineListener) owner).setTimelineTableView(!ctx.ownerFilters().isEmpty()));
        register(MetadataPanel.class, new MetadataFiltererCodec(), (owner, state, ctx) -> {
            if (state.has("property")) {
                Set<String> values = new HashSet<>();
                for (JsonElement value : state.getAsJsonArray("values"))
                    values.add(value.getAsString());
                IResultSetFilter filter = null;
                if (!ctx.ownerFilters().isEmpty()) {
                    IFilter saved = ctx.ownerFilters().get(0);
                    if (!(saved instanceof IResultSetFilter))
                        throw new IOException("Invalid metadata result filter");
                    String expression = TableHeaderFilterManager.restoredValueCountExpression(saved);
                    filter = expression == null ? (IResultSetFilter) saved
                            : TableHeaderFilterManager.restoreValueCountFilter(expression, values);
                }
                ((MetadataPanel) owner).restoreSelection(FilterStateIO.string(state, "property"), values, filter);
            } else {
                owner.clearFilter();
            }
        });
        register(TableHeaderFilterManager.class, new TableHeaderFiltererCodec(), (owner, state, ctx) -> {
            TableHeaderFilterManager header = (TableHeaderFilterManager) owner;
            Map<String, IFilter> restored = new HashMap<>();
            JsonObject fields = state.getAsJsonObject("fields");
            if (fields == null)
                throw new IOException("Missing table-header field state");
            for (Map.Entry<String, JsonElement> entry : fields.entrySet()) {
                int index = 0;
                for (JsonElement ref : state.getAsJsonArray("filters")) {
                    if (ref.getAsString().equals(entry.getValue().getAsString())) {
                        restored.put(entry.getKey(), ctx.ownerFilters().get(index));
                        break;
                    }
                    index++;
                }
            }
            header.restoreDefinedFiltersByField(restored);
            Map<String, Set<String>> selected = new HashMap<>();
            JsonObject selectedValues = state.getAsJsonObject("selectedValues");
            if (selectedValues != null) {
                for (Map.Entry<String, JsonElement> entry : selectedValues.entrySet()) {
                    Set<String> names = new HashSet<>();
                    for (JsonElement value : entry.getValue().getAsJsonArray())
                        names.add(value.getAsString());
                    selected.put(entry.getKey(), names);
                }
            }
            header.restoreSelectedValueNames(selected);
        });
        register(GeoAreaFilterer.class, new GeoAreaFiltererCodec(), (owner, state, ctx) -> {
            owner.clearFilter();
            for (IFilter filter : ctx.ownerFilters()) {
                ((GeoAreaFilterer) owner).restoreFilter((IQueryFilter) filter);
            }
        });
        register(FilterSelectedEdges.class, new GraphEdgesFiltererCodec(),
                (owner, state, ctx) -> ((FilterSelectedEdges) owner).restoreSelectedEdgeState(edgeStates(state)));
        register(IpedChartsPanel.class, new TimelineChartFiltererCodec(), (owner, state, ctx) -> {
            IpedChartsPanel chartOwner = (IpedChartsPanel) owner;
            ArrayList<Date[]> ranges = new ArrayList<>();
            for (JsonElement range : state.getAsJsonArray("ranges")) {
                JsonArray pair = range.getAsJsonArray();
                ranges.add(new Date[] { new Date(pair.get(0).getAsLong()), new Date(pair.get(1).getAsLong()) });
            }
            HashSet<String> events = new HashSet<>();
            for (JsonElement event : state.getAsJsonArray("excludedEvents"))
                events.add(event.getAsString());
            chartOwner.getChartPanel().setDefinedFilters(ranges);
            chartOwner.getChartPanel().setExcludedEvents(events);
            chartOwner.setApplyFilters(state.has("applyFilters")
                    ? state.get("applyFilters").getAsBoolean()
                    : !ranges.isEmpty() || !events.isEmpty());
            chartOwner.refreshChart();
        });
    }

    private FiltererCodecs() {
    }

    static String id(IFilterer owner) throws IOException {
        for (Entry entry : ENCODERS)
            if (entry.ownerType.isInstance(owner))
                return entry.codec.typeId();
        throw new IOException("Filterer type has no state codec: " + owner.getClass().getName());
    }

    static JsonObject save(IFilterer owner, SaveContext context) throws IOException {
        Entry entry = DECODERS.get(id(owner));
        return entry.codec.save(owner, context);
    }

    static void validate(IFilterer owner, JsonObject state) throws IOException {
        StateCodec<IFilterer> codec = DECODERS.get(id(owner)).codec;
        if (codec instanceof ValidatingFiltererCodec) {
            ((ValidatingFiltererCodec) codec).validate(owner, state);
        }
    }

    static void load(IFilterer owner, JsonObject state, LoadContext context) throws IOException {
        DECODERS.get(id(owner)).codec.loadAndNotify(state, context);
    }

    private static void register(Class<? extends IFilterer> ownerType, StateCodec<IFilterer> codec) {
        if (DECODERS.containsKey(codec.typeId())) {
            throw new IllegalArgumentException("Duplicate filterer state type ID: " + codec.typeId());
        }
        Entry entry = new Entry(ownerType, codec);
        ENCODERS.add(entry);
        DECODERS.put(codec.typeId(), entry);
    }

    private static void register(Class<? extends IFilterer> ownerType, StateCodec<IFilterer> codec,
            StateLoadListener<IFilterer> listener) {
        codec.addLoadListener(listener);
        register(ownerType, codec);
    }

    private static final class Entry {
        final Class<? extends IFilterer> ownerType;
        final StateCodec<IFilterer> codec;

        Entry(Class<? extends IFilterer> ownerType, StateCodec<IFilterer> codec) {
            this.ownerType = ownerType;
            this.codec = codec;
        }
    }

    static JsonArray selectedPaths(JTree tree) {
        JsonArray paths = new JsonArray();
        if (tree != null && tree.getSelectionPaths() != null) {
            for (TreePath path : tree.getSelectionPaths()) {
                JsonArray components = new JsonArray();
                Object[] values = path.getPath();
                for (int i = 0; i < values.length; i++)
                    components.add(i == 0 ? "@root" : pathKey(values[i]));
                paths.add(components);
            }
        }
        return paths;
    }

    private static String pathKey(Object value) {
        if (value == BookmarksTreeModel.NO_BOOKMARKS)
            return "@none";
        if (value instanceof String)
            return "string:" + value;
        if (value instanceof Category)
            return "category:" + ((Category) value).getName();
        if (value instanceof SimpleFilterNode) {
            SimpleFilterNode node = (SimpleFilterNode) value;
            return "ai:" + node.getFullName() + ":" + node.getProperty() + ":" + node.getValue();
        }
        if (value instanceof TreeViewModel.Node) {
            Document doc = ((TreeViewModel.Node) value).getDoc();
            if (doc != null)
                return "evidence:" + doc.get(iped.engine.task.index.IndexItem.EVIDENCE_UUID)
                        + ":" + doc.get(iped.engine.task.index.IndexItem.ID);
        }
        return value.toString();
    }

    static void restorePaths(JTree tree, JsonArray saved) throws IOException {
        List<TreePath> paths = resolvePaths(tree, saved);
        tree.clearSelection();
        tree.setSelectionPaths(paths.toArray(new TreePath[0]));
    }

    static List<TreePath> resolvePaths(JTree tree, JsonArray saved) throws IOException {
        if (saved == null)
            throw new IOException("Missing tree selection paths");
        List<TreePath> paths = new ArrayList<>();
        TreeModel model = tree.getModel();
        for (JsonElement path : saved) {
            JsonArray components = path.getAsJsonArray();
            Object node = model.getRoot();
            if (components.size() == 0 || !"@root".equals(components.get(0).getAsString())) {
                throw new IOException("Cannot restore filter tree selection");
            }
            List<Object> nodes = new ArrayList<>();
            nodes.add(node);
            for (int i = 1; i < components.size(); i++) {
                String name = components.get(i).getAsString();
                Object found = null;
                for (int j = 0; j < model.getChildCount(node); j++) {
                    Object child = model.getChild(node, j);
                    if (name.equals(pathKey(child))) {
                        found = child;
                        break;
                    }
                }
                if (found == null)
                    throw new IOException("Filter tree value not found: " + name);
                node = found;
                nodes.add(node);
            }
            paths.add(new TreePath(nodes.toArray()));
        }
        return paths;
    }

    static List<String[]> edgeStates(JsonObject state) throws IOException {
        JsonArray saved = state.getAsJsonArray("edges");
        if (saved == null)
            throw new IOException("Missing graph edge state");
        List<String[]> edges = new ArrayList<>();
        for (JsonElement edge : saved) {
            JsonArray values = edge.getAsJsonArray();
            if (values.size() != 4)
                throw new IOException("Invalid graph edge state");
            edges.add(new String[] { values.get(0).getAsString(), values.get(1).getAsString(),
                    values.get(2).getAsString(), values.get(3).getAsString() });
        }
        return edges;
    }
}
