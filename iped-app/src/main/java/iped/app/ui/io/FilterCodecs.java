package iped.app.ui.io;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.graph.FilterSelectedEdges;
import iped.app.metadata.ValueCountQueryFilter;
import iped.app.ui.App;
import iped.app.ui.BookMarkFilter;
import iped.app.ui.CategoryTreeListener;
import iped.app.ui.ComboFilterer;
import iped.app.ui.MetadataPanel;
import iped.app.ui.NoBookMarkFilter;
import iped.app.ui.TableHeaderFilterManager;
import iped.app.ui.TimelineListener;
import iped.app.ui.filters.EqualsFilter;
import iped.app.ui.filters.DuplicateFilter;
import iped.app.ui.filters.SimilarDocumentFilter;
import iped.app.ui.filters.SimilarFacesSearchFilter;
import iped.app.ui.filters.SimilarImageFilter;
import iped.app.ui.filters.QueryFilter;
import iped.app.ui.filters.SearchFilterer;
import iped.app.ui.filters.StartsWithFilter;
import iped.data.IItemId;
import iped.engine.data.ItemId;
import iped.engine.search.QueryBuilder;
import iped.engine.search.SimilarFacesSearch;
import iped.engine.task.similarity.ImageSimilarityTask;
import iped.geo.impl.GeoBoundsFilter;
import iped.geo.impl.GeoRadiusFilter;
import iped.geo.impl.io.GeoBoundsCodec;
import iped.geo.impl.io.GeoRadiusCodec;
import iped.viewers.api.IFilter;
import iped.viewers.api.AbstractFilter;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.IItemRef;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.IResultSetFilter;
import iped.search.IMultiSearchResult;
import iped.engine.search.MultiSearchResult;

/** The stable JSON IDs and codecs for individual filter definitions. */
final class FilterCodecs {
    private static final List<Entry<?>> ENCODERS = new ArrayList<>();
    private static final Map<String, StateCodec<?>> DECODERS = new HashMap<>();

    static {
        register(GeoRadiusFilter.class, new GeoRadiusCodec());
        register(GeoBoundsFilter.class, new GeoBoundsCodec());
        register(BookMarkFilter.class, new NamedBookmarkCodec());
        register(NoBookMarkFilter.class, new NoBookmarkCodec());
        register(DuplicateFilter.class, new DuplicateCodec());
        register(ComboFilterer.CheckedFilter.class, new CheckedCodec());
        register(ComboFilterer.ChatsSelMessagesFilter.class, new ChatsSelectedMessagesCodec());
        register(ComboFilterer.SavedQueryFilter.class, new SavedQueryCodec());
        register(filter -> filter instanceof SearchFilterer.SearchQueryFilter, new SearchQueryCodec());
        register(filter -> filter instanceof TableHeaderFilterManager.HeaderQueryFilter, new TableHeaderQueryCodec());
        register(filter -> filter instanceof CategoryTreeListener.CategoryQueryFilter, new CategoryNameCodec());
        register(filter -> filter instanceof ValueCountQueryFilter
                || TableHeaderFilterManager.restoredValueCountExpression(filter) != null, new ValueCountCodec());
        register(TimelineListener.TimelineViewFilter.class, new TimelineViewCodec());
        register(MetadataPanel.MetadataSelectionFilter.class, new MetadataSelectionCodec());
        register(EqualsFilter.class, new EqualsCodec());
        register(StartsWithFilter.class, new StartsWithCodec());
        register(SimilarImageFilter.class, new SimilarImageCodec());
        register(SimilarFacesSearchFilter.class, new SimilarFacesCodec());
        register(SimilarDocumentFilter.class, new SimilarDocumentCodec());
        register(filter -> FilterSelectedEdges.getFilterItemIds(filter) != null, new GraphEdgesCodec());
        register(filter -> filter.getClass().getName().equals("iped.app.timelinegraph.IpedChartsPanel$ExcludedEventFilter"), new ChartExcludedEventCodec());
        register(filter -> filter.getClass().getName().equals("iped.app.timelinegraph.IpedChartsPanel$ChartDateRangeFilter"), new ChartDateRangeCodec());
        register(filter -> filter instanceof IQueryFilter, new QueryExpressionCodec());
    }

    private FilterCodecs() {}

    static void validateDefinitions(JsonObject definitions) throws IOException {
        if (definitions == null) throw new IOException("Missing filter definitions");
        Set<String> available = App.get().appCase.getMultiBookmarks().getBookmarkSet();
        for (Map.Entry<String, JsonElement> entry : definitions.entrySet()) {
            JsonObject state = entry.getValue().getAsJsonObject();
            if ("bookmark.named".equals(string(state, "type"))) {
                JsonArray names = state.getAsJsonArray("names");
                if (names == null) throw new IOException("Missing bookmark names");
                for (JsonElement name : names) {
                    if (!available.contains(name.getAsString())) {
                        throw new IOException("Bookmark does not exist in this case: " + name.getAsString());
                    }
                }
            }
        }
    }

    static JsonObject save(IFilter filter, SaveContext context) throws IOException {
        for (Entry<?> entry : ENCODERS) {
            if (entry.matches.test(filter)) {
                JsonObject content = entry.save(filter, context);
                JsonObject state = new JsonObject();
                state.addProperty("type", entry.codec.typeId());
                for (Map.Entry<String, JsonElement> field : content.entrySet()) {
                    state.add(field.getKey(), field.getValue());
                }
                return state;
            }
        }
        throw new IOException("Filter type has no JSON codec: " + filter.getClass().getName());
    }

    static IFilter load(JsonObject state, LoadContext context) throws IOException {
        String type = string(state, "type");
        StateCodec<?> codec = DECODERS.get(type);
        if (codec == null) throw new IOException("Unsupported filter type ID: " + type);
        return (IFilter) codec.load(state, context);
    }

    static QueryFilter parseQuery(String expression, String error) throws IOException {
        try {
            return new QueryFilter(expression, new QueryBuilder(App.get().appCase).getQuery(expression));
        } catch (Exception e) {
            throw new IOException(error, e);
        }
    }

    static String string(JsonObject object, String name) throws IOException { return FilterStateIO.string(object, name); }
    static int integer(JsonObject object, String name) throws IOException { return FilterStateIO.integer(object, name); }
    static double number(JsonObject object, String name) throws IOException { return FilterStateIO.number(object, name); }

    private static <T extends IFilter> void register(Class<T> type, StateCodec<T> codec) {
        register(type::isInstance, codec);
    }

    private static <T extends IFilter> void register(Predicate<IFilter> matches, StateCodec<T> codec) {
        if (DECODERS.containsKey(codec.typeId())) {
            throw new IllegalArgumentException("Duplicate filter state type ID: " + codec.typeId());
        }
        ENCODERS.add(new Entry<>(matches, codec));
        DECODERS.put(codec.typeId(), codec);
    }

    private static final class Entry<T extends IFilter> {
        final Predicate<IFilter> matches;
        final StateCodec<T> codec;
        Entry(Predicate<IFilter> matches, StateCodec<T> codec) { this.matches = matches; this.codec = codec; }
        @SuppressWarnings("unchecked")
        JsonObject save(IFilter filter, SaveContext context) throws IOException { return codec.save((T) filter, context); }
    }

    static final class SavedItemSetFilter extends AbstractFilter implements IResultSetFilter {
        private final String title;
        private final Set<IItemId> ids;
        SavedItemSetFilter(String title, Set<IItemId> ids) { this.title = title; this.ids = ids; }
        @Override public IMultiSearchResult filterResult(IMultiSearchResult src) {
            List<IItemId> selected = new ArrayList<>();
            List<Float> scores = new ArrayList<>();
            int index = 0;
            for (IItemId id : src.getIterator()) {
                if (ids.contains(id)) { selected.add(id); scores.add(src.getScore(index)); }
                index++;
            }
            float[] values = new float[scores.size()];
            for (int i = 0; i < values.length; i++) values[i] = scores.get(i);
            return new MultiSearchResult(selected.toArray(new IItemId[0]), values);
        }
        @Override public String toString() { return title; }
    }
}
