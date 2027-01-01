package iped.parsers.sqlite;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.jdbc.AbstractDBParser;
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

    private static File createDatabase(int applicationId, int userVersion) throws Exception {
        File db = File.createTempFile("header", ".db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath());
                Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA application_id=" + applicationId);
            stmt.execute("PRAGMA user_version=" + userVersion);
            stmt.execute("CREATE TABLE test(id INTEGER)");
        }
        return db;
    }

    private static void assertHeaderMetadata(String applicationId, String userVersion, Metadata metadata) {
        assertEquals(applicationId, metadata.get("sqlite3:application_id"));
        assertEquals(userVersion, metadata.get("sqlite3:user_version"));
    }

    @Test
    public void testHeaderMetadata() throws Exception {
        int[][] values = { { 1234567, 42 }, { 0, 0 }, { -2, -1 } };
        for (int[] value : values) {
            File db = createDatabase(value[0], value[1]);
            try (TikaInputStream stream = TikaInputStream.get(db.toPath())) {
                Metadata metadata = new Metadata();
                new SQLite3Parser().parse(stream, new BodyContentHandler(), metadata, new ParseContext());
                assertHeaderMetadata(Integer.toString(value[0]), Integer.toString(value[1]), metadata);
            } finally {
                Files.deleteIfExists(db.toPath());
            }
        }
    }

    @Test
    public void testHeaderMetadataOfCorruptedDatabase() throws Exception {
        File db = createDatabase(1234567, 42);
        try {
            byte[] content = Files.readAllBytes(db.toPath());
            // keeps only the file header
            Arrays.fill(content, 100, content.length, (byte) 0xFF);
            Files.write(db.toPath(), content);

            Metadata metadata = new Metadata();
            try (TikaInputStream stream = TikaInputStream.get(db.toPath())) {
                new SQLite3Parser().parse(stream, new BodyContentHandler(), metadata, new ParseContext());
                fail("The database should not be parsed");
            } catch (IOException | TikaException e) {
                assertHeaderMetadata("1234567", "42", metadata);
            }
        } finally {
            Files.deleteIfExists(db.toPath());
        }
    }

    @Test
    public void testConnectionWithoutMetadata() throws Exception {
        File db = createDatabase(1234567, 42);
        try (TikaInputStream stream = TikaInputStream.get(db.toPath());
                Connection conn = new SQLite3DBParser().getConnection(stream, null, new ParseContext())) {
            assertTrue(SQLite3DBParser.containsTable("test", conn));
        } finally {
            Files.deleteIfExists(db.toPath());
        }
    }

}
