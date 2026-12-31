package iped.parsers.skype.v8;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.parsers.skype.SkypeContact;

public class SkypeSqliteV12Test {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private Map<String, SkypeContact> contacts = new HashMap<>();
    private SkypeSqliteV12 storage;

    @Before
    public void readContacts() throws Exception {
        File db = temp.newFile("s4l-test.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath()); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE internaldata (nsp_pk TEXT PRIMARY KEY, nsp_data TEXT)");
            stmt.execute("CREATE TABLE profilecachev8 (nsp_pk TEXT PRIMARY KEY, nsp_data TEXT)");
            insert(conn, "internaldata", "Cpriv_prefs_v2", "{\"value\":{\"skypeName\":\"owner\"}}");
            insert(conn, "profilecachev8", "C8:owner", "{\"mri\":\"8:owner\",\"firstName\":\"Ana\",\"lastName\":\"Souza\",\"birthday\":\"1996-10-24\"}");
            insert(conn, "profilecachev8", "C8:december", "{\"mri\":\"8:december\",\"firstName\":\"Bruno\",\"lastName\":\"\",\"birthday\":\"1985-12-30\"}");
            insert(conn, "profilecachev8", "C8:nobirthday", "{\"mri\":\"8:nobirthday\",\"firstName\":\"Carla\"}");
            insert(conn, "profilecachev8", "C8:onlylast", "{\"mri\":\"8:onlylast\",\"lastName\":\"Lima\"}");
            insert(conn, "profilecachev8", "C8:onlyfull", "{\"mri\":\"8:onlyfull\",\"fullName\":\"Davi Rocha\"}");
            insert(conn, "profilecachev8", "C8:noname", "{\"mri\":\"8:noname\",\"displayNameOverride\":\"Nickname\"}");
        }

        storage = new SkypeSqliteV12(db, db.getAbsolutePath());
        try {
            for (SkypeContact c : storage.extraiContatos()) {
                contacts.put(c.getSkypeName(), c);
            }
        } finally {
            storage.close();
        }
    }

    private static void insert(Connection conn, String table, String key, String json) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + table + " VALUES (?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, json);
            ps.executeUpdate();
        }
    }

    private static String day(Date date) {
        return date == null ? null : new SimpleDateFormat("yyyy-MM-dd").format(date);
    }

    @Test
    public void testBirthday() {
        assertEquals("1996-10-24", day(storage.getAccount().getBirthday()));
        assertEquals("1996-10-24", day(contacts.get("owner").getBirthday()));
        assertEquals("1985-12-30", day(contacts.get("december").getBirthday()));
        assertEquals(null, contacts.get("nobirthday").getBirthday());
    }

    @Test
    public void testFullName() {
        assertEquals("Ana Souza", storage.getAccount().getFullname());
        assertEquals("Ana Souza", contacts.get("owner").getFullName());
        assertEquals("Bruno", contacts.get("december").getFullName());
        assertEquals("Carla", contacts.get("nobirthday").getFullName());
        assertEquals("Lima", contacts.get("onlylast").getFullName());
        assertEquals("Davi Rocha", contacts.get("onlyfull").getFullName());
        assertEquals(null, contacts.get("noname").getFullName());
        assertEquals("Nickname", contacts.get("noname").getBestName());
    }

    @Test
    public void testAccountNameWithQuote() throws Exception {
        File db = temp.newFile("s4l-quote.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath()); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE internaldata (nsp_pk TEXT PRIMARY KEY, nsp_data TEXT)");
            stmt.execute("CREATE TABLE profilecachev8 (nsp_pk TEXT PRIMARY KEY, nsp_data TEXT)");
            insert(conn, "internaldata", "Cpriv_prefs_v2", "{\"value\":{\"skypeName\":\"o'wner\"}}");
            insert(conn, "profilecachev8", "C8:o'wner", "{\"mri\":\"8:o'wner\",\"firstName\":\"Ana\",\"lastName\":\"Souza\"}");
        }

        SkypeSqliteV12 quoted = new SkypeSqliteV12(db, db.getAbsolutePath());
        try {
            assertEquals("o'wner", quoted.getAccount().getSkypeName());
            assertEquals("Ana Souza", quoted.getAccount().getFullname());
        } finally {
            quoted.close();
        }
    }

}
