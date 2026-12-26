package iped.parsers.sqlite;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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

}
