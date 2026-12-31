package iped.engine.hashdb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests importing NIST NSRL RDS V3 databases, in the minimal and full versions,
 * using only the columns of the official schemas that are related to hashes and
 * products.
 */
public class HashDBToolTest {

    private static final String MD5_A = "0123456789ABCDEF0123456789ABCDEF";
    private static final String MD5_B = "FEDCBA9876543210FEDCBA9876543210";
    private static final String SHA1_A = "0123456789ABCDEF0123456789ABCDEF01234567";
    private static final String SHA1_B = "FEDCBA9876543210FEDCBA9876543210FEDCBA98";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void testImportNsrlMinimal() throws Exception {
        testImport("RDS_minimal.db",
                Arrays.asList(
                        "CREATE TABLE FILE (sha1 VARCHAR NOT NULL, md5 VARCHAR NOT NULL, package_id INTEGER NOT NULL)",
                        "CREATE TABLE PKG (package_id INTEGER NOT NULL, name VARCHAR NOT NULL)",
                        "INSERT INTO PKG VALUES (10, 'Product X'), (20, 'Product Y')",
                        "INSERT INTO FILE VALUES ('" + SHA1_A + "', '" + MD5_A + "', 10), ('" + SHA1_B + "', '" + MD5_B
                                + "', 10), ('" + SHA1_A + "', '" + MD5_A + "', 20)"));
    }

    /**
     * In the full version, FILE and PKG are views, which do not have a rowid.
     */
    @Test
    public void testImportNsrlFull() throws Exception {
        testImport("RDS_full.db", Arrays.asList(
                "CREATE TABLE PACKAGE_OBJECT (package_id INTEGER NOT NULL, object_id INTEGER UNIQUE NOT NULL)",
                "CREATE TABLE METADATA (metadata_id NUMERIC PRIMARY KEY, object_id INTEGER, md5 VARCHAR NOT NULL, sha1 VARCHAR NOT NULL)",
                "CREATE TABLE APPLICATION (package_id INTEGER NOT NULL, name VARCHAR NOT NULL)",
                "CREATE VIEW FILE AS SELECT UPPER(md.sha1) AS sha1, UPPER(md.md5) AS md5, po.package_id "
                        + "FROM METADATA AS md, PACKAGE_OBJECT AS po WHERE md.object_id = po.object_id",
                "CREATE VIEW PKG AS SELECT a.package_id, a.name FROM APPLICATION AS a",
                "INSERT INTO APPLICATION VALUES (10, 'Product X'), (20, 'Product Y')",
                "INSERT INTO PACKAGE_OBJECT VALUES (10, 1), (20, 2)",
                "INSERT INTO METADATA VALUES (100, 1, '" + MD5_A + "', '" + SHA1_A + "'), (101, 1, '" + MD5_B + "', '"
                        + SHA1_B + "'), (102, 2, '" + MD5_A + "', '" + SHA1_A + "')"));
    }

    private void testImport(String name, List<String> statements) throws Exception {
        File input = folder.newFile(name);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + input.getAbsolutePath());
                Statement stmt = conn.createStatement()) {
            for (String sql : statements) {
                stmt.executeUpdate(sql);
            }
        }

        File output = new File(folder.getRoot(), "hashes.db");
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PrintStream out = System.out;
        HashDBTool tool = new HashDBTool();
        boolean success = false;
        try {
            System.setOut(new PrintStream(log, true, StandardCharsets.UTF_8));
            success = tool.run(new String[] { "-d", input.getAbsolutePath(), "-o", output.getAbsolutePath() });
        } finally {
            tool.finish(success);
            System.setOut(out);
        }
        String messages = log.toString(StandardCharsets.UTF_8);
        assertTrue(messages, success);
        // the progress is updated in the first record of the three estimated
        assertTrue(messages, messages.contains(String.format("%.1f%%", 100 / 3.0)));
        assertTrue(messages, messages.contains("3 records read"));

        Map<String, String> products = new TreeMap<>();
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + output.getAbsolutePath());
                Statement stmt = conn.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT hex(h.MD5), hex(h.SHA1), hp.VALUE FROM HASHES h "
                        + "JOIN HASHES_PROPERTIES hp ON hp.HASH_ID = h.HASH_ID "
                        + "JOIN PROPERTIES p ON p.PROPERTY_ID = hp.PROPERTY_ID WHERE p.PROPERTY_NAME = 'nsrlProductName'")) {
            while (rs.next()) {
                products.put(rs.getString(1) + "/" + rs.getString(2), rs.getString(3));
            }
        }
        assertEquals(2, products.size());
        assertEquals("Product X|Product Y", products.get(MD5_A + "/" + SHA1_A));
        assertEquals("Product X", products.get(MD5_B + "/" + SHA1_B));
    }
}
