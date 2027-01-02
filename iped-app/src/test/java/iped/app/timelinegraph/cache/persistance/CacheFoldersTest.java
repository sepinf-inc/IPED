package iped.app.timelinegraph.cache.persistance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.TimeZone;

import org.jfree.data.time.Day;
import org.jfree.data.time.Hour;
import org.jfree.data.time.Second;
import org.jfree.data.time.TimePeriod;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.jfextensions.model.Minute;

public class CacheFoldersTest {

    private static final TimeZone CUIABA = TimeZone.getTimeZone("America/Cuiaba");
    private static final TimeZone TOKYO = TimeZone.getTimeZone("Asia/Tokyo");

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private CacheFolders folders;

    @Before
    public void setUp() {
        folders = new CacheFolders(tmp.getRoot());
    }

    private void createCache(Class<? extends TimePeriod> period, TimeZone timeZone, int state) throws IOException {
        File dir = new File(folders.getFolder(timeZone), period.getSimpleName());
        dir.mkdirs();
        try (DataOutputStream dos = new DataOutputStream(new FileOutputStream(new File(dir, "0")))) {
            dos.writeShort(state);
            dos.writeUTF(timeZone.getID());
            dos.writeInt(0);
        }
        try (DataOutputStream dos = new DataOutputStream(new FileOutputStream(new File(dir, "1")))) {
            dos.writeLong(Instant.parse("2015-03-22T00:00:00Z").toEpochMilli());
            dos.writeLong(0);
            dos.writeInt(0);
        }
    }

    private void createReusableCaches(TimeZone timeZone) throws IOException {
        createCache(Hour.class, timeZone, CachePersistance.COMMITTED);
        createCache(Minute.class, timeZone, CachePersistance.COMMITTED);
        createCache(Second.class, timeZone, CachePersistance.COMMITTED);
    }

    @Test
    public void testEachTimeZoneHasAValidAndUniqueFolder() {
        Set<String> names = new HashSet<>();
        for (String id : TimeZone.getAvailableIDs()) {
            File folder = folders.getFolder(TimeZone.getTimeZone(id));
            assertEquals(tmp.getRoot(), folder.getParentFile());
            // Windows ignores the case
            assertTrue(id, names.add(folder.getName().toLowerCase()));
        }
        File folder = folders.getFolder(TimeZone.getTimeZone("GMT+05:30"));
        assertTrue(folder.mkdirs());
        assertTrue(folder.getName(), folder.getName().matches("[\\w%.-]+"));
    }

    @Test
    public void testFindCacheOfTheTimeZone() throws IOException {
        assertNull(folders.findCache(Day.class, CUIABA));

        createCache(Day.class, CUIABA, CachePersistance.COMMITTED);

        assertEquals(folders.getFolder(CUIABA), folders.findCache(Day.class, CUIABA));
        assertNull(folders.findCache(Day.class, TOKYO));
        assertNull(folders.findCache(Hour.class, CUIABA));
    }

    @Test
    public void testIgnoreIncompleteCaches() throws IOException {
        createCache(Day.class, CUIABA, 0);
        assertNull(folders.findCache(Day.class, CUIABA));

        File cacheFile = new File(folders.getFolder(CUIABA), "Day/0");
        new FileOutputStream(cacheFile).close();
        assertNull(folders.findCache(Day.class, CUIABA));
    }

    @Test
    public void testIgnoreCachesWithoutIndex() throws IOException {
        createCache(Day.class, CUIABA, CachePersistance.COMMITTED);
        assertTrue(new File(folders.getFolder(CUIABA), "Day/1").delete());
        assertNull(folders.findCache(Day.class, CUIABA));
    }

    @Test
    public void testReferenceIsTheFirstTimeZone() throws IOException {
        assertNull(folders.getReferenceTimeZone());

        createReusableCaches(CUIABA);
        folders.setReferenceTimeZoneIfAbsent(CUIABA);
        createReusableCaches(TOKYO);
        folders.setReferenceTimeZoneIfAbsent(TOKYO);

        assertEquals(CUIABA, new CacheFolders(tmp.getRoot()).getReferenceTimeZone());
    }

    @Test
    public void testReferenceHasAllReusableCaches() throws IOException {
        // the creation of the other ones was cancelled
        createCache(Day.class, CUIABA, CachePersistance.COMMITTED);
        createCache(Hour.class, CUIABA, CachePersistance.COMMITTED);
        folders.setReferenceTimeZoneIfAbsent(CUIABA);
        assertNull(folders.getReferenceTimeZone());

        createReusableCaches(TOKYO);
        folders.setReferenceTimeZoneIfAbsent(TOKYO);
        assertEquals(TOKYO, folders.getReferenceTimeZone());
    }

    @Test
    public void testReplaceInvalidReference() throws IOException {
        File file = new File(tmp.getRoot(), CacheFolders.REFERENCE_FILE);
        createReusableCaches(TOKYO);
        // empty, unknown and without caches
        for (String content : new String[] { "", "Unknown/Zone", CUIABA.getID() }) {
            Files.writeString(file.toPath(), content);
            assertNull(content, folders.getReferenceTimeZone());
        }
        folders.setReferenceTimeZoneIfAbsent(TOKYO);
        assertEquals(TOKYO, folders.getReferenceTimeZone());
    }

    @Test
    public void testUseCachesOfTheReferenceWhenTheyAreTheSame() throws IOException {
        TimeZone kolkata = TimeZone.getTimeZone("Asia/Kolkata"); // +05:30
        createCache(Day.class, CUIABA, CachePersistance.COMMITTED);
        createReusableCaches(CUIABA);
        folders.setReferenceTimeZoneIfAbsent(CUIABA);
        File reference = folders.getFolder(CUIABA);

        assertNull(folders.findCache(Day.class, TOKYO));
        assertEquals(reference, folders.findCache(Hour.class, TOKYO));
        assertEquals(reference, folders.findCache(Minute.class, TOKYO));
        assertEquals(reference, folders.findCache(Second.class, TOKYO));

        assertNull(folders.findCache(Hour.class, kolkata));
        assertEquals(reference, folders.findCache(Minute.class, kolkata));

        // its own cache comes first
        createCache(Hour.class, TOKYO, CachePersistance.COMMITTED);
        assertEquals(folders.getFolder(TOKYO), folders.findCache(Hour.class, TOKYO));
    }

    @Test
    public void testDontUseIncompleteCachesOfTheReference() throws IOException {
        createReusableCaches(CUIABA);
        folders.setReferenceTimeZoneIfAbsent(CUIABA);
        createCache(Hour.class, CUIABA, 0);
        assertNull(folders.findCache(Hour.class, TOKYO));

        createCache(Hour.class, CUIABA, CachePersistance.COMMITTED);
        assertTrue(new File(folders.getFolder(CUIABA), "Hour/1").delete());
        assertNull(folders.findCache(Hour.class, TOKYO));
    }

    @Test
    public void testLockIsSharedOnlyByTheSameCache() {
        assertSame(folders.getLock(Day.class, CUIABA), folders.getLock(Day.class, CUIABA));
        assertNotSame(folders.getLock(Day.class, CUIABA), folders.getLock(Hour.class, CUIABA));
        assertNotSame(folders.getLock(Day.class, CUIABA), folders.getLock(Day.class, TOKYO));
    }
}
