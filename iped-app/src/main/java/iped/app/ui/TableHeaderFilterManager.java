package iped.app.ui;

import iped.viewers.api.AbstractFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.util.NumericUtils;

import iped.app.metadata.MetadataSearch;
import iped.app.metadata.MetadataSearchable;
import iped.app.metadata.RangeCount;
import iped.app.metadata.ValueCount;
import iped.app.metadata.ValueCountQueryFilter;
import iped.app.ui.controls.table.MetadataValueSearchList;
import iped.app.ui.filters.EqualsFilter;
import iped.app.ui.filters.StartsWithFilter;
import iped.engine.search.MultiSearchResult;
import iped.engine.search.QueryBuilder;
import iped.engine.task.index.IndexItem;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.properties.BasicProps;
import iped.search.IMultiSearchResult;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.IQueryFilterer;
import iped.viewers.api.IResultSetFilter;
import iped.viewers.api.IResultSetFilterer;
import iped.viewers.api.io.StateCodec;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public class TableHeaderFilterManager implements IResultSetFilterer, IQueryFilterer {
    public static void registerStateLoadListener(StateCodec<IFilterer> codec) {
        codec.addLoadListener((owner, state, ctx) -> {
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
    }

    private static TableHeaderFilterManager singleton = new TableHeaderFilterManager();

    private HashMap<String, Set<ValueCount>> selectedValues = new HashMap<String, Set<ValueCount>>();
    private HashMap<String, MetadataSearch> panels = new HashMap<String, MetadataSearch>();
    private HashMap<String, IFilter> definedFilters = new HashMap<String, IFilter>();
    private HashMap<String, String> otherFilters = new HashMap<String, String>();
    private Map<String, Set<String>> restoredSelectionNames = new HashMap<>();

    static public TableHeaderFilterManager get() {
        return singleton;
    }

    private TableHeaderFilterManager() {
    }

    private String escape(String string) {
        return QueryBuilder.escape(string);
    }

    public void removeFilter(String field) {
        field = escape(field);
        selectedValues.remove(field);
        restoredSelectionNames.remove(field);
        MetadataValueSearchList.clearRestoredSelection(field);
        otherFilters.remove(field);
        panels.remove(field);
        definedFilters.remove(field);
        App.get().getFilterManager().notifyFilterChange();
    }

    private void addQueryFilter(String escapedField, String filterExpression) {
        otherFilters.put(escapedField, filterExpression);
        definedFilters.put(escapedField, new HeaderQueryFilter(filterExpression));
        selectedValues.remove(escapedField);
        restoredSelectionNames.remove(escapedField);
        MetadataValueSearchList.clearRestoredSelection(escapedField);
        App.get().getFilterManager().notifyFilterChange();
    }

    public class HeaderQueryFilter extends AbstractFilter implements IQueryFilter {
        private final String filterExpression;
        private Query query;

        HeaderQueryFilter(String filterExpression) {
            this.filterExpression = filterExpression;
        }

        @Override
        public Query getQuery() {
            if (query == null) {
                try {
                    query = new QueryBuilder(App.get().appCase).getQuery(filterExpression);
                } catch (ParseException | QueryNodeException e) {
                    e.printStackTrace();
                }
            }
            return query;
        }

        @Override
        public String toString() {
            return filterExpression;
        }
    }

    public void addEmptyFilter(String field) {
        field = escape(field);
        String filterExpression = "-" + field;
        if (IndexItem.isNumeric(field)) {
            filterExpression += ":[* TO *]";
        } else {
            filterExpression += ":?*";
        }
        addQueryFilter(field, filterExpression);
    }

    public void addNonEmptyFilter(String field) {
        field = escape(field);
        String filterExpression = field;
        if (IndexItem.isNumeric(field)) {
            filterExpression += ":[* TO *]";
        } else {
            filterExpression += ":?*";
        }
        addQueryFilter(field, filterExpression);
    }

    public void removeEmptyFilter(String field) {
        field = escape(field);
        otherFilters.remove(field);
        definedFilters.remove(field);
        App.get().getFilterManager().notifyFilterChange();
    }

    public void removeNonEmptyFilter(String field) {
        field = escape(field);
        otherFilters.remove(field);
        definedFilters.remove(field);
        App.get().getFilterManager().notifyFilterChange();
    }

    public void addFilter(String field, Set<ValueCount> selected) {
        field = escape(field);
        selectedValues.put(field, selected);
        restoredSelectionNames.remove(field);
        MetadataValueSearchList.clearRestoredSelection(field);
        definedFilters.put(field, new ValueCountQueryFilter(field, selected));
        otherFilters.remove(field);
        App.get().getFilterManager().notifyFilterChange();
    }

    public void addEqualsFilter(String field, String value) {
        EqualsFilter filter = new EqualsFilter(field, value);
        field = escape(field);
        definedFilters.put(field, filter);
        selectedValues.remove(field);
        restoredSelectionNames.remove(field);
        MetadataValueSearchList.clearRestoredSelection(field);
        otherFilters.remove(field);
        App.get().getFilterManager().notifyFilterChange();
    }

    public void addStartsWithFilter(String field, String value) {
        StartsWithFilter filter = new StartsWithFilter(field, value);
        field = escape(field);
        definedFilters.put(field, filter);
        selectedValues.remove(field);
        restoredSelectionNames.remove(field);
        MetadataValueSearchList.clearRestoredSelection(field);
        otherFilters.remove(field);
        App.get().getFilterManager().notifyFilterChange();
    }

    public Set<ValueCount> getFilter(String field) {
        field = escape(field);
        return selectedValues.get(field);
    }

    public boolean isFieldFiltered(String field) {
        field = escape(field);
        return definedFilters.get(field) != null || selectedValues.get(field) != null || otherFilters.get(field) != null;
    }

    public IFilter getFieldFilter(String field) {
        return definedFilters.get(escape(field));
    }

    public MetadataSearch getMetadataSearch(String field) {
        MetadataSearch result = panels.get(field);
        if (result == null) {
            result = new MetadataSearch();
            panels.put(field, result);
        }
        return result;
    }

    @Override
    public Query getQuery() {
        if (definedFilters.size() == 0) {
            return null;
        }
        int i = 0;
        BooleanQuery.Builder boolQuery = new BooleanQuery.Builder();
        for (IFilter filter : definedFilters.values()) {
            if (filter instanceof IQueryFilter && !(filter instanceof ValueCountQueryFilter)) {
                boolQuery.add(((IQueryFilter) filter).getQuery(), Occur.MUST);
                i++;
            }
        }
        return i > 0 ? boolQuery.build() : null;
    }

    @Override
    public boolean hasFiltersApplied() {
        return !(otherFilters.isEmpty() && selectedValues.isEmpty() && definedFilters.isEmpty());
    }

    public boolean getContainsEmptyFilter(String field) {
        field = escape(field);
        String filter = otherFilters.get(field);
        return filter != null && (filter.equals("-" + field + ":?*") || filter.equals("-" + field + ":[* TO *]"));
    }

    public boolean getContainsNonEmptyFilter(String field) {
        field = escape(field);
        String filter = otherFilters.get(field);
        return filter != null && (filter.equals(field + ":?*") || filter.equals(field + ":[* TO *]"));
    }

    public void addFilter(String field, String value) {
        field = escape(field);
        value = escape(value.trim());
        addQueryFilter(field, field + ":\"" + value + "\"");
    }

    public void addNegativeFilter(String field, String value) {
        field = escape(field);
        value = escape(value.trim());
        addQueryFilter(field, "-" + field + ":\"" + value + "\"");
    }

    public void addLessThanFilter(String field, String value) {
        field = escape(field);
        value = escape(value.trim());
        addQueryFilter(field, field + ":[* TO " + value + "]");
    }

    public void addGreaterThanFilter(String field, String value) {
        field = escape(field);
        value = escape(value.trim());
        addQueryFilter(field, field + ":[" + value + " TO *]");
    }

    public void addDateRangeFilter(String field, String start, String end) {
        field = escape(field);
        addQueryFilter(field, field + ":[" + escape(start) + " TO " + escape(end) + "]");
    }

    @Override
    public List<IFilter> getDefinedFilters() {
        ArrayList<IFilter> list = new ArrayList<>();
        list.addAll(definedFilters.values());
        return list;
    }

    public Map<String, IFilter> getDefinedFiltersByField() {
        return new HashMap<>(definedFilters);
    }

    public void restoreDefinedFiltersByField(Map<String, IFilter> restored) {
        clearFilter();
        definedFilters.putAll(restored);
        App.get().getFilterManager().notifyFilterChange();
    }

    public Map<String, Set<String>> getSelectedValueNames() {
        Map<String, Set<String>> result = new HashMap<>();
        for (Map.Entry<String, Set<ValueCount>> entry : selectedValues.entrySet()) {
            Set<String> names = new HashSet<>();
            for (ValueCount value : entry.getValue()) names.add(value.getRawVal());
            result.put(entry.getKey(), names);
        }
        result.putAll(restoredSelectionNames);
        return result;
    }

    public void restoreSelectedValueNames(Map<String, Set<String>> names) throws IOException {
        restoredSelectionNames = new HashMap<>(names);
        MetadataValueSearchList.restoreSelectedValuesByName(names);
        for (Map.Entry<String, Set<String>> entry : names.entrySet()) {
            IFilter filter = definedFilters.get(entry.getKey());
            if (filter instanceof RestoredValueCountFilter && !entry.getValue().isEmpty()) {
                RestoredValueCountFilter restored = (RestoredValueCountFilter) filter;
                definedFilters.put(entry.getKey(), new RestoredValueCountFilter(
                        restored.field, entry.getValue(), restored.expression));
            } else if (filter instanceof IQueryFilter && !entry.getValue().isEmpty()) {
                definedFilters.put(entry.getKey(), new RestoredValueCountFilter(
                        resolveField(entry.getKey()), entry.getValue(), filter.toString()));
            }
        }
    }

    private String resolveField(String escapedField) throws IOException {
        for (FieldInfo info : App.get().appCase.getLeafReader().getFieldInfos()) {
            if (escape(info.name).equals(escapedField)) {
                return info.name;
            }
        }
        throw new IOException("Table-header field is unavailable: " + escapedField);
    }

    public static IResultSetFilter restoreValueCountFilter(String expression) throws IOException {
        return restoreValueCountFilter(expression, java.util.Collections.emptySet());
    }

    public static IResultSetFilter restoreValueCountFilter(String expression, Set<String> selectedNames) throws IOException {
        int separator = -1;
        boolean escaped = false;
        for (int i = 0; i < expression.length(); i++) {
            char ch = expression.charAt(i);
            if (ch == ':' && !escaped) {
                separator = i;
                break;
            }
            if (ch == '\\' && !escaped) {
                escaped = true;
            } else {
                escaped = false;
            }
        }
        if (separator < 1) throw new IOException("Invalid saved metadata value expression");
        String field = get().resolveField(expression.substring(0, separator));
        Set<String> names = new HashSet<>();
        Matcher quoted = Pattern.compile("\"([^\"]*)\"").matcher(expression);
        while (quoted.find()) names.add(quoted.group(1));
        RestoredValueCountFilter filter = new RestoredValueCountFilter(field, names, expression,
                selectedNames.isEmpty() ? names : selectedNames);
        if (filter.ranges.isEmpty() && names.isEmpty()) {
            throw new IOException("No values found in saved metadata filter");
        }
        return filter;
    }

    public static String restoredValueCountExpression(IFilter filter) {
        return filter instanceof RestoredValueCountFilter
                ? ((RestoredValueCountFilter) filter).expression : null;
    }

    private static final class RestoredValueCountFilter extends MetadataSearchable implements IResultSetFilter {
        private static final Pattern RANGE = Pattern.compile("\\[([^\\]]+) TO ([^\\]]+)\\]");
        private final String field;
        private final Set<String> names;
        private final Set<String> displayNames;
        private final String expression;
        private final List<double[]> ranges = new ArrayList<>();

        private RestoredValueCountFilter(String field, Set<String> names, String expression) throws IOException {
            this(field, names, expression, names);
        }

        private RestoredValueCountFilter(String field, Set<String> names, String expression,
                Set<String> displayNames) throws IOException {
            this.field = field;
            this.names = new HashSet<>(names);
            this.displayNames = new HashSet<>(displayNames);
            this.expression = expression;
            if (BasicProps.LENGTH.equals(field) || IndexItem.isNumeric(field)) {
                Matcher matcher = RANGE.matcher(expression);
                while (matcher.find()) {
                    try {
                        ranges.add(new double[] { Double.parseDouble(matcher.group(1)),
                                Double.parseDouble(matcher.group(2)) });
                    } catch (NumberFormatException e) {
                        throw new IOException("Invalid saved numeric range for " + field, e);
                    }
                }
            }
        }

        @Override
        public IMultiSearchResult filterResult(IMultiSearchResult src) throws IOException {
            if (!ranges.isEmpty()) {
                if (IndexItem.isNumeric(field)) {
                    MetadataSearch metadata = new MetadataSearch();
                    metadata.setIpedResult(src);
                    Set<Integer> matchingBuckets = new HashSet<>();
                    for (ValueCount value : metadata.countValues(field)) {
                        if (value instanceof RangeCount) {
                            RangeCount bucket = (RangeCount) value;
                            for (double[] range : ranges) {
                                if (Double.compare(bucket.getStart(), range[0]) == 0
                                        && Double.compare(bucket.getEnd(), range[1]) == 0) {
                                    matchingBuckets.add(bucket.getOrd());
                                }
                            }
                        }
                    }
                    if (!matchingBuckets.isEmpty()) {
                        return metadata.getIdsWithOrd((MultiSearchResult) src, field, matchingBuckets);
                    }
                }
                return filterNumericRanges(src);
            }
            MetadataSearch metadata = new MetadataSearch();
            metadata.setIpedResult(src);
            Set<Integer> ords = new HashSet<>();
            for (ValueCount value : metadata.countValues(field)) {
                if (names.contains(value.getRawVal()) || names.contains(value.getVal())) {
                    ords.add(value.getOrd());
                }
            }
            return metadata.getIdsWithOrd((MultiSearchResult) src, field, ords);
        }

        private IMultiSearchResult filterNumericRanges(IMultiSearchResult src) throws IOException {
            loadDocValues(field);
            List<iped.data.IItemId> items = new ArrayList<>();
            List<Float> scores = new ArrayList<>();
            int index = 0;
            for (iped.data.IItemId item : src.getIterator()) {
                int doc = App.get().appCase.getLuceneId(item);
                boolean matches = false;
                if (numValues != null && numValues.advanceExact(doc)) {
                    matches = inRange(numValues.longValue());
                } else if (numValuesSet != null && numValuesSet.advanceExact(doc)) {
                    for (int i = 0; i < numValuesSet.docValueCount() && !matches; i++) {
                        matches = inRange(numValuesSet.nextValue());
                    }
                }
                if (matches) {
                    items.add(item);
                    scores.add(src.getScore(index));
                }
                index++;
            }
            float[] values = new float[scores.size()];
            for (int i = 0; i < values.length; i++) values[i] = scores.get(i);
            return new MultiSearchResult(items.toArray(new iped.data.IItemId[0]), values);
        }

        private boolean inRange(long encoded) {
            double value = IndexItem.isFloat(field) ? NumericUtils.sortableIntToFloat((int) encoded)
                    : IndexItem.isDouble(field) ? NumericUtils.sortableLongToDouble(encoded) : encoded;
            for (double[] range : ranges) {
                if (Double.isNaN(value) && Double.isNaN(range[0]) && Double.isNaN(range[1])) return true;
                if (value >= range[0] && value <= range[1]) return true;
            }
            return false;
        }

        @Override
        public String toString() {
            return field + ":" + displayNames;
        }
    }

    public String toString() {
        return "Main table header filterer";
    }

    class HeaderResultSetFilter extends AbstractFilter implements IResultSetFilter {
        @Override
        public IMultiSearchResult filterResult(IMultiSearchResult src) throws ParseException, QueryNodeException, IOException {
            MultiSearchResult result = (MultiSearchResult) src;
            for (String filterField : panels.keySet()) {
                MetadataSearch internalMetadataSearch = panels.get(filterField);
                Set<Integer> ords = new HashSet<>();
                Set<ValueCount> values = selectedValues.get(escape(filterField));
                if (values != null && values.size() > 0) {
                    for (ValueCount value : values) {
                        ords.add(value.getOrd());
                    }
                    result = internalMetadataSearch.getIdsWithOrd(result, filterField, ords);
                    if (result.getLength() <= 0) {
                        return result;
                    }
                }
            }
            for (IFilter filter : definedFilters.values()) {
                if (filter instanceof IResultSetFilter) {
                    IResultSetFilter rsFilter = (IResultSetFilter) filter;
                    result = (MultiSearchResult) rsFilter.filterResult(result);
                }
                if (result.getLength() <= 0) {
                    return result;
                }
            }
            return result;
        }
    }

    @Override
    public IFilter getFilter() {
        return new HeaderResultSetFilter();
    }

    @Override
    public boolean hasFilters() {
        return definedFilters.size() > 0;
    }

    @Override
    public void clearFilter() {
        panels.clear();
        otherFilters.clear();
        definedFilters.clear();
        selectedValues.clear();
        restoredSelectionNames.clear();
        MetadataValueSearchList.clearSelectedValues();
        App.get().getFilterManager().notifyFilterChange();
    }
}
