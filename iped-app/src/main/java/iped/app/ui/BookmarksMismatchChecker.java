package iped.app.ui;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import iped.data.IBookmarks;
import iped.data.IIPEDSource;

/**
 * Singleton class to check and cache bookmark highlighted terms mismatches
 * across multiple cases.
 */
public class BookmarksMismatchChecker {

    private static BookmarksMismatchChecker instance = new BookmarksMismatchChecker();

    private final Map<String, Boolean> mismatchMap = new HashMap<>();

    public static BookmarksMismatchChecker get() {
        return instance;
    }

    public void setMismatch(String bookmarkName, Boolean isMismatch) {
        if (isMismatch == null) {
            mismatchMap.remove(bookmarkName);
        } else {
            mismatchMap.put(bookmarkName, isMismatch.booleanValue());
        }
    }

    public boolean highlightedTermsMismatch(String bookmarkName) {
        if (!App.get().isMultiCase()) {
            return false; // Single case: no mismatch
        }

        // Multi-case: check the cached value or compute it
        if (mismatchMap.containsKey(bookmarkName)) {
            return mismatchMap.get(bookmarkName);
        }
        return mismatchMap.computeIfAbsent(bookmarkName, k -> highlightedTermsDiffer(k));
    }

    private boolean highlightedTermsDiffer(String bookmarkName) {
        String firstTerms = null;
        boolean firstSet = false;

        for (IIPEDSource source : App.get().appCase.getAtomicSources()) {
            IBookmarks bookmarks = source.getBookmarks();

            // Get the bookmark ID for the bookmark in the case
            int bookmarkId = bookmarks.getBookmarkId(bookmarkName);
            if (bookmarkId == -1) {
                continue; // the bookmark doesn't exist in the case
            }

            if (!firstSet) {
                firstTerms = bookmarks.getBookmarkHighlightedTerms(bookmarkId);
                firstSet = true;
            } else {
                if (!Objects.equals(firstTerms, bookmarks.getBookmarkHighlightedTerms(bookmarkId))) {
                    return true; // highlighted terms differ between cases
                }
            }
        }

        return false; // highlighted terms are the same across all cases
    }
}
