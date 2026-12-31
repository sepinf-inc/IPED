package iped.engine.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Map;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.data.IItem;
import iped.engine.data.Item;
import iped.engine.task.index.IndexItem;
import iped.utils.HashValue;

public class ParentIdsTest {

    private static final String TRACK_1 = "0123456789abcdef0123456789abcdef";
    private static final String TRACK_2 = "fedcba9876543210fedcba9876543210";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ParentIds parentIds;

    @Before
    public void setUp() throws Exception {
        assertTrue(new File(tmp.getRoot(), "data").mkdir());
        parentIds = new ParentIds(tmp.getRoot());
    }

    private static IItem createChild(int parentId, String parentTrackId) {
        Item item = new Item();
        item.setParentId(parentId);
        item.setExtraAttribute(IndexItem.PARENT_TRACK_ID, parentTrackId);
        return item;
    }

    @Test
    public void testParentsAreSavedOnceWithEachCommit() throws Exception {
        parentIds.addParentOf(new Item());
        parentIds.addParentOf(createChild(7, TRACK_1));
        parentIds.addParentOf(createChild(7, TRACK_1));
        assertTrue(parentIds.load().isEmpty());
        parentIds.commit();
        assertEquals(Map.of(new HashValue(TRACK_1), 7), parentIds.load());

        parentIds.addParentOf(createChild(7, TRACK_1));
        parentIds.addParentOf(createChild(300, TRACK_2));
        parentIds.commit();
        parentIds.commit();
        assertEquals(Map.of(new HashValue(TRACK_1), 7, new HashValue(TRACK_2), 300), parentIds.load());
        assertEquals(2 * 20, new File(tmp.getRoot(), "data/parentIds.dat").length());

        parentIds.delete();
        assertTrue(new ParentIds(tmp.getRoot()).load().isEmpty());
    }

    @Test
    public void testIncompleteRecordIsReplaced() throws Exception {
        parentIds.addParentOf(createChild(7, TRACK_1));
        parentIds.commit();
        // the processing was killed while saving the next one
        Files.write(new File(tmp.getRoot(), "data/parentIds.dat").toPath(), new byte[9], StandardOpenOption.APPEND);

        ParentIds resumed = new ParentIds(tmp.getRoot());
        assertEquals(Map.of(new HashValue(TRACK_1), 7), resumed.load());
        resumed.addParentOf(createChild(300, TRACK_2));
        resumed.commit();
        assertEquals(Map.of(new HashValue(TRACK_1), 7, new HashValue(TRACK_2), 300), resumed.load());
    }
}
