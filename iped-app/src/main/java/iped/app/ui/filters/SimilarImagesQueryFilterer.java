package iped.app.ui.filters;

import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.search.Query;

import iped.app.ui.App;
import iped.data.IItem;
import iped.data.IItemId;
import iped.engine.search.SimilarImagesSearch;
import iped.viewers.api.IFilter;
import iped.viewers.api.IFilterer;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.IQueryFilterer;
import iped.viewers.api.IResultSetFilterer;
import iped.viewers.api.io.StateCodec;

public class SimilarImagesQueryFilterer implements IQueryFilterer, IResultSetFilterer {
    public static void registerStateLoadListener(StateCodec<IFilterer> codec) {
        codec.addLoadListener((owner, state, ctx) -> {
            SimilarImagesQueryFilterer filterer = (SimilarImagesQueryFilterer) owner;
            filterer.clearFilter();
            if (!ctx.ownerFilters().isEmpty()) {
                SimilarImageFilter filter = (SimilarImageFilter) ctx.ownerFilters().get(0);
                filterer.app.setSimilarImagesQueryRefItem(filter.getItemRefId(), filter.getItemRef());
                filterer.restore(filter);
                filterer.app.similarImageFilterPanel.setCurrentItem(filter.getItemRef(), filter.getItemRefId() == null);
                filterer.app.similarImageFilterPanel.setVisible(filter.getItemRef() != null);
            }
        });
    }
    private final App app;
    private IItem item;
    private SimilarImageFilter imageFilter;

    public SimilarImagesQueryFilterer(App app) {
        this.app = app;
    }

    @Override
    public List getDefinedFilters() {
        ArrayList<IQueryFilter> result = new ArrayList<>();
        if (item != null) {
            result.add(imageFilter);
        }
        return result;
    }

    @Override
    public boolean hasFiltersApplied() {
        return item != null;
    }

    @Override
    public Query getQuery() {
        if (item != null) {
            return new SimilarImagesSearch().getQueryForSimilarImages(item);
        }
        return null;
    }

    @Override
    public IFilter getFilter() {
        if (item != null) {
            return imageFilter;
        }
        return null;
    }

    @Override
    public boolean hasFilters() {
        return item != null;
    }

    @Override
    public void clearFilter() {
        item = null;
        app.similarImageFilterPanel.clearFilter();
    }

    public void setItem(IItemId itemId, IItem similarImagesFilterer) {
        item = similarImagesFilterer;
        imageFilter = new SimilarImageFilter(itemId, item);
    }

    public void restore(SimilarImageFilter restored) {
        item = restored.getItemRef();
        imageFilter = restored;
    }
}
