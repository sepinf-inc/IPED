package iped.app.ui.io;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import iped.app.ui.App;
import iped.app.ui.filters.QueryFilter;
import iped.data.IItemId;
import iped.engine.search.QueryBuilder;
import iped.viewers.api.IFilter;
import iped.viewers.api.AbstractFilter;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.io.StateLoadContext;
import iped.viewers.api.io.StateSaveContext;
import iped.viewers.api.IResultSetFilter;
import iped.search.IMultiSearchResult;
import iped.engine.search.MultiSearchResult;

/** The stable JSON IDs and codecs for individual filter definitions. */
public final class FilterStateRegistry {
    private final List<Entry<?>> encoders = new ArrayList<>();
    private final Map<String, StateCodec<?>> decoders = new HashMap<>();

    public FilterStateRegistry() {
    }

    public void validateDefinitions(JsonObject definitions) throws IOException {
        if (definitions == null)
            throw new IOException("Missing filter definitions");
        Set<String> available = App.get().appCase.getMultiBookmarks().getBookmarkSet();
        for (Map.Entry<String, JsonElement> entry : definitions.entrySet()) {
            JsonObject state = entry.getValue().getAsJsonObject();
            if ("bookmark.named".equals(string(state, "type"))) {
                JsonArray names = state.getAsJsonArray("names");
                if (names == null)
                    throw new IOException("Missing bookmark names");
                for (JsonElement name : names) {
                    if (!available.contains(name.getAsString())) {
                        throw new IOException("Bookmark does not exist in this case: " + name.getAsString());
                    }
                }
            }
        }
    }

    public JsonObject save(IFilter filter, StateSaveContext context) throws IOException {
        for (Entry<?> entry : encoders) {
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

    public IFilter load(JsonObject state, StateLoadContext context) throws IOException {
        String type = string(state, "type");
        StateCodec<?> codec = decoders.get(type);
        if (codec == null)
            throw new IOException("Unsupported filter type ID: " + type);
        return (IFilter) codec.loadAndNotify(state, context);
    }

    static QueryFilter parseQuery(String expression, String error) throws IOException {
        try {
            return new QueryFilter(expression, new QueryBuilder(App.get().appCase).getQuery(expression));
        } catch (Exception e) {
            throw new IOException(error, e);
        }
    }

    static String string(JsonObject object, String name) throws IOException {
        return FilterStateIO.string(object, name);
    }

    static int integer(JsonObject object, String name) throws IOException {
        return FilterStateIO.integer(object, name);
    }

    static double number(JsonObject object, String name) throws IOException {
        return FilterStateIO.number(object, name);
    }

    public <T extends IFilter> void register(Class<T> type, StateCodec<T> codec) {
        register(type::isInstance, codec);
    }

    public <T extends IFilter> void register(Predicate<IFilter> matches, StateCodec<T> codec) {
        if (decoders.containsKey(codec.typeId())) {
            throw new IllegalArgumentException("Duplicate filter state type ID: " + codec.typeId());
        }
        encoders.add(new Entry<>(matches, codec));
        decoders.put(codec.typeId(), codec);
    }

    private static final class Entry<T extends IFilter> {
        final Predicate<IFilter> matches;
        final StateCodec<T> codec;

        Entry(Predicate<IFilter> matches, StateCodec<T> codec) {
            this.matches = matches;
            this.codec = codec;
        }

        @SuppressWarnings("unchecked")
        JsonObject save(IFilter filter, StateSaveContext context) throws IOException {
            return codec.save((T) filter, context);
        }
    }

    static final class SavedItemSetFilter extends AbstractFilter implements IResultSetFilter {
        private final String title;
        private final Set<IItemId> ids;

        SavedItemSetFilter(String title, Set<IItemId> ids) {
            this.title = title;
            this.ids = ids;
        }

        @Override
        public IMultiSearchResult filterResult(IMultiSearchResult src) {
            List<IItemId> selected = new ArrayList<>();
            List<Float> scores = new ArrayList<>();
            int index = 0;
            for (IItemId id : src.getIterator()) {
                if (ids.contains(id)) {
                    selected.add(id);
                    scores.add(src.getScore(index));
                }
                index++;
            }
            float[] values = new float[scores.size()];
            for (int i = 0; i < values.length; i++)
                values[i] = scores.get(i);
            return new MultiSearchResult(selected.toArray(new IItemId[0]), values);
        }

        @Override
        public String toString() {
            return title;
        }
    }
}
