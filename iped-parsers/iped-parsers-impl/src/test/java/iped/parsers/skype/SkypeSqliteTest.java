package iped.parsers.skype;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Arrays;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.data.IItemReader;

public class SkypeSqliteTest {

    private static final String URI = "https://api.asm.skype.com/v1/objects/0-it's";

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private SkypeSqlite storage;

    @Before
    public void createStorage() throws Exception {
        File mainDb = temp.newFile("main.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + mainDb.getAbsolutePath()); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE accounts (id, skypename, avatar_timestamp, avatar_image, mood_timestamp, mood_text, profile_timestamp, about, "
                    + "phone_home, phone_office, emails, phone_mobile, fullname, birthday, country, province, city, registration_timestamp)");
            stmt.execute("INSERT INTO accounts (id, skypename) VALUES (1, 'owner')");
        }
        storage = new SkypeSqlite(mainDb, mainDb.getAbsolutePath());
    }

    @After
    public void closeStorage() {
        storage.close();
    }

    private static IItemReader item(String name, long length) {
        IItemReader item = mock(IItemReader.class);
        when(item.getName()).thenReturn(name);
        when(item.getLength()).thenReturn(length);
        return item;
    }

    private static void execute(File db, String sql, Object... params) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath()); PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.execute();
        }
    }

    @Test
    public void testLocalUriWithQuoteFromStorageDb() throws Exception {
        File storageDb = temp.newFile("storage_db.db");
        execute(storageDb, "CREATE TABLE documents (id, uri, local_path, file_name)");
        execute(storageDb, "CREATE TABLE contents (document_id, content_size)");
        execute(storageDb, "INSERT INTO documents VALUES (7, ?, 'C:/media/photo.jpg', 'photo.jpg')", URI);
        execute(storageDb, "INSERT INTO contents VALUES (7, 1234)");

        IItemReader cached = item("i7^photo.jpg", 1234);
        storage.storageDbPath = storageDb;
        storage.cachedMediaList = Arrays.asList(cached);

        SkypeMessageUrlFile urlFile = storage.getLocalUri(URI);
        assertNotNull(urlFile);
        assertSame(cached, urlFile.getCacheFile());
    }

    @Test
    public void testLocalUriWithQuoteFromCacheDb() throws Exception {
        File storageDb = temp.newFile("storage_db.db");
        execute(storageDb, "CREATE TABLE documents (id, uri, local_path, file_name)");
        execute(storageDb, "CREATE TABLE contents (document_id, content_size)");

        File cacheDb = temp.newFile("cache_db.db");
        execute(cacheDb, "CREATE TABLE assets (id, key, serialized_data, actual_size)");
        // the name follows the $CACHE/\\ prefix and ends one byte before the first zero
        byte[] data = "$CACHE/\\\\photo.jpg_\0".getBytes(StandardCharsets.ISO_8859_1);
        execute(cacheDb, "INSERT INTO assets VALUES (1, ?, ?, 1234)", "thumbnail|" + URI, data);

        IItemReader cached = item("photo.jpg", 1234);
        storage.storageDbPath = storageDb;
        storage.cacheMediaDbPath = cacheDb;
        storage.cachedMediaList = Arrays.asList(cached);

        SkypeMessageUrlFile urlFile = storage.getLocalUri(URI);
        assertNotNull(urlFile);
        assertSame(cached, urlFile.getCacheFile());
    }

}
