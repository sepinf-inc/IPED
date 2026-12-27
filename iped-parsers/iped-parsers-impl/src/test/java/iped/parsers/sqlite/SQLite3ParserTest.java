package iped.parsers.sqlite;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.data.IItemReader;
import iped.parsers.jdbc.AbstractDBParser;
import iped.search.IItemSearcher;
import junit.framework.TestCase;

public class SQLite3ParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    /** Keeps the column and row counts of each table item, e.g. "2x1", by table name. */
    private static class TableSizeTracker implements EmbeddedDocumentExtractor {

        private final Map<String, String> sizes = new HashMap<>();

        @Override
        public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
            return true;
        }

        @Override
        public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
                throws SAXException, IOException {
            sizes.put(metadata.get(AbstractDBParser.TABLE_NAME),
                    metadata.get(AbstractDBParser.COLUMN_COUNT) + "x" + metadata.get(AbstractDBParser.ROW_COUNT));
        }
    }

    @Test
    public void testSqlite3Parser() throws IOException, SAXException, TikaException {

        SQLite3Parser parser = new SQLite3Parser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_global.db")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("Name"));
            assertTrue(hts.contains("Cols"));
            assertTrue(hts.contains("Rows"));
            assertTrue(hts.contains("username_mapping"));
            assertTrue(hts.contains("2"));
            assertTrue(hts.contains("0"));
            assertTrue(hts.contains("global_preferences"));
            assertTrue(hts.contains("2"));
            assertTrue(hts.contains("3"));

            assertEquals(metadata.getValues(AbstractDBParser.TABLE_NAME)[0], "username_mapping");
            assertEquals(metadata.getValues(AbstractDBParser.TABLE_NAME)[1], "global_preferences");
        }
    }

    @Test
    public void testSqlite3Parser2() throws IOException, SAXException, TikaException {

        SQLite3Parser parser = new SQLite3Parser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        try (TikaInputStream stream = getStream("test-files/test_activitiesCache.db")) {
            parser.parse(stream, handler, metadata, context);
            SQLite3Parser.getConnectionProperties();
            String hts = handler.toString();

            assertTrue(hts.contains("Name"));
            assertTrue(hts.contains("Cols"));
            assertTrue(hts.contains("Rows"));
            assertTrue(hts.contains("Activity"));
            assertTrue(hts.contains("31"));
            assertTrue(hts.contains("Metadata"));
            assertTrue(hts.contains("2"));
            assertTrue(hts.contains("6699"));

            assertEquals(metadata.getValues(AbstractDBParser.TABLE_NAME)[0], "Activity");
            assertEquals(metadata.getValues(AbstractDBParser.TABLE_NAME)[1], "ActivityOperation");

        }
    }

    @Test
    public void testTableNamesAreQuoted() throws Exception {
        String[] names = { "plain", "order", "my table", "a-b", "2024", "say \"hi\"", "plain limit 0" };
        File db = File.createTempFile("table-names", ".db");
        try {
            TableSizeTracker tracker = new TableSizeTracker();
            ParseContext context = new ParseContext();
            context.set(EmbeddedDocumentExtractor.class, tracker);

            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath());
                    Statement stmt = conn.createStatement()) {
                for (String name : names) {
                    String quoted = "\"" + name.replace("\"", "\"\"") + "\"";
                    stmt.execute("CREATE TABLE " + quoted + "(id INTEGER, body TEXT)");
                    stmt.execute("INSERT INTO " + quoted + " VALUES (1, 'a')");
                }
                // unquoted, the second word is an alias and the rows of "plain" are read
                stmt.execute("CREATE TABLE \"plain copy\"(id INTEGER, body TEXT, extra TEXT)");
                stmt.execute("INSERT INTO \"plain copy\" VALUES (1, 'a', 'b'), (2, 'c', 'd')");

                SQLite3DBParser dbParser = new SQLite3DBParser();
                for (String name : names) {
                    assertEquals(name, 1, dbParser.getTableReader(conn, name, context).countRows());
                }
                assertEquals(2, dbParser.getTableReader(conn, "plain copy", context).countRows());
            }

            try (TikaInputStream stream = TikaInputStream.get(db.toPath())) {
                new SQLite3Parser().parse(stream, new BodyContentHandler(), new Metadata(), context);
            }

            Map<String, String> expected = new HashMap<>();
            for (String name : names) {
                expected.put(name, "2x1");
            }
            expected.put("plain copy", "3x2");
            assertEquals(expected, tracker.sizes);
        } finally {
            Files.deleteIfExists(db.toPath());
        }
    }

    /**
     * Parses a database read from a stream, as the one of an item of the case, and
     * returns the temp file that Tika created for it, deleted with the stream.
     */
    private static File parseFromStream(byte[] database, ParseContext context, TikaInputStream[] toClose) throws Exception {
        TikaInputStream stream = TikaInputStream.get(new ByteArrayInputStream(database));
        toClose[0] = stream;
        new SQLite3Parser().parse(stream, new BodyContentHandler(), new Metadata(), context);
        return stream.getFile();
    }

    /**
     * Returns the context of the parsing of a database of a case that has a WAL or
     * a rollback journal in the same folder.
     */
    private static ParseContext getContextWithRelatedFile(String suffix, byte[] content, TableSizeTracker tracker) throws IOException {
        IItemReader item = mock(IItemReader.class);
        when(item.getName()).thenReturn("msgstore.db");
        when(item.getPath()).thenReturn("/data/msgstore.db");
        IItemReader related = mock(IItemReader.class);
        when(related.getName()).thenReturn("msgstore.db" + suffix);
        when(related.getPath()).thenReturn("/data/msgstore.db" + suffix);
        when(related.getBufferedInputStream()).thenAnswer(inv -> new BufferedInputStream(new ByteArrayInputStream(content)));
        IItemSearcher searcher = mock(IItemSearcher.class);
        when(searcher.escapeQuery(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(searcher.search(anyString())).thenAnswer(
                inv -> inv.<String>getArgument(0).contains(suffix) ? Arrays.asList(related) : Collections.emptyList());

        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, tracker);
        context.set(IItemReader.class, item);
        context.set(IItemSearcher.class, searcher);
        return context;
    }

    private static void assertNoRelatedFile(File database) {
        for (String suffix : new String[] { "-wal", "-shm", "-journal" }) {
            assertFalse(suffix, new File(database.getAbsolutePath() + suffix).exists());
        }
    }

    /**
     * The WAL is read, but it is not applied to the temp file of the database:
     * other tasks read that file later, and it must keep the content of the item.
     * The database is not copied for that.
     */
    @Test
    public void testWalDoesNotChangeTheTempFile() throws Exception {
        Path dir = Files.createTempDirectory("sqlite-wal");
        File db = dir.resolve("source.db").toFile();
        byte[] database, wal;
        try {
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath());
                    Statement stmt = conn.createStatement()) {
                stmt.execute("PRAGMA journal_mode=WAL");
                stmt.execute("CREATE TABLE t(id INTEGER, body TEXT)");
                stmt.execute("INSERT INTO t VALUES (1, 'in the database file')");
                stmt.execute("PRAGMA wal_checkpoint(TRUNCATE)");
                stmt.execute("INSERT INTO t VALUES (2, 'only in the WAL')");
                // copied with the connection open: closing it would apply the WAL
                database = Files.readAllBytes(db.toPath());
                wal = Files.readAllBytes(dir.resolve("source.db-wal"));
            }
            assertTrue(wal.length > 0);
        } finally {
            for (File file : dir.toFile().listFiles()) {
                file.delete();
            }
            Files.deleteIfExists(dir);
        }

        TableSizeTracker tracker = new TableSizeTracker();
        ParseContext context = getContextWithRelatedFile("-wal", wal, tracker);

        TikaInputStream[] stream = new TikaInputStream[1];
        try {
            File tempFile = parseFromStream(database, context, stream);

            // the row of the WAL was read
            assertEquals("2x2", tracker.sizes.get("t"));
            assertTrue(Arrays.equals(database, Files.readAllBytes(tempFile.toPath())));
            assertNoRelatedFile(tempFile);
        } finally {
            stream[0].close();
        }
    }

    /**
     * To recover deleted records the database is not copied: the WAL goes next to
     * its temp file, with a suffix that the connections do not use.
     */
    @Test
    public void testFilesForRecovery() throws Exception {
        byte[] wal = "content of the WAL".getBytes();
        File db = File.createTempFile("recovery", ".db");
        File recoveryWal = new File(db.getAbsolutePath() + SQLite3DBParser.RECOVERY_WAL_SUFFIX);
        try {
            try (TemporaryResources tmp = new TemporaryResources()) {
                SQLite3DBParser.exportFilesForRecovery(db, new ParseContext(), tmp);
                assertFalse(recoveryWal.exists());
            }

            ParseContext context = getContextWithRelatedFile("-wal", wal, new TableSizeTracker());
            try (TemporaryResources tmp = new TemporaryResources()) {
                SQLite3DBParser.exportFilesForRecovery(db, context, tmp);

                assertTrue(Arrays.equals(wal, Files.readAllBytes(recoveryWal.toPath())));
                assertFalse(new File(db.getAbsolutePath() + SQLite3DBParser.RECOVERY_JOURNAL_SUFFIX).exists());
                assertNoRelatedFile(db);
            }
            assertFalse(recoveryWal.exists());
            assertTrue(db.exists());
        } finally {
            Files.deleteIfExists(db.toPath());
            recoveryWal.delete();
        }
    }

    /**
     * A hot journal has to be rolled back into the database file, what a read only
     * connection can not do: it is done in a copy, not in the temp file.
     */
    @Test
    public void testHotJournalDoesNotChangeTheTempFile() throws Exception {
        Path dir = Files.createTempDirectory("sqlite-journal");
        File db = dir.resolve("source.db").toFile();
        // less than the rows of a table that go to each item
        int rows = 400;
        byte[] database, journal;
        try {
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath());
                    Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE TABLE t(id INTEGER, body TEXT)");
                conn.setAutoCommit(false);
                for (int i = 0; i < rows; i++) {
                    stmt.execute("INSERT INTO t VALUES (" + i + ", '" + "x".repeat(500) + "')");
                }
                conn.commit();
                // a small cache, for the changed pages to be written to the file before the commit
                conn.setAutoCommit(true);
                stmt.execute("PRAGMA cache_size=5");
                conn.setAutoCommit(false);
                stmt.execute("UPDATE t SET body='" + "y".repeat(500) + "'");
                // copied in the middle of the transaction, as after a crash
                database = Files.readAllBytes(db.toPath());
                journal = Files.readAllBytes(dir.resolve("source.db-journal"));
                conn.rollback();
            }
            assertTrue(journal.length > 0);
        } finally {
            for (File file : dir.toFile().listFiles()) {
                file.delete();
            }
            Files.deleteIfExists(dir);
        }

        TableSizeTracker tracker = new TableSizeTracker();
        ParseContext context = getContextWithRelatedFile("-journal", journal, tracker);

        TikaInputStream[] stream = new TikaInputStream[1];
        try {
            File tempFile = parseFromStream(database, context, stream);

            assertEquals("2x" + rows, tracker.sizes.get("t"));
            assertTrue(Arrays.equals(database, Files.readAllBytes(tempFile.toPath())));
            assertNoRelatedFile(tempFile);
        } finally {
            stream[0].close();
        }
    }

    /**
     * Without a WAL the temp file is not changed either, also if the database is
     * in WAL mode.
     */
    @Test
    public void testTempFileWithoutWalIsNotChanged() throws Exception {
        File db = File.createTempFile("wal-mode", ".db");
        byte[] database;
        try {
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath());
                    Statement stmt = conn.createStatement()) {
                stmt.execute("PRAGMA journal_mode=WAL");
                stmt.execute("CREATE TABLE t(id INTEGER, body TEXT)");
                stmt.execute("INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c')");
            }
            // the connection applied the WAL and deleted it when it was closed
            assertNoRelatedFile(db);
            database = Files.readAllBytes(db.toPath());
        } finally {
            Files.deleteIfExists(db.toPath());
        }

        TableSizeTracker tracker = new TableSizeTracker();
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, tracker);

        TikaInputStream[] stream = new TikaInputStream[1];
        try {
            File tempFile = parseFromStream(database, context, stream);

            assertEquals("2x3", tracker.sizes.get("t"));
            assertTrue(Arrays.equals(database, Files.readAllBytes(tempFile.toPath())));
            assertNoRelatedFile(tempFile);
        } finally {
            stream[0].close();
        }
    }

}
