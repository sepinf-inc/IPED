package iped.parsers.sqlite.detector;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;

import org.apache.commons.io.FileUtils;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.junit.Test;
import org.xml.sax.SAXException;

import iped.parsers.browsers.chrome.ChromeSqliteParser;
import iped.parsers.gdrive.GDriveCloudGraphParser;
import iped.parsers.gdrive.GDriveMainParser;
import iped.parsers.skype.SkypeParser;
import iped.parsers.whatsapp.WhatsAppParser;
import iped.parsers.winx.WinXTimelineParser;
import junit.framework.TestCase;

public class SQLiteContainerDetectorTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testSQLiteContainerDetectorGlobalDB() throws IOException, SAXException, TikaException {

        SQLiteContainerDetector detector = new SQLiteContainerDetector();
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_global.db")) {
            TikaInputStream tis = TikaInputStream.get(stream);
            MediaType assertion = detector.detect(tis, metadata, new ParseContext());
            assertEquals(assertion.toString(), GDriveMainParser.GDRIVE_ACCOUNT_INFO.toString());

        }
    }

    @Test
    public void testSQLiteContainerDetectorActivitiesCache() throws IOException, SAXException, TikaException {

        SQLiteContainerDetector detector = new SQLiteContainerDetector();
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_activitiesCache.db")) {
            TikaInputStream tis = TikaInputStream.get(stream);
            MediaType assertion = detector.detect(tis, metadata, new ParseContext());
            assertEquals(assertion.toString(), WinXTimelineParser.WIN10_TIMELINE.toString());

        }
    }

    @Test
    public void testSQLiteContainerDetectorSkypeMain() throws IOException, SAXException, TikaException {

        SQLiteContainerDetector detector = new SQLiteContainerDetector();
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_skypeMain.db")) {

            TikaInputStream tis = TikaInputStream.get(stream);
            MediaType assertion = detector.detect(tis, metadata, new ParseContext());
            assertEquals(assertion.toString(), SkypeParser.SKYPE_MIME.toString());

        }
    }

    @Test
    public void testSQLiteContainerDetectorSkype() throws IOException, SAXException, TikaException {

        SQLiteContainerDetector detector = new SQLiteContainerDetector();
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_skypeS4lStreeguil1.db")) {

            TikaInputStream tis = TikaInputStream.get(stream);
            MediaType assertion = detector.detect(tis, metadata, new ParseContext());
            assertEquals(assertion.toString(), SkypeParser.SKYPE_MIME_V12.toString());

        }
    }

    @Test
    public void testSQLiteContainerDetectorCloudGraph() throws IOException, SAXException, TikaException {

        SQLiteContainerDetector detector = new SQLiteContainerDetector();
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_cloudGraph.db")) {
            TikaInputStream tis = TikaInputStream.get(stream);
            MediaType assertion = detector.detect(tis, metadata, new ParseContext());
            assertEquals(assertion.toString(), GDriveCloudGraphParser.GDRIVE_CLOUD_GRAPH.toString());

        }
    }

    @Test
    public void testSQLiteContainerDetectorChrome() throws IOException, SAXException, TikaException {

        SQLiteContainerDetector detector = new SQLiteContainerDetector();
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_historyChrome")) {
            TikaInputStream tis = TikaInputStream.get(stream);
            MediaType assertion = detector.detect(tis, metadata, new ParseContext());
            assertEquals(assertion.toString(), ChromeSqliteParser.CHROME_SQLITE.toString());

        }
    }

    @Test
    public void testSQLiteContainerDetectorGDriveSnapshot() throws IOException, SAXException, TikaException {

        SQLiteContainerDetector detector = new SQLiteContainerDetector();
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_snapshot.db")) {
            TikaInputStream tis = TikaInputStream.get(stream);
            MediaType assertion = detector.detect(tis, metadata, new ParseContext());
            assertEquals(assertion.toString(), GDriveMainParser.GDRIVE_SNAPSHOT.toString());
        }
    }

    @Test
    public void testSQLiteContainerDetectorWhatsappMsgStore() throws IOException, SAXException, TikaException {

        SQLiteContainerDetector detector = new SQLiteContainerDetector();
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = getStream("test-files/test_whatsAppMsgStore.db")) {
            TikaInputStream tis = TikaInputStream.get(stream);
            MediaType assertion = detector.detect(tis, metadata, new ParseContext());
            assertEquals(assertion.toString(), WhatsAppParser.MSG_STORE.toString());
        }
    }

    private static MediaType detect(Path file) throws IOException {
        try (TikaInputStream tis = TikaInputStream.get(file)) {
            return new SQLiteContainerDetector().detect(tis, new Metadata(), new ParseContext());
        }
    }

    private static void assertFiles(Path folder, String... names) {
        String[] files = folder.toFile().list();
        Arrays.sort(files);
        assertEquals(Arrays.toString(names), Arrays.toString(files));
    }

    @Test
    public void testNoFileIsCreatedNextToDatabaseInWalMode() throws IOException {
        Path folder = Files.createTempDirectory("sqlite-detector-test");
        try {
            // characters that have a special meaning in the URI used to open the database
            Path db = folder.resolve("My DB #1 100% a&b;c=%20 \u00e7\u00e3o.db");
            try (InputStream is = getStream("test-files/test_global.db")) {
                Files.copy(is, db);
            }
            byte[] content = Files.readAllBytes(db);
            assertEquals("the test needs a database in WAL mode", 2, content[18]);

            assertEquals(GDriveMainParser.GDRIVE_ACCOUNT_INFO, detect(db));
            assertFiles(folder, db.getFileName().toString());

            // an empty WAL is kept as it is
            Path wal = Files.createFile(folder.resolve(db.getFileName() + "-wal"));
            assertEquals(GDriveMainParser.GDRIVE_ACCOUNT_INFO, detect(db));
            assertFiles(folder, db.getFileName().toString(), wal.getFileName().toString());
            assertEquals(0, Files.size(wal));
            assertTrue(Arrays.equals(content, Files.readAllBytes(db)));

        } finally {
            FileUtils.deleteDirectory(folder.toFile());
        }
    }

    @Test
    public void testTablesOnlyInTheWal() throws Exception {
        Path folder = Files.createTempDirectory("sqlite-detector-test");
        try {
            Path db = folder.resolve("test.db");
            Path wal = folder.resolve("test.db-wal");
            File source = folder.resolve("source").toFile();
            assertTrue(source.mkdir());
            File sourceDb = new File(source, "source.db");
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + sourceDb.getAbsolutePath());
                    Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("CREATE TABLE global_preferences (id INTEGER)");
                // the WAL is applied to the database when the connection is closed
                Files.copy(sourceDb.toPath(), db);
                Files.copy(Path.of(sourceDb.getAbsolutePath() + "-wal"), wal);
            }
            FileUtils.deleteDirectory(source);
            byte[] content = Files.readAllBytes(db);
            byte[] walContent = Files.readAllBytes(wal);
            assertTrue(walContent.length > 0);

            assertEquals(GDriveMainParser.GDRIVE_ACCOUNT_INFO, detect(db));
            assertFiles(folder, "test.db", "test.db-wal");
            assertTrue(Arrays.equals(content, Files.readAllBytes(db)));
            assertTrue(Arrays.equals(walContent, Files.readAllBytes(wal)));

            // the table is really only in the WAL
            Files.delete(wal);
            assertEquals(MediaType.application("x-sqlite3"), detect(db));
            assertFiles(folder, "test.db");

        } finally {
            FileUtils.deleteDirectory(folder.toFile());
        }
    }
}
