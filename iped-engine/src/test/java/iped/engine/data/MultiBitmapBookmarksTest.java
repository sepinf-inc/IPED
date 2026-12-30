package iped.engine.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.data.IBookmarks;
import iped.data.IItemId;
import iped.engine.search.MultiSearchResult;
import iped.engine.util.Util;
import iped.search.IMultiSearchResult;

public class MultiBitmapBookmarksTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    /** Creates the bookmarks of one case, with item ids from 0 to 10. */
    private BitmapBookmarks newCase() throws Exception {
        return new BitmapBookmarks(tempFolder.newFolder(), 10);
    }

    /** Multicase bookmarks, the sourceId of each case is its position. */
    private MultiBitmapBookmarks newMulti(BitmapBookmarks... cases) {
        Map<Integer, IBookmarks> map = new HashMap<>();
        for (int i = 0; i < cases.length; i++) {
            map.put(i, cases[i]);
        }
        return new MultiBitmapBookmarks(map);
    }

    private IMultiSearchResult filter(IItemId... items) {
        return new MultiSearchResult(items, new float[items.length]);
    }

    private MultiBitmapBookmarks serializedCopy(MultiBitmapBookmarks original) throws Exception {
        File file = tempFolder.newFile();
        Util.writeObject(original, file.getAbsolutePath());
        return (MultiBitmapBookmarks) Util.readObject(file.getAbsolutePath());
    }

    /** Files saved before the highlighted terms were added don't have them. */
    @Test
    public void testLoadFileWithoutHighlightedTerms() throws Exception {
        BitmapBookmarks bitmapCase = newCase();
        Bookmarks oldFormatCase = new Bookmarks(10, 10, tempFolder.newFolder());
        for (IBookmarks oldCase : new IBookmarks[] { bitmapCase, oldFormatCase }) {
            oldCase.newBookmark("bookmark");
            Field field = oldCase.getClass().getDeclaredField("bookmarkHighlightedTerms");
            field.setAccessible(true);
            field.set(oldCase, null);
            File file = tempFolder.newFile();
            new MultiBitmapBookmarks(new HashMap<>(Map.of(0, oldCase))).saveState(file);

            MultiBitmapBookmarks multi = newMulti(newCase());
            multi.loadState(file);
            assertNull(multi.getBookmarkHighlightedTerms("bookmark"));
            multi.setBookmarkHighlightedTerms("bookmark", "a");
            assertEquals("a", multi.getBookmarkHighlightedTerms("bookmark"));
            multi.newBookmark("other");
            multi.delBookmark("bookmark");
        }
    }

    /**
     * A copy obtained by serialization (the same round trip used by ReportDialog
     * and IPEDReader) must still be usable: methods that invalidate the transient
     * caches must not throw.
     */
    @Test
    public void testDeserializedCopyCanInvalidateCaches() throws Exception {
        MultiBitmapBookmarks copy = serializedCopy(new MultiBitmapBookmarks(new ArrayList<IPEDSource>()));
        assertNotNull(copy);

        // removeBookmark() and getBookmarksUnions() (used by retainOnly) use the
        // transient bsetCache field
        copy.removeBookmark(new ItemIdSet(), "any");
        copy.getBookmarksUnions(Collections.singleton("any"));
    }

    @Test
    public void testRetainOnlyBookmarks() throws Exception {
        BitmapBookmarks bm = newCase();
        int b = bm.newBookmark("bookmark");
        bm.addBookmark(Arrays.asList(1, 2), b);
        MultiBitmapBookmarks multi = newMulti(bm);

        multi.retainOnly(filter(new ItemId(0, 1)));

        assertTrue(bm.hasBookmark(1, b)); // in the filter: keeps the bookmark
        assertFalse(bm.hasBookmark(2, b)); // outside the filter: loses it
    }

    @Test
    public void testRetainOnlyChecked() throws Exception {
        BitmapBookmarks bm = newCase();
        bm.setChecked(true, 3);
        bm.setChecked(true, 4);
        MultiBitmapBookmarks multi = newMulti(bm);

        multi.retainOnly(filter(new ItemId(0, 3)));

        assertTrue(bm.isChecked(3)); // in the filter: still checked
        assertFalse(bm.isChecked(4)); // outside the filter: unchecked
    }

    @Test
    public void testRetainOnlyMulticaseSameId() throws Exception {
        // the same id 1 in two cases, only the one in case 0 is in the filter
        BitmapBookmarks case0 = newCase();
        BitmapBookmarks case1 = newCase();
        int b0 = case0.newBookmark("bookmark");
        int b1 = case1.newBookmark("bookmark");
        case0.addBookmark(Arrays.asList(1), b0);
        case1.addBookmark(Arrays.asList(1), b1);
        case0.setChecked(true, 1);
        case1.setChecked(true, 1);
        MultiBitmapBookmarks multi = newMulti(case0, case1);

        multi.retainOnly(filter(new ItemId(0, 1)));

        assertTrue(case0.hasBookmark(1, b0));
        assertTrue(case0.isChecked(1));
        assertFalse(case1.hasBookmark(1, b1));
        assertFalse(case1.isChecked(1));
    }

    @Test
    public void testRetainOnlyMulticaseFilterInOtherCase() throws Exception {
        // the same id 1 in two cases, only the one in case 1 is in the filter
        BitmapBookmarks case0 = newCase();
        BitmapBookmarks case1 = newCase();
        int b0 = case0.newBookmark("bookmark");
        int b1 = case1.newBookmark("bookmark");
        case0.addBookmark(Arrays.asList(1), b0);
        case1.addBookmark(Arrays.asList(1), b1);
        case0.setChecked(true, 1);
        case1.setChecked(true, 1);
        MultiBitmapBookmarks multi = newMulti(case0, case1);

        multi.retainOnly(filter(new ItemId(1, 1)));

        assertFalse(case0.hasBookmark(1, b0));
        assertTrue(case1.hasBookmark(1, b1));
        assertFalse(case0.isChecked(1));
        assertTrue(case1.isChecked(1));
    }

    @Test
    public void testRetainOnlyOnCopyKeepsOriginal() throws Exception {
        BitmapBookmarks bm = newCase();
        int b = bm.newBookmark("bookmark");
        bm.addBookmark(Arrays.asList(1, 2), b);
        bm.setChecked(true, 3);
        MultiBitmapBookmarks original = newMulti(bm);

        MultiBitmapBookmarks copy = serializedCopy(original);
        copy.retainOnly(filter()); // empty filter: removes everything from the copy

        assertFalse(copy.hasItemsToReport());
        // the original is unchanged
        assertTrue(bm.hasBookmark(1, b));
        assertTrue(bm.hasBookmark(2, b));
        assertTrue(bm.isChecked(3));
    }

    @Test
    public void testHasItemsToReport() throws Exception {
        BitmapBookmarks bm = newCase();
        int b = bm.newBookmark("bookmark");
        bm.addBookmark(Arrays.asList(1, 2), b);
        MultiBitmapBookmarks multi = newMulti(bm);

        // bookmark not selected to be in the report, nothing checked
        assertFalse(multi.hasItemsToReport());

        bm.setInReport(b, true);
        assertTrue(multi.hasItemsToReport());

        // filter without bookmarked items: the report would be empty
        multi.retainOnly(filter(new ItemId(0, 5)));
        assertFalse(multi.hasItemsToReport());
    }

    @Test
    public void testHasItemsToReportChecked() throws Exception {
        BitmapBookmarks bm = newCase();
        MultiBitmapBookmarks multi = newMulti(bm);
        assertFalse(multi.hasItemsToReport());

        bm.setChecked(true, 3);
        assertTrue(multi.hasItemsToReport());
    }

    @Test
    public void testCheckedItemsDoNotReplaceFilteredOutBookmarks() throws Exception {
        // the report would have the item 1 of the bookmark, not the checked item
        BitmapBookmarks case0 = newCase();
        int b0 = case0.newBookmark("bookmark");
        case0.setInReport(b0, true);
        case0.addBookmark(Arrays.asList(1), b0);
        case0.setChecked(true, 3);
        // there are no bookmarks in this case, so its checked items would be used
        BitmapBookmarks case1 = newCase();
        case1.setChecked(true, 3);

        MultiBitmapBookmarks single = newMulti(case0);
        MultiBitmapBookmarks copy = serializedCopy(single);
        copy.retainOnly(filter(new ItemId(0, 3)));
        assertFalse(copy.hasItemsToReport());

        newMulti(case0, case1).retainOnly(filter(new ItemId(0, 3), new ItemId(1, 3)));
        assertFalse(case0.hasItemsInReport());
        assertFalse(case0.isChecked(3));
        assertTrue(case1.isChecked(3));
    }

    @Test
    public void testRenameToNameUsedBefore() throws Exception {
        BitmapBookmarks bm = newCase();
        bm.addBookmark(Arrays.asList(1), bm.newBookmark("a"));
        bm.addBookmark(Arrays.asList(2), bm.newBookmark("b"));
        MultiBitmapBookmarks multi = newMulti(bm);
        assertTrue(multi.getBookmarksUnions(Collections.singleton("a"))[0].contains(1));

        multi.renameBookmark("a", "c");
        multi.renameBookmark("b", "a");

        assertFalse(multi.getBookmarksUnions(Collections.singleton("a"))[0].contains(1));
        assertTrue(multi.getBookmarksUnions(Collections.singleton("a"))[0].contains(2));
    }

    @Test
    public void testJoinHighlightedTerms() throws Exception {
        BitmapBookmarks case0 = newCase();
        BitmapBookmarks case1 = newCase();
        BitmapBookmarks case2 = newCase(); // does not have the bookmark
        case0.setBookmarkHighlightedTerms(case0.newBookmark("bookmark"), "b\na");
        case1.setBookmarkHighlightedTerms(case1.newBookmark("bookmark"), "a\nc");
        MultiBitmapBookmarks multi = newMulti(case0, case1, case2);

        assertEquals("b\na\nc", multi.getBookmarkHighlightedTerms("bookmark"));
        assertNull(multi.getBookmarkHighlightedTerms("other"));
        assertNull(MultiBookmarks.joinHighlightedTerms(Arrays.asList(null, " ")));
        assertEquals("a", MultiBookmarks.joinHighlightedTerms(Arrays.asList(null, "a")));
    }
}
