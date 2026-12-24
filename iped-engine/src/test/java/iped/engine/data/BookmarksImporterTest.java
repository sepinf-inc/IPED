package iped.engine.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.data.IBookmarks;
import iped.data.IItemId;
import iped.engine.config.ConfigurationManager;
import iped.engine.data.BookmarksImporter.ImportedBookmark;
import iped.engine.data.BookmarksImporter.IncompatibleSourceCaseException;
import iped.engine.data.BookmarksImporter.SourceCaseNotFoundException;
import iped.engine.data.BookmarksImporter.UnsupportedStateFileException;
import iped.engine.lucene.SlowCompositeReaderWrapper;
import iped.engine.task.index.IndexItem;
import iped.engine.util.Util;
import iped.properties.BasicProps;

public class BookmarksImporterTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private final List<DirectoryReader> readers = new ArrayList<>();
    private Object previousConfig;

    private static Field configField() throws Exception {
        Field field = ConfigurationManager.class.getDeclaredField("singleton");
        field.setAccessible(true);
        return field;
    }

    @Before
    public void setUp() throws Exception {
        // needed to open the index of the source cases
        previousConfig = configField().get(null);
        configField().set(null, null);
        ConfigurationManager.createInstance(null);
    }

    @After
    public void tearDown() throws Exception {
        configField().set(null, previousConfig);
        for (DirectoryReader reader : readers) {
            reader.close();
        }
    }

    /** Creates a case whose items are {id, trackId, hash}, null if there is none. */
    private File newCase(String name, Object[]... items) throws Exception {
        File caseDir = new File(tempFolder.getRoot(), name);
        File module = new File(caseDir, IPEDSource.MODULE_DIR);
        new File(module, IPEDSource.LIB_DIR).mkdirs();
        new File(module, IPEDSource.DATA_DIR).mkdirs();
        writeIndex(caseDir, items);
        return caseDir;
    }

    private void writeIndex(File caseDir, Object[]... items) throws Exception {
        try (FSDirectory dir = FSDirectory.open(indexDir(caseDir).toPath());
                IndexWriter writer = new IndexWriter(dir,
                        new IndexWriterConfig().setOpenMode(IndexWriterConfig.OpenMode.CREATE))) {
            for (Object[] item : items) {
                Document doc = new Document();
                doc.add(new NumericDocValuesField(IndexItem.ID, (Integer) item[0]));
                if (item[1] != null) {
                    doc.add(new SortedDocValuesField(IndexItem.TRACK_ID, new BytesRef((String) item[1])));
                }
                if (item[2] != null) {
                    doc.add(new SortedDocValuesField(IndexItem.HASH, new BytesRef((String) item[2])));
                }
                doc.add(new StoredField(BasicProps.PATH, "path/" + item[0]));
                writer.addDocument(doc);
            }
        }
    }

    private static File indexDir(File caseDir) {
        return new File(caseDir, IPEDSource.MODULE_DIR + "/" + IPEDSource.INDEX_DIR);
    }

    private static Object[] item(int id, String trackId, String hash) {
        return new Object[] { id, trackId, hash };
    }

    private static BitmapBookmarks bookmark(File caseDir, int lastId, String name, Integer... ids) {
        BitmapBookmarks bookmarks = new BitmapBookmarks(caseDir, lastId);
        bookmarks.addBookmark(Arrays.asList(ids), bookmarks.newBookmark(name));
        return bookmarks;
    }

    /** Same content of the files created by the "Save bookmarks" menu. */
    private static File save(File file, IBookmarks... cases) throws Exception {
        Map<Integer, IBookmarks> map = new HashMap<>();
        for (int i = 0; i < cases.length; i++) {
            map.put(i, cases[i]);
        }
        Util.writeObject(new MultiBitmapBookmarks(map), file.getAbsolutePath());
        return file;
    }

    private File file(String name) {
        return new File(tempFolder.getRoot(), name);
    }

    private List<ImportedBookmark> compute(File stateFile, File... targetCases) throws Exception {
        Map<Integer, LeafReader> targets = new LinkedHashMap<>();
        for (File target : targetCases) {
            DirectoryReader reader = DirectoryReader.open(FSDirectory.open(indexDir(target).toPath()));
            readers.add(reader);
            targets.put(targets.size(), SlowCompositeReaderWrapper.wrap(reader));
        }
        return new BookmarksImporter(stateFile, targets, () -> false).computeImport();
    }

    /** @return the items found, as "sourceId:id" */
    private static String ids(ImportedBookmark bookmark) {
        TreeSet<String> ids = new TreeSet<>();
        for (IItemId id : bookmark.getTargetIds()) {
            ids.add(id.getSourceId() + ":" + id.getId());
        }
        return String.join(" ", ids);
    }

    private String importIds(File stateFile, File... targetCases) throws Exception {
        List<ImportedBookmark> imported = compute(stateFile, targetCases);
        assertEquals(1, imported.size());
        return ids(imported.get(0));
    }

    @Test
    public void testFoundAndNotFoundItems() throws Exception {
        File source = newCase("source", item(0, "a", "h0"), item(1, "b", null), item(2, "c", "h2"), item(3, null, "h3"));
        File target = newCase("target", item(7, "b", null), item(8, "a", "h0"));
        ImportedBookmark bookmark = compute(save(file("saved.iped"), bookmark(source, 3, "bk", 0, 1, 2, 3)), target).get(0);
        assertEquals("0:7 0:8", ids(bookmark));
        assertEquals(4, bookmark.getSourceItems());
        assertEquals(2, bookmark.getFoundSourceItems());
        assertEquals(1, bookmark.getSourceItemsWithoutTrackId());
        assertEquals(2, bookmark.getNotFoundItems().size());
        assertEquals("path/2", bookmark.getNotFoundItems().get(0).getPath());
    }

    @Test
    public void testBookmarksOfMulticaseAreMergedByName() throws Exception {
        File case1 = newCase("case1", item(0, "a", "h0"));
        File case2 = newCase("case2", item(0, "b", "h1"));
        File target = newCase("target", item(4, "b", "h1"), item(5, "a", "h0"));
        File saved = save(file("saved.iped"), bookmark(case1, 0, "bk", 0), bookmark(case2, 0, "bk", 0));
        assertEquals("0:4 0:5", importIds(saved, target));
    }

    @Test
    public void testSameTrackIdInMoreThanOneEvidence() throws Exception {
        File case1 = newCase("case1", item(1, "same", "h1"));
        File case2 = newCase("case2", item(1, "same", "h2"));
        File other = newCase("other", item(1, "same", "h3"));
        File noHash = newCase("noHash", item(1, "same", null));
        // the item with the same hash is preferred
        assertEquals("0:1", importIds(save(file("1.iped"), bookmark(case1, 1, "bk", 1)), case1, case2));
        assertEquals("1:1", importIds(save(file("2.iped"), bookmark(case2, 1, "bk", 1)), case1, case2));
        // the same evidence in more than one case
        assertEquals("0:1 1:1", importIds(file("1.iped"), case1, case1));
        // no item with the same hash
        assertEquals("0:1 1:1", importIds(save(file("3.iped"), bookmark(other, 1, "bk", 1)), case1, case2));
        assertEquals("0:1 1:1", importIds(save(file("4.iped"), bookmark(noHash, 1, "bk", 1)), case1, case2));
        // items found by the trackId even if the hash is not the same
        assertEquals("0:1", importIds(file("3.iped"), case1));
    }

    @Test
    public void testFileSavedInTheFolderOfAnotherCase() throws Exception {
        File source = newCase("source", item(1, "a", "h1"));
        File another = newCase("another", item(1, "b", "h2"));
        File target = newCase("target", item(8, "b", "h2"), item(9, "a", "h1"));
        for (String name : new String[] { "saved.iped", "iped/saved.iped" }) {
            assertEquals("0:9", importIds(save(new File(another, name), bookmark(source, 1, "bk", 1)), target));
        }
    }

    @Test
    public void testMovedCase() throws Exception {
        File source = newCase("source", item(1, "a", "h1"));
        File target = newCase("target", item(9, "a", "h1"));
        BitmapBookmarks bookmarks = bookmark(source, 1, "bk", 1);
        Util.writeObject(bookmarks, new File(source, "iped/bookmarks.iped").getAbsolutePath());
        save(new File(source, "saved.iped"), bookmarks);
        File outside = save(file("outside.iped"), bookmarks);

        File moved = file("moved");
        assertEquals(true, source.renameTo(moved));
        assertEquals("0:9", importIds(new File(moved, "iped/bookmarks.iped"), target));
        assertEquals("0:9", importIds(new File(moved, "saved.iped"), target));
        assertThrows(SourceCaseNotFoundException.class, () -> compute(outside, target));
    }

    @Test
    public void testSourceCaseProcessedAgain() throws Exception {
        File source = newCase("source", item(0, "a", "h0"), item(1, "b", "h1"));
        File target = newCase("target", item(9, "b", "h1"));
        BitmapBookmarks bookmarks = bookmark(source, 1, "bk", 1);
        File saved = save(file("saved.iped"), bookmarks);
        File state = new File(source, "iped/bookmarks.iped");
        Util.writeObject(bookmarks, state.getAbsolutePath());
        assertEquals("0:9", importIds(saved, target));

        // more items: the default state file is still valid, they may have been appended
        writeIndex(source, item(0, "a", "h0"), item(1, "b", "h1"), item(2, "c", "h2"));
        assertThrows(IncompatibleSourceCaseException.class, () -> compute(saved, target));
        assertEquals("0:9", importIds(state, target));

        writeIndex(source, item(0, "b", "h1"));
        assertThrows(IncompatibleSourceCaseException.class, () -> compute(saved, target));
        assertThrows(IncompatibleSourceCaseException.class, () -> compute(state, target));
    }

    @Test
    public void testUnsupportedFileAndCancel() throws Exception {
        File source = newCase("source", item(0, "a", "h0"));
        File other = tempFolder.newFile("other.iped");
        Util.writeObject("not bookmarks", other.getAbsolutePath());
        assertThrows(UnsupportedStateFileException.class, () -> compute(other, source));

        File saved = save(file("saved.iped"), bookmark(source, 0, "bk", 0));
        assertThrows(CancellationException.class,
                () -> new BookmarksImporter(saved, new LinkedHashMap<>(), () -> true).computeImport());
    }
}
