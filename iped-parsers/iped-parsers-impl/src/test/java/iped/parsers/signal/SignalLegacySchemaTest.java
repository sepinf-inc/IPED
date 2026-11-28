package iped.parsers.signal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import junit.framework.TestCase;

/**
 * Databases of older Signal versions, the owner read from the key-value store, and the
 * files Signal encrypts besides attachments.
 */
public class SignalLegacySchemaTest extends TestCase {

    private static final String OWNER_ACI = "11111111-1111-1111-1111-111111111111";

    /**
     * A Signal 6.11 database (version 172-173): messages in mms, recipient_id instead of
     * from_recipient_id, and the recipient columns before V200 and V201.
     */
    private static Connection legacyDatabase() throws Exception {
        Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("CREATE TABLE recipient (_id INTEGER PRIMARY KEY, group_type INTEGER DEFAULT 0, "
                    + "phone TEXT, uuid TEXT, pni TEXT, username TEXT, group_id TEXT, signal_profile_name TEXT, "
                    + "profile_family_name TEXT, profile_joined_name TEXT, system_display_name TEXT, "
                    + "blocked INTEGER DEFAULT 0)");
            st.executeUpdate("CREATE TABLE thread (_id INTEGER PRIMARY KEY, recipient_id INTEGER, date INTEGER)");
            st.executeUpdate("CREATE TABLE mms (_id INTEGER PRIMARY KEY, thread_id INTEGER, recipient_id INTEGER, "
                    + "date_sent INTEGER, date_received INTEGER, body TEXT, type INTEGER, read INTEGER DEFAULT 0, "
                    + "delivery_receipt_count INTEGER DEFAULT 0, read_receipt_count INTEGER DEFAULT 0)");
            st.executeUpdate("INSERT INTO recipient (_id, phone, uuid, signal_profile_name) VALUES (1, "
                    + "'+5511900000001', '" + OWNER_ACI + "', 'Owner')");
            st.executeUpdate("INSERT INTO recipient (_id, phone, uuid, system_display_name, blocked) VALUES (2, "
                    + "'+5511900000002', '22222222-2222-2222-2222-222222222222', 'Bob in contacts', 1)");
            st.executeUpdate("INSERT INTO thread VALUES (1, 2, 1700000002000)");
            // Incoming: recipient_id is the sender
            st.executeUpdate("INSERT INTO mms VALUES (1, 1, 2, 1700000000000, 1700000000000, 'hi', 20, 1, 0, 0)");
            // Outgoing: recipient_id is the recipient, the sender is the owner
            st.executeUpdate("INSERT INTO mms VALUES (2, 1, 2, 1700000001000, 1700000001000, 'hello', 23, 1, 1, 1)");
        }
        return connection;
    }

    private static SignalAccount account(String aci) throws Exception {
        try (Connection kv = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = kv.createStatement()) {
                st.executeUpdate("CREATE TABLE key_value (_id INTEGER PRIMARY KEY, key TEXT UNIQUE, value TEXT, type INTEGER)");
                st.executeUpdate("INSERT INTO key_value (key, value, type) VALUES ('account.aci', '" + aci + "', 5)");
                st.executeUpdate("INSERT INTO key_value (key, value, type) VALUES ('account.e164', '+5511900000001', 5)");
                st.executeUpdate("INSERT INTO key_value (key, value, type) VALUES ('kbs.pin', '1234', 5)");
                st.executeUpdate("INSERT INTO key_value (key, value, type) VALUES ('account.aci_identity_private_key', x'00', 0)");
            }
            return SignalAccount.read(kv, "kv");
        }
    }

    public void testLegacyDatabaseIsRead() throws Exception {
        try (Connection connection = legacyDatabase()) {
            SignalExtractor extractor = new SignalExtractor(connection, "legacy.db");
            assertTrue(extractor.isValidSignalDatabase());
            extractor.setAccount(account(OWNER_ACI));

            List<SignalChat> chats = extractor.extractChats();
            assertEquals(1, chats.size());
            SignalContact bob = chats.get(0).getContact();
            assertEquals("The phone column of older versions is read", "+5511900000002", bob.getPhone());
            assertEquals("system_display_name of older versions is read", "Bob in contacts", bob.getDisplayName());
            assertTrue(bob.isBlocked());

            List<SignalMessage> messages = chats.get(0).getMessages();
            assertEquals(2, messages.size());
            assertEquals("recipient_id is the sender of an incoming message", 2, messages.get(0).getSender().getId());
            assertEquals(Boolean.TRUE, messages.get(0).getRead());
            assertEquals("The owner sends the outgoing messages", 1, messages.get(1).getSender().getId());
            assertEquals("Receipt counts of older versions give the status", SignalMessage.Status.READ,
                    messages.get(1).getStatus());
        }
    }

    public void testOwnerComesFromTheAccount() throws Exception {
        try (Connection connection = legacyDatabase()) {
            SignalExtractor extractor = new SignalExtractor(connection, "legacy.db");
            extractor.setAccount(account(OWNER_ACI));
            assertEquals(1, extractor.findSelfContact().getId());
        }
    }

    public void testWithoutAccountTheLegacyOwnerIsNotGuessed() throws Exception {
        // With recipient_id the senders of outgoing rows are their recipients: the usual
        // guess, the most frequent sender of outgoing messages, would name the wrong person
        try (Connection connection = legacyDatabase()) {
            assertNull(new SignalExtractor(connection, "legacy.db").findSelfContact());
        }
    }

    public void testAccountReportsSettingsButNoKeys() throws Exception {
        SignalAccount account = account(OWNER_ACI);
        assertEquals(OWNER_ACI, account.getAci());
        List<String[]> values = account.reportedValues();
        assertTrue(values.stream().anyMatch(v -> v[0].equals("Account.Pin") && v[1].equals("1234")));
        assertTrue("Key material is never reported",
                values.stream().noneMatch(v -> v[0].toLowerCase().contains("private")));
    }

    // ---------------------------------------------------------------- encrypted files

    private static byte[] encrypt(byte[] modernKey, byte[] random, byte[] plain) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(modernKey, "HmacSHA256"));
        Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(mac.doFinal(random), "AES"), new IvParameterSpec(new byte[16]));
        return cipher.doFinal(plain);
    }

    public void testAvatarIsDecrypted() throws Exception {
        // ModernEncryptingPartOutputStream with the random inline, as AvatarHelper writes
        byte[] key = new byte[32], random = new byte[32];
        Arrays.fill(key, (byte) 7);
        Arrays.fill(random, (byte) 3);
        byte[] picture = "picture bytes".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        file.write(random);
        file.write(encrypt(key, random, picture));
        assertTrue(Arrays.equals(picture, SignalCrypto.decryptInline(file.toByteArray(), key)));
    }

    public void testImageCacheIsDecryptedOnlyWithItsKey() throws Exception {
        // EncryptedCoder: magic, random, then magic and content encrypted
        byte[] key = new byte[32], other = new byte[32], random = new byte[32];
        Arrays.fill(key, (byte) 7);
        Arrays.fill(other, (byte) 8);
        Arrays.fill(random, (byte) 5);
        byte[] image = "cached image".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        plain.write(SignalCrypto.IMAGE_CACHE_MAGIC);
        plain.write(image);
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        file.write(SignalCrypto.IMAGE_CACHE_MAGIC);
        file.write(random);
        file.write(encrypt(key, random, plain.toByteArray()));

        assertTrue(SignalCrypto.isImageCache(file.toByteArray()));
        assertTrue(Arrays.equals(image, SignalCrypto.decryptImageCache(file.toByteArray(), key)));
        assertNull("A key of another extraction is told apart by the encrypted magic",
                SignalCrypto.decryptImageCache(file.toByteArray(), other));
    }

    // ---------------------------------------------------------------- message view

    public void testMessageViewIsItsJson() throws Exception {
        try (Connection connection = legacyDatabase()) {
            SignalExtractor extractor = new SignalExtractor(connection, "legacy.db");
            extractor.setAccount(account(OWNER_ACI));
            SignalChat chat = extractor.extractChats().get(0);
            String html = new String(SignalMessageJson.html(chat, chat.getMessages().get(1)), StandardCharsets.UTF_8);
            assertTrue(html.contains("<pre>"));
            assertTrue(html.contains("\"body\": \"hello\""));
            assertTrue(html.contains("\"status\": \"READ\""));
            assertTrue(html.contains("\"messageId\": 2"));
        }
    }

    // ---------------------------------------------------------------- detection

    public void testDecryptedCopiesAreDetected() throws Exception {
        // A copy keeping only some tables, as the one Physical Analyzer decrypts next to the
        // original: no msl_payload, but Signal's own recipient columns
        java.io.File db = java.io.File.createTempFile("signal", ".db");
        db.deleteOnExit();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath());
                Statement st = c.createStatement()) {
            st.executeUpdate("CREATE TABLE recipient (_id INTEGER PRIMARY KEY, e164 TEXT, profile_joined_name TEXT, group_id TEXT)");
            st.executeUpdate("CREATE TABLE thread (_id INTEGER PRIMARY KEY, recipient_id INTEGER, date INTEGER)");
            st.executeUpdate("CREATE TABLE message (_id INTEGER PRIMARY KEY, thread_id INTEGER)");
        }
        iped.parsers.sqlite.detector.SQLiteContainerDetector detector = new iped.parsers.sqlite.detector.SQLiteContainerDetector();
        for (String[] expected : new String[][] { { "signal.db.decrypted", SignalParser.SIGNAL_DB_COPY.toString() },
                { "signal.db", SignalParser.SIGNAL_DB.toString() } }) {
            org.apache.tika.metadata.Metadata metadata = new org.apache.tika.metadata.Metadata();
            metadata.set(org.apache.tika.metadata.TikaCoreProperties.RESOURCE_NAME_KEY, expected[0]);
            try (org.apache.tika.io.TikaInputStream tis = org.apache.tika.io.TikaInputStream.get(db.toPath())) {
                assertEquals(expected[0], expected[1], detector.detect(tis, metadata).toString());
            }
        }
    }
}
