package iped.app.ui;

import iped.viewers.api.AbstractFilter;

import java.io.IOException;
import java.util.Set;

import org.roaringbitmap.RoaringBitmap;

import iped.data.IMultiBookmarks;
import iped.engine.data.MultiBitmapBookmarks;
import iped.engine.search.MultiSearchResult;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.search.IMultiSearchResult;
import iped.viewers.api.IBitmapFilter;
import iped.viewers.api.IMutableFilter;
import iped.viewers.api.IResultSetFilter;

public class BookMarkFilter extends AbstractFilter implements IResultSetFilter, IMutableFilter, IBitmapFilter {
    Set<String> bookmark;

    public Set<String> getBookmarkNames() {
        return bookmark;
    }

    public BookMarkFilter(Set<String> bookmark2) {
        this.bookmark = bookmark2;
    }

    @Override
    public IMultiSearchResult filterResult(IMultiSearchResult src) throws ParseException, QueryNodeException, IOException {
        return (MultiSearchResult) App.get().appCase.getMultiBookmarks().filterBookmarks(src, (Set<String>) bookmark);
    }

    public String toString() {
        return bookmark.toString();
    }

    @Override
    public RoaringBitmap[] getBitmap() {
        IMultiBookmarks mm = App.get().appCase.getMultiBookmarks();
        if (mm instanceof MultiBitmapBookmarks) {
            return ((MultiBitmapBookmarks) mm).getBookmarksUnions(bookmark);
        }
        return null;
    }
};
