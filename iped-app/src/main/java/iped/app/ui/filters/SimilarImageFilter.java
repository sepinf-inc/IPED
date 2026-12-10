package iped.app.ui.filters;

import iped.viewers.api.AbstractFilter;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import javax.imageio.ImageIO;

import org.apache.lucene.search.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.ui.App;
import iped.app.ui.Messages;
import iped.data.IItem;
import iped.data.IItemId;
import iped.engine.search.ImageSimilarityLowScoreFilter;
import iped.engine.search.ImageSimilarityScorer;
import iped.engine.search.MultiSearchResult;
import iped.engine.search.SimilarImagesSearch;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.search.IMultiSearchResult;
import iped.viewers.api.IItemRef;
import iped.viewers.api.IMiniaturizable;
import iped.viewers.api.IQueryFilter;
import iped.viewers.api.IResultSetFilter;

public class SimilarImageFilter extends AbstractFilter implements IQueryFilter, IResultSetFilter, IMiniaturizable, IItemRef {
    private static final Logger LOGGER = LoggerFactory.getLogger(App.class);

    private final IItem refItem;
    private final IItemId refItemId;
    private String refName;
    private BufferedImage img;
    private Query query;

    public SimilarImageFilter(IItemId itemId, IItem similarImagesQueryRefItem) {
        this.refItem = similarImagesQueryRefItem;
        this.refItemId = itemId;
        if (refItem != null) {
            this.query = new SimilarImagesSearch().getQueryForSimilarImages(refItem);

            byte[] thumb = refItem.getThumb();
            if (thumb != null) {
                refName = refItem.getName();
                ByteArrayInputStream bais = new ByteArrayInputStream(thumb);
                try {
                    img = ImageIO.read(bais);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }
    }

    @Override
    public IMultiSearchResult filterResult(IMultiSearchResult src)
            throws ParseException, QueryNodeException, IOException {
        IMultiSearchResult result = src;
        if (refItem != null) {
            LOGGER.info("Starting similar image search...");
            long t = System.currentTimeMillis();
            new ImageSimilarityScorer(App.get().appCase, (MultiSearchResult) result, refItem).score();
            result = ImageSimilarityLowScoreFilter.filter(result);
            t = System.currentTimeMillis() - t;
            LOGGER.info("Similar image search took {}ms to find {} images", t, result.getLength());
        }
        return result;
    }

    @Override
    public String toString() {
        return Messages.get("FilterValue.SimilarImage") + " " + refName;
    }

    @Override
    public BufferedImage getThumb() {
        return img;
    }

    @Override
    public Query getQuery() {
        return query;
    }

    @Override
    public IItem getItemRef() {
        return refItem;
    }

    @Override
    public IItemId getItemRefId() {
        return refItemId;
    }
}
