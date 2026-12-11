package iped.app.ui.io;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.google.gson.JsonObject;

import iped.app.graph.FilterSelectedEdges;
import iped.app.timelinegraph.IpedChartsPanel;
import iped.app.ui.BookmarksTreeListener;
import iped.app.ui.CategoryTreeListener;
import iped.app.ui.ComboFilterer;
import iped.app.ui.MetadataPanel;
import iped.app.ui.TableHeaderFilterManager;
import iped.app.ui.TimelineListener;
import iped.app.ui.TreeListener;
import iped.app.ui.ai.AIFiltersTreeListener;
import iped.app.ui.filters.DuplicatesFilterer;
import iped.app.ui.filters.SearchFilterer;
import iped.app.ui.filters.SimilarDocumentFilterer;
import iped.app.ui.filters.SimilarFacesSearchFilterer;
import iped.app.ui.filters.SimilarImagesQueryFilterer;
import iped.geo.impl.GeoAreaFilterer;
import iped.geo.impl.io.GeoAreaFiltererCodec;
import iped.viewers.api.io.StateCodec;
import iped.viewers.api.IFilterer;

/** State codecs for filter owners. UI restoration listeners are registered by the owners. */
final class FiltererCodecs {
    private static final List<Entry> ENCODERS = new ArrayList<>();
    private static final Map<String, Entry> DECODERS = new HashMap<>();

    static {
        register(ComboFilterer.class, new SavedQueryFiltererCodec(), ComboFilterer::registerStateLoadListener);
        register(SearchFilterer.class, new SearchFiltererCodec(), SearchFilterer::registerStateLoadListener);
        register(DuplicatesFilterer.class, new DuplicatesFiltererCodec(), DuplicatesFilterer::registerStateLoadListener);
        register(SimilarImagesQueryFilterer.class, new SimilarImagesFiltererCodec(),
                SimilarImagesQueryFilterer::registerStateLoadListener);
        register(SimilarFacesSearchFilterer.class, new SimilarFacesFiltererCodec(),
                SimilarFacesSearchFilterer::registerStateLoadListener);
        register(SimilarDocumentFilterer.class, new SimilarDocumentsFiltererCodec());
        register(BookmarksTreeListener.class, new BookmarksFiltererCodec(),
                BookmarksTreeListener::registerStateLoadListener);
        register(CategoryTreeListener.class, new CategoriesFiltererCodec(),
                CategoryTreeListener::registerStateLoadListener);
        register(AIFiltersTreeListener.class, new AiFiltererCodec(), AIFiltersTreeListener::registerStateLoadListener);
        register(TreeListener.class, new EvidenceFiltererCodec(), TreeListener::registerStateLoadListener);
        register(TimelineListener.class, new TimelineFiltererCodec(), TimelineListener::registerStateLoadListener);
        register(MetadataPanel.class, new MetadataFiltererCodec(), MetadataPanel::registerStateLoadListener);
        register(TableHeaderFilterManager.class, new TableHeaderFiltererCodec(),
                TableHeaderFilterManager::registerStateLoadListener);
        register(GeoAreaFilterer.class, new GeoAreaFiltererCodec(), GeoAreaFilterer::registerStateLoadListener);
        register(FilterSelectedEdges.class, new GraphEdgesFiltererCodec(), FilterSelectedEdges::registerStateLoadListener);
        register(IpedChartsPanel.class, new TimelineChartFiltererCodec(), IpedChartsPanel::registerStateLoadListener);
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
            Consumer<StateCodec<IFilterer>> registerListener) {
        registerListener.accept(codec);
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

}
