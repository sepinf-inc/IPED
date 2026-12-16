package iped.app.ui.filters;

import iped.viewers.api.AbstractFilter;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Set;

import javax.imageio.ImageIO;

import iped.app.ui.App;
import iped.app.ui.Messages;
import iped.data.IItem;
import iped.data.IItemId;
import iped.engine.search.MultiSearchResult;
import iped.engine.search.SimilarFacesSearch;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.search.IMultiSearchResult;
import iped.viewers.api.IItemRef;
import iped.viewers.api.IMiniaturizable;
import iped.viewers.api.IQuantifiableFilter;
import iped.viewers.api.IResultSetFilter;

public class SimilarFacesSearchFilter extends AbstractFilter implements IResultSetFilter, IMiniaturizable, IItemRef, IQuantifiableFilter {
    private final IItem itemRef;
    private final IItemId itemIdRef;
    private String refName;
    private BufferedImage img;
    private SimilarFacesSearch sfs;

    public SimilarFacesSearchFilter(IItemId itemIdRef, IItem similarFacesRefItem) {
        this(itemIdRef, similarFacesRefItem, SimilarFacesSearch.getMinScore(),
                SimilarFacesSearch.getMode(), SimilarFacesSearch.getSelectedIdxs());
    }

    public SimilarFacesSearchFilter(IItemId itemIdRef, IItem similarFacesRefItem,
            int minScore, int mode, Set<Integer> selectedIdxs) {
        this.itemRef = similarFacesRefItem;
        this.itemIdRef = itemIdRef;
        sfs = new SimilarFacesSearch(App.get().appCase, itemRef, minScore, mode, selectedIdxs);
        if (itemRef != null) {
            refName = itemRef.getName();
            if (itemRef.getThumb() != null) {
                try {
                    img = ImageIO.read(new ByteArrayInputStream(itemRef.getThumb()));
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }
    }

    @Override
    public IMultiSearchResult filterResult(IMultiSearchResult src)
            throws ParseException, QueryNodeException, IOException {
        if (itemRef != null) {
            return sfs.filter((MultiSearchResult) src);
        }
        return src;
    }

    @Override
    public String toString() {
        return Messages.get("FilterValue.SimilarFace") + " " + refName;
    }

    @Override
    public BufferedImage getThumb() {
        return img;
    }

    @Override
    public IItem getItemRef() {
        return itemRef;
    }

    @Override
    public IItemId getItemRefId() {
        return itemIdRef;
    }

    @Override
    public int getQuantityValue() {
        return sfs.getFilterMinScore();
    }

    public int getSavedMode() {
        return sfs.getFilterMode();
    }

    public Set<Integer> getSavedSelectedIdxs() {
        return sfs.getFilterSelectedIdxs();
    }

    @Override
    public void setQuantityValue(int value) {
        SimilarFacesSearch.setMinScore(value);
        sfs = new SimilarFacesSearch(App.get().appCase, itemRef, value, sfs.getFilterMode(), sfs.getFilterSelectedIdxs());
    }
}
