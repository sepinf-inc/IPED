package iped.app.ui.io;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import org.apache.commons.codec.digest.DigestUtils;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import iped.app.ui.App;
import iped.app.ui.CombinedFilterTreeModel;
import iped.app.ui.FilterManager;
import iped.app.ui.FiltersPanel;
import iped.app.ui.filterdecisiontree.CombinedFilterer;
import iped.app.ui.filterdecisiontree.DecisionNode;
import iped.app.ui.filterdecisiontree.FilterNode;
import iped.app.ui.filterdecisiontree.OperandNode;
import iped.app.ui.filterdecisiontree.OperandNode.Operand;
import iped.data.IItem;
import iped.data.IItemId;
import iped.engine.data.Item;
import iped.engine.data.ItemId;
import iped.engine.search.MultiSearchResult;
import iped.properties.ExtraProperties;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IItemRef;

/**
 * Versioned, explicit JSON representation of the decision tree and its filters.
 */
public final class FilterStateIO {
    private static final int VERSION = 1;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private FilterStateIO() {
    }

    public static void saveCombined(File file, CombinedFilterer combined, boolean enabled, String displayName,
            FilterStateRegistry registry) throws IOException {
        Encoder encoder = new Encoder(registry);
        JsonObject document = new JsonObject();
        document.addProperty("format", "iped-filter-state");
        document.addProperty("version", VERSION);
        document.addProperty("kind", "combined");
        document.addProperty("name", requiredName(displayName));
        document.addProperty("enabled", enabled);
        document.add("tree", encoder.node(combined.getRootNode()));
        document.add("filters", encoder.definitions);
        write(file, document);
    }

    public static void saveManager(File file, FilterManager manager, FiltersPanel panel, String displayName)
            throws IOException {
        write(file, managerDocument(manager, panel, displayName));
    }

    public static String snapshotManager(FilterManager manager, FiltersPanel panel) throws IOException {
        return GSON.toJson(managerDocument(manager, panel, "Filter history"));
    }

    private static JsonObject managerDocument(FilterManager manager, FiltersPanel panel, String displayName)
            throws IOException {
        Encoder encoder = new Encoder(manager.getFilterStateRegistry());
        JsonObject document = new JsonObject();
        document.addProperty("format", "iped-filter-state");
        document.addProperty("version", VERSION);
        document.addProperty("kind", "manager");
        document.addProperty("name", requiredName(displayName));
        document.add("tree", encoder.node(panel.getCombinedFilterer().getRootNode()));
        document.addProperty("combinedEnabled", manager.isFiltererEnabled(panel.getCombinedFilterer()));
        JsonArray owners = new JsonArray();
        Set<String> ownerIds = new java.util.HashSet<>();
        for (IFilterer owner : manager.getFilterers()) {
            if (owner == panel.getCombinedFilterer()) {
                continue;
            }
            String ownerId = FiltererCodecs.id(owner);
            JsonObject ownerState = FiltererCodecs.save(owner, new SaveContext(encoder));
            if (!ownerIds.add(ownerId))
                throw new IOException("Duplicate filterer type ID: " + ownerId);
            JsonObject state = new JsonObject();
            state.addProperty("owner", ownerId);
            state.addProperty("enabled", manager.isFiltererEnabled(owner));
            JsonArray refs = new JsonArray();
            List<IFilter> defined = owner.hasFilters() ? owner.getDefinedFilters() : null;
            if (defined != null) {
                for (IFilter filter : defined) {
                    refs.add(encoder.filterId(filter));
                }
            }
            state.add("filters", refs);
            for (Map.Entry<String, JsonElement> entry : ownerState.entrySet()) {
                state.add(entry.getKey(), entry.getValue());
            }
            owners.add(state);
        }
        document.add("filterers", owners);
        document.add("filters", encoder.definitions);
        return document;
    }

    private static void write(File file, JsonObject document) throws IOException {
        Path destination = file.toPath().toAbsolutePath();
        Path temporary = Files.createTempFile(destination.getParent(), ".iped-filter-state-", ".json");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                GSON.toJson(document, writer);
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String requiredName(String name) throws IOException {
        if (name == null || name.trim().isEmpty()) {
            throw new IOException("Filter state name is required");
        }
        return name.trim();
    }

    public static void loadManager(File file, FilterManager manager, FiltersPanel panel) throws IOException {
        loadManager(read(file, "manager"), manager, panel);
    }

    public static void restoreManager(String snapshot, FilterManager manager, FiltersPanel panel) throws IOException {
        JsonObject document;
        try {
            document = JsonParser.parseString(snapshot).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Invalid filter JSON", e);
        }
        validateDocument(document, "manager");

        loadManager(document, manager, panel);
    }

    private static void loadManager(JsonObject document, FilterManager manager, FiltersPanel panel) throws IOException {
        if (!document.has("combinedEnabled"))
            throw new IOException("Missing combined-filter enabled state");

        boolean combinedEnabled = document.get("combinedEnabled").getAsBoolean();

        manager.getFilterStateRegistry().validateDefinitions(document.getAsJsonObject("filters"));

        Decoder decoder = new Decoder(document.getAsJsonObject("filters"), manager.getFilterStateRegistry());
        CombinedFilterTreeModel model = new CombinedFilterTreeModel(panel.getCombinedFilterer(), false);

        OperandNode root = decoder.operand(document.getAsJsonObject("tree"), model);
        JsonArray owners = document.getAsJsonArray("filterers");

        if (owners == null) {
            throw new IOException("Missing filterer states");
        }

        Map<String, IFilterer> current = new HashMap<>();

        for (IFilterer owner : manager.getFilterers()) {
            if (owner != panel.getCombinedFilterer()) {
                String id = FiltererCodecs.id(owner);
                if (current.put(id, owner) != null)
                    throw new IOException("Duplicate filterer type ID: " + id);
            }
        }

        Set<String> savedIds = new java.util.HashSet<>();
        // Build and validate all filters and bookmarks before changing live state.
        for (JsonElement element : owners) {
            JsonObject state = element.getAsJsonObject();
            String id = string(state, "owner");
            if (!savedIds.add(id))
                throw new IOException("Duplicate saved filterer ID: " + id);
            if (!current.containsKey(id)) {
                throw new IOException("Filterer unavailable in this case: " + id);
            }
            for (JsonElement ref : state.getAsJsonArray("filters")) {
                decoder.filter(ref.getAsString());
            }
            FiltererCodecs.validate(current.get(id), state);
        }

        manager.setRestoringState(true);
        try {
            for (Map.Entry<String, IFilterer> entry : current.entrySet()) {
                if (!savedIds.contains(entry.getKey())) {
                    entry.getValue().clearFilter();
                    manager.setFiltererEnabled(entry.getValue(), false);
                }
            }
            for (JsonElement element : owners) {
                JsonObject state = element.getAsJsonObject();
                IFilterer owner = current.get(string(state, "owner"));
                List<IFilter> filters = new ArrayList<>();
                for (JsonElement ref : state.getAsJsonArray("filters")) {
                    filters.add(decoder.filter(ref.getAsString()));
                }
                FiltererCodecs.load(owner, state, new LoadContext(decoder, owner, filters));
                manager.setFiltererEnabled(owner, state.get("enabled").getAsBoolean());
            }
            panel.installCombinedTree(model, root, combinedEnabled, decoder.filters.values());
            panel.refreshFiltersTree();
            App.get().refreshFilterIndicators();
        } finally {
            manager.setRestoringState(false);
        }
        Future<MultiSearchResult> result = App.get().getAppListener().futureUpdateFileListing();
        App.get().metadataPanel.completeRestoredSelection(result);
    }

    private static JsonObject read(File file, String kind) throws IOException {
        JsonObject document;
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            document = JsonParser.parseReader(reader).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Invalid filter JSON", e);
        }
        validateDocument(document, kind);
        return document;
    }

    private static void validateDocument(JsonObject document, String kind) throws IOException {
        if (!"iped-filter-state".equals(string(document, "format"))
                || integer(document, "version") != VERSION || !kind.equals(string(document, "kind"))) {
            throw new IOException("Unsupported filter-state format or version");
        }
    }

    public static String readName(File file, boolean combined) throws IOException {
        JsonObject document = read(file, combined ? "combined" : "manager");
        JsonElement name = document.get("name");
        return name == null || name.isJsonNull() ? null : name.getAsString().trim();
    }

    public static boolean loadCombined(File file, CombinedFilterer combined, javax.swing.JTree tree,
            FilterStateRegistry registry) throws IOException {
        JsonObject document = read(file, "combined");
        if (!document.has("enabled"))
            throw new IOException("Missing combined-filter enabled state");
        boolean enabled = document.get("enabled").getAsBoolean();
        registry.validateDefinitions(document.getAsJsonObject("filters"));
        Decoder decoder = new Decoder(document.getAsJsonObject("filters"), registry);
        CombinedFilterTreeModel model = new CombinedFilterTreeModel(combined, false);
        OperandNode root = decoder.operand(document.getAsJsonObject("tree"), model);
        combined.replaceTree(root, decoder.filters.values());
        tree.setModel(model);
        return enabled;
    }

    static String string(JsonObject object, String name) throws IOException {
        JsonElement element = object == null ? null : object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IOException("Missing or invalid '" + name + "' in filter state");
        }
        return element.getAsString();
    }

    static int integer(JsonObject object, String name) throws IOException {
        try {
            return object.get(name).getAsInt();
        } catch (RuntimeException e) {
            throw new IOException("Missing or invalid '" + name + "' in filter state", e);
        }
    }

    static double number(JsonObject object, String name) throws IOException {
        try {
            return object.get(name).getAsDouble();
        } catch (RuntimeException e) {
            throw new IOException("Missing or invalid '" + name + "' in filter state", e);
        }
    }

    static final class Encoder {
        final FilterStateRegistry registry;
        final IdentityHashMap<IFilter, String> ids = new IdentityHashMap<>();
        final JsonObject definitions = new JsonObject();

        Encoder(FilterStateRegistry registry) {
            this.registry = registry;
        }

        String filterId(IFilter filter) throws IOException {
            String id = ids.get(filter);
            if (id == null) {
                id = "f" + (ids.size() + 1);
                ids.put(filter, id);
                definitions.add(id, encode(filter));
            }
            return id;
        }

        JsonObject node(DecisionNode node) throws IOException {
            JsonObject state = new JsonObject();
            state.addProperty("inverted", node.isInverted());
            if (node instanceof OperandNode) {
                OperandNode operand = (OperandNode) node;
                state.addProperty("operand", operand.getOperand().name());
                JsonArray children = new JsonArray();
                for (DecisionNode child : operand.getChildren()) {
                    children.add(node(child));
                }
                state.add("children", children);
            } else if (node instanceof FilterNode) {
                IFilter filter = ((FilterNode) node).getFilter();
                state.addProperty("filter", filterId(filter));
            } else {
                throw new IOException("Unknown decision node: " + node.getClass().getName());
            }
            return state;
        }

        private JsonObject encode(IFilter filter) throws IOException {
            return registry.save(filter, new SaveContext(this));
        }

        void itemReference(JsonObject state, IItemRef reference, String vectorName) throws IOException {
            IItem item = reference.getItemRef();
            if (item == null) {
                throw new IOException("Item reference is unavailable");
            }
            IItemId id = reference.getItemRefId();
            if (id != null) {
                state.addProperty("sourceId", id.getSourceId());
                state.addProperty("itemId", id.getId());
            }
            state.addProperty("name", item.getName());
            if (item.getHash() != null) {
                state.addProperty("hash", item.getHash());
            }
            String sha256 = item.getMetadata() == null ? null : item.getMetadata().get("sha-256");
            if (sha256 == null && item.getHash() != null && item.getHash().matches("(?i)[0-9a-f]{64}")) {
                sha256 = item.getHash();
            }
            if (sha256 == null) {
                try (InputStream input = item.getBufferedInputStream()) {
                    if (input != null)
                        sha256 = DigestUtils.sha256Hex(input);
                } catch (IOException e) {
                    if (item.getThumb() == null)
                        throw new IOException("Cannot calculate reference SHA-256", e);
                }
            }
            if (sha256 == null && item.getThumb() != null) {
                sha256 = DigestUtils.sha256Hex(item.getThumb());
            }
            if (sha256 != null) {
                state.addProperty("sha256", sha256);
            }
            if (item.getIdInDataSource() != null) {
                state.addProperty("idInDataSource", item.getIdInDataSource());
            }
            Object globalId = item.getExtraAttribute(ExtraProperties.GLOBAL_ID);
            if (globalId != null) {
                state.addProperty("globalId", globalId.toString());
            }
            if (item.getMediaType() != null) {
                state.addProperty("mediaType", item.getMediaType().toString());
            } else if (vectorName != null) {
                state.addProperty("mediaType", "image/jpeg");
            }
            if (vectorName != null) {
                byte[] image = item.getThumb();
                if (image == null) {
                    try (InputStream input = item.getBufferedInputStream()) {
                        if (input != null)
                            image = input.readAllBytes();
                    }
                }
                if (image == null)
                    throw new IOException("Missing reference image bytes");
                state.addProperty("imageBase64", Base64.getEncoder().encodeToString(image));
            } else if (item.getThumb() != null) {
                state.addProperty("imageBase64", Base64.getEncoder().encodeToString(item.getThumb()));
            }
            if (vectorName != null) {
                Object vector = item.getExtraAttribute(vectorName);
                if (vector instanceof byte[]) {
                    state.addProperty("vectorBase64", Base64.getEncoder().encodeToString((byte[]) vector));
                } else if (vector instanceof List) {
                    JsonArray vectors = new JsonArray();
                    for (Object value : (List<?>) vector) {
                        if (!(value instanceof byte[])) {
                            throw new IOException("Unexpected reference vector type");
                        }
                        vectors.add(Base64.getEncoder().encodeToString((byte[]) value));
                    }
                    state.add("vectorsBase64", vectors);
                } else {
                    throw new IOException("Missing reference vector: " + vectorName);
                }
            }
        }
    }

    static final class Decoder {
        final FilterStateRegistry registry;
        final JsonObject definitions;
        final Map<String, IFilter> filters = new HashMap<>();

        Decoder(JsonObject definitions, FilterStateRegistry registry) throws IOException {
            if (definitions == null) {
                throw new IOException("Missing filter definitions");
            }
            this.definitions = definitions;
            this.registry = registry;
        }

        OperandNode operand(JsonObject state, CombinedFilterTreeModel model) throws IOException {
            if (state == null || !state.has("operand")) {
                throw new IOException("Expected an AND/OR node");
            }
            Operand op;
            try {
                op = Operand.valueOf(string(state, "operand"));
            } catch (IllegalArgumentException e) {
                throw new IOException("Unknown operand", e);
            }
            OperandNode node = new OperandNode(op, model);
            node.setInverted(state.get("inverted").getAsBoolean());
            JsonArray children = state.getAsJsonArray("children");
            if (children == null) {
                throw new IOException("Missing decision node children");
            }
            for (JsonElement element : children) {
                JsonObject child = element.getAsJsonObject();
                if (child.has("operand")) {
                    node.addDecisionNode(operand(child, model));
                } else {
                    IFilter filter = filter(string(child, "filter"));
                    FilterNode leaf = new FilterNode(filter, model);
                    leaf.setInverted(child.get("inverted").getAsBoolean());
                    node.addFilter(leaf);
                }
            }
            return node;
        }

        IFilter filter(String id) throws IOException {
            IFilter existing = filters.get(id);
            if (existing != null) {
                return existing;
            }
            JsonObject state = definitions.getAsJsonObject(id);
            if (state == null) {
                throw new IOException("Missing filter definition: " + id);
            }
            IFilter restored = registry.load(state, new LoadContext(this));
            filters.put(id, restored);
            return restored;
        }

        IItemId itemId(JsonObject state, String vectorName) {
            IItem item = currentCaseItem(state);
            return item == null || (vectorName != null && item.getExtraAttribute(vectorName) == null) ? null
                    : new ItemId(state.get("sourceId").getAsInt(), state.get("itemId").getAsInt());
        }

        private IItem currentCaseItem(JsonObject state) {
            if (!state.has("sourceId") || !state.has("itemId"))
                return null;
            try {
                IItem item = App.get().appCase.getItemByItemId(
                        new ItemId(state.get("sourceId").getAsInt(), state.get("itemId").getAsInt()));
                if (item == null || !state.get("name").getAsString().equals(item.getName()))
                    return null;
                if (state.has("hash") && !state.get("hash").getAsString().equalsIgnoreCase(item.getHash()))
                    return null;
                if (state.has("globalId")) {
                    Object global = item.getExtraAttribute(ExtraProperties.GLOBAL_ID);
                    if (global == null || !state.get("globalId").getAsString().equals(global.toString()))
                        return null;
                }
                return item;
            } catch (RuntimeException e) {
                return null;
            }
        }

        IItem reference(JsonObject state, String vectorName) throws IOException {
            IItem current = currentCaseItem(state);
            if (current != null && (vectorName == null || current.getExtraAttribute(vectorName) != null))
                return current;
            Item item = new Item();
            item.setName(string(state, "name"));
            if (state.has("hash")) {
                item.setHash(state.get("hash").getAsString());
            }
            if (state.has("sha256")) {
                item.getMetadata().set("sha-256", state.get("sha256").getAsString());
            }
            if (state.has("globalId")) {
                item.setExtraAttribute(ExtraProperties.GLOBAL_ID, state.get("globalId").getAsString());
            }
            if (state.has("mediaType")) {
                item.setMediaTypeStr(state.get("mediaType").getAsString());
            }
            if (state.has("imageBase64")) {
                item.setThumb(Base64.getDecoder().decode(state.get("imageBase64").getAsString()));
            }
            if (vectorName != null) {
                if (state.has("vectorBase64")) {
                    item.setExtraAttribute(vectorName,
                            Base64.getDecoder().decode(state.get("vectorBase64").getAsString()));
                } else if (state.has("vectorsBase64")) {
                    List<byte[]> vectors = new ArrayList<>();
                    for (JsonElement value : state.getAsJsonArray("vectorsBase64")) {
                        vectors.add(Base64.getDecoder().decode(value.getAsString()));
                    }
                    item.setExtraAttribute(vectorName, vectors);
                } else {
                    throw new IOException("Missing reference vector: " + vectorName);
                }
            }
            return item;
        }
    }

}
