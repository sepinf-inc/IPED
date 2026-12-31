package iped.parsers.sqlite;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;

import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.data.IItemReader;
import iped.search.IItemSearcher;

/**
 * Checks which write-ahead log is used with a database when the search for its path also finds the log of another
 * one, as it ignores case, accents and punctuation.
 */
public class SQLiteRelatedFilesTest {

    private static final String FOLDER = "image.dd/vol/data/Profile 1/";
    private static final String SIMILAR_FOLDER = "image.dd/vol/data/Profile-1/";
    private static final int PARENT = 10;
    private static final int OTHER_PARENT = 20;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** Two databases, each with 1 row in its file and more rows only in its log. */
    private File db, otherDb;

    @Before
    public void createDatabases() throws Exception {
        db = createDatabase("first", 3, 4096);
        otherDb = createDatabase("second", 50, 4096);
    }

    private File createDatabase(String name, int rows, int pageSize) throws Exception {
        Path live = tmp.newFolder(name + "-live").toPath().resolve("app.db");
        Path copy = tmp.newFolder(name).toPath().resolve("app.db");
        String url = "jdbc:sqlite:" + live.toAbsolutePath();
        try (Connection conn = DriverManager.getConnection(url); Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA page_size=" + pageSize);
            stmt.execute("CREATE TABLE item(id INTEGER, body TEXT)");
            stmt.execute("INSERT INTO item VALUES (1, '" + name + "')");
        }
        try (Connection conn = DriverManager.getConnection(url); Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
            stmt.execute("PRAGMA wal_autocheckpoint=0");
            for (int i = 2; i <= rows; i++) {
                stmt.execute("INSERT INTO item VALUES (" + i + ", '" + name + "')");
            }
            // copied before the connection is closed, which would apply the log to the database
            Files.copy(live, copy);
            Files.copy(log(live.toFile()).toPath(), log(copy.toFile()).toPath());
        }
        return copy.toFile();
    }

    private static File log(File db) {
        return new File(db.getPath() + "-wal");
    }

    private static IItemReader item(String path, File file, boolean deleted) throws Exception {
        return item(path, file, deleted, PARENT);
    }

    private static IItemReader item(String path, File file, boolean deleted, Integer parentId) throws Exception {
        IItemReader item = mock(IItemReader.class);
        when(item.getParentId()).thenReturn(parentId);
        when(item.getPath()).thenReturn(path);
        when(item.getName()).thenReturn(path.substring(path.lastIndexOf('/') + 1));
        when(item.isDeleted()).thenReturn(deleted);
        when(item.getLength()).thenReturn(file.length());
        when(item.getBufferedInputStream())
                .thenAnswer(i -> new BufferedInputStream(Files.newInputStream(file.toPath())));
        return item;
    }

    /** The number of rows read from the database, when the search finds the given items. */
    private long countRows(File database, String path, IItemReader... found) throws Exception {
        return countRows(database, item(path, database, false), found);
    }

    private long countRows(File database, IItemReader parsed, IItemReader... found) throws Exception {
        ParseContext context = context(parsed, found);
        SQLite3DBParser parser = new SQLite3DBParser();
        try (TikaInputStream stream = TikaInputStream.get(database.toPath());
                Connection conn = parser.getConnection(stream, new Metadata(), context)) {
            return parser.getTableReader(conn, "item", context).countRows();
        }
    }

    private static ParseContext context(IItemReader parsed, IItemReader... found) {
        List<IItemReader> result = Arrays.asList(found);
        IItemSearcher searcher = mock(IItemSearcher.class);
        when(searcher.escapeQuery(anyString())).thenAnswer(i -> i.getArgument(0));
        when(searcher.search(anyString()))
                .thenAnswer(i -> i.<String>getArgument(0).contains("-wal") ? result : Arrays.asList());

        ParseContext context = new ParseContext();
        context.set(IItemSearcher.class, searcher);
        context.set(IItemReader.class, parsed);
        return context;
    }

    @Test
    public void testLogOfSimilarFolderIsNotUsed() throws Exception {
        IItemReader log = item(FOLDER + "app.db-wal", log(db), false);
        IItemReader otherLog = item(SIMILAR_FOLDER + "app.db-wal", log(otherDb), false);

        // whatever the order of the items found
        assertEquals(3, countRows(db, FOLDER + "app.db", log, otherLog));
        assertEquals(3, countRows(db, FOLDER + "app.db", otherLog, log));
        assertEquals(50, countRows(otherDb, SIMILAR_FOLDER + "app.db", log, otherLog));
        assertEquals(50, countRows(otherDb, SIMILAR_FOLDER + "app.db", otherLog, log));
    }

    @Test
    public void testDatabaseWithoutLog() throws Exception {
        assertEquals(1, countRows(db, FOLDER + "app.db"));
        assertEquals(1, countRows(db, FOLDER + "app.db", item(SIMILAR_FOLDER + "app.db-wal", log(otherDb), false)));
        // other folder in a case sensitive file system
        assertEquals(1, countRows(db, FOLDER + "app.db",
                item(FOLDER.replace("Profile", "profile") + "app.db-wal", log(otherDb), false)));
    }

    @Test
    public void testLogWithOtherCaseOrSeparators() throws Exception {
        assertEquals(3, countRows(db, FOLDER + "app.db", item(FOLDER + "APP.DB-WAL", log(db), false)));
        IItemReader log = item(FOLDER + "app.db-wal", log(db), false);
        when(log.getPath()).thenReturn((FOLDER + "app.db-wal").replace('/', '\\'));
        assertEquals(3, countRows(db, FOLDER + "app.db", log));
    }

    @Test
    public void testLogWithTheSameDeletedStatusIsPreferred() throws Exception {
        IItemReader log = item(FOLDER + "app.db-wal", log(db), false);
        IItemReader deletedLog = item(FOLDER + "app.db-wal", log(otherDb), true);
        assertEquals(3, countRows(db, FOLDER + "app.db", log, deletedLog));
        assertEquals(3, countRows(db, FOLDER + "app.db", deletedLog, log));
    }

    /** A folder deleted and created again with the same name: both have the same path. */
    @Test
    public void testLogWithTheSameParentIsPreferred() throws Exception {
        IItemReader log = item(FOLDER + "app.db-wal", log(db), true, PARENT);
        IItemReader otherLog = item(FOLDER + "app.db-wal", log(otherDb), true, OTHER_PARENT);
        IItemReader deletedDb = item(FOLDER + "app.db", db, true, PARENT);
        assertEquals(3, countRows(db, deletedDb, log, otherLog));
        assertEquals(3, countRows(db, deletedDb, otherLog, log));

        // the parent is a better evidence than the deleted status
        IItemReader existingDb = item(FOLDER + "app.db", db, false, PARENT);
        IItemReader otherExistingLog = item(FOLDER + "app.db-wal", log(otherDb), false, OTHER_PARENT);
        assertEquals(3, countRows(db, existingDb, log, otherExistingLog));
        assertEquals(3, countRows(db, existingDb, otherExistingLog, log));
    }

    /** The parent is only a preference: it can be other one, or not known. */
    @Test
    public void testLogWithOtherOrUnknownParent() throws Exception {
        IItemReader parsed = item(FOLDER + "app.db", db, false, PARENT);
        assertEquals(3, countRows(db, parsed, item(FOLDER + "app.db-wal", log(db), false, OTHER_PARENT)));
        assertEquals(3, countRows(db, parsed, item(FOLDER + "app.db-wal", log(db), false, null)));

        IItemReader unknown = item(FOLDER + "app.db", db, false, null);
        IItemReader log = item(FOLDER + "app.db-wal", log(db), false, null);
        IItemReader deletedLog = item(FOLDER + "app.db-wal", log(otherDb), true, null);
        assertEquals(3, countRows(db, unknown, log, deletedLog));
        assertEquals(3, countRows(db, unknown, deletedLog, log));
    }

    @Test
    public void testLogWithOtherPageSizeIsNotUsed() throws Exception {
        for (int pageSize : new int[] { 1024, 65536 }) {
            File other = createDatabase("size" + pageSize, 50, pageSize);
            IItemReader log = item(FOLDER + "app.db-wal", log(db), true, OTHER_PARENT);
            IItemReader otherLog = item(FOLDER + "app.db-wal", log(other), false, PARENT);
            assertEquals(1, countRows(db, FOLDER + "app.db", otherLog));
            assertEquals(3, countRows(db, FOLDER + "app.db", log, otherLog));
            assertEquals(3, countRows(db, FOLDER + "app.db", otherLog, log));
            // it is used with its own database
            assertEquals(50, countRows(other, FOLDER + "app.db", otherLog, log));
        }
    }

    /** All the content can be in the log, when the database was not written yet. */
    @Test
    public void testLogOfEmptyDatabase() throws Exception {
        IItemReader log = item(FOLDER + "app.db-wal", log(db), false);
        try (TemporaryResources resources = new TemporaryResources()) {
            File temp = resources.createTempFile().toFile();
            ParseContext context = context(item(FOLDER + "app.db", temp, false), log);
            File recovery = SQLite3DBParser.getFileForRecovery(temp, context, resources);
            assertEquals(log(db).length(), log(recovery).length());
        }
    }

    /** The copy used to recover deleted records gets the same log. */
    @Test
    public void testLogOfCopyForRecovery() throws Exception {
        File other = createDatabase("recovery", 50, 1024);
        IItemReader log = item(FOLDER + "app.db-wal", log(db), false);
        IItemReader otherLog = item(FOLDER + "app.db-wal", log(other), false);
        try (TemporaryResources resources = new TemporaryResources()) {
            File temp = resources.createTempFile().toFile();
            Files.copy(db.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            ParseContext context = context(item(FOLDER + "app.db", temp, false), log, otherLog);
            File recovery = SQLite3DBParser.getFileForRecovery(temp, context, resources);
            assertArrayEquals(Files.readAllBytes(log(db).toPath()), Files.readAllBytes(log(recovery).toPath()));
        }
    }

    /** app.db/app.db.decrypted and app.db-wal/app.db.decrypted-wal */
    @Test
    public void testLogOfDatabaseDecryptedByUFED() throws Exception {
        IItemReader log = item(FOLDER + "app.db-wal/app.db.decrypted-wal", log(db), false, OTHER_PARENT);
        IItemReader otherLog = item(SIMILAR_FOLDER + "app.db-wal/app.db.decrypted-wal", log(otherDb), false);
        assertEquals(3, countRows(db, FOLDER + "app.db/app.db.decrypted", log, otherLog));
        assertEquals(3, countRows(db, FOLDER + "app.db/app.db.decrypted", otherLog, log));
    }
}
