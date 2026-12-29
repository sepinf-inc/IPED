package iped.parsers.signal;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.List;

import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.mime.MediaType;
import org.apache.tika.sax.BodyContentHandler;

import iped.data.IItemReader;
import iped.parsers.sqlite.detector.SQLiteContainerDetector;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.PhoneParsingConfig;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;

/**
 * Encrypted databases and attachments, as the processing handles them: SignalCryptoParser
 * decrypts the database into a sub-item, SignalParser reads it in two passes, and between
 * them SignalAttachmentCryptoParser decrypts each file of app_parts into a sub-item of its own.
 *
 * Fixtures, built outside this code base so that they do not share its reading of the
 * format: test_signal_encrypted.db was written by SQLCipher 4.12 with the PRAGMAs of
 * Signal-Android's SqlCipherDatabaseHook (cipher_compatibility 3, kdf_iter 1, 4096 byte
 * pages), from test_signal_attachments.db, which is test_signal.db plus an attachment
 * table. Its -wal holds message 30, which the main file does not have. The files in
 * test_signal_app_parts were encrypted as ModernEncryptingPartOutputStream does, and
 * the .plain files next to them are what they must decrypt to.
 *
 *   attachment 1, message 3 (sent):      part1001.mms, image
 *   attachment 2, message 16 (received): part1002.mms, contrato.pdf
 *   attachment 3, message 22 (received): voice note, part1003.mms not in the case
 *   attachment 4, message 23 (received): no file (never downloaded)
 *   attachments 5 and 6, messages 6 (received) and 7 (sent): the same part1004.mms
 *   attachment 7, message 21:            quoted media thumbnail, part1005.mms
 */
public class SignalAttachmentTest extends AbstractPkgTest {

    private static final String APP = "/case/data/data/org.thoughtcrime.securesms/";
    private static final String DB_PATH = APP + "databases/signal.db";
    private static final String PARTS_DIR = APP + "app_parts/";
    // Path of the first secrets.json the index returns, the one of the device by default
    private static final String OWN_SECRETS = "/case0/extra/Secrets/secrets.json";

    private static final String[] PARTS = { "part1001.mms", "part1002.mms", "part1004.mms", "part1005.mms" };

    // Decrypted files of app_parts, as the index returns them
    private final List<IItemReader> children = new ArrayList<>();
    // The plain database, as the index returns it to the parser of app_parts
    private IItemReader database;
    private boolean withSecrets = true;
    // secrets.json files in the case, in the order the index returns them
    private final List<File> secrets = new ArrayList<>();
    private String walFixture = "test_signal_encrypted.db-wal";

    private static File resource(String name) throws URISyntaxException {
        return new File(SignalAttachmentTest.class.getClassLoader().getResource("test-files/" + name).toURI());
    }

    private static IItemReader item(String path, File file, String hash) {
        return item(path, path.substring(path.lastIndexOf('/') + 1), file, hash);
    }

    private static IItemReader item(String path, String name, File file, String hash) {
        IItemReader item = mock(IItemReader.class);
        when(item.getPath()).thenReturn(path);
        when(item.getName()).thenReturn(name);
        when(item.getHash()).thenReturn(hash);
        when(item.getId()).thenReturn(Math.abs(path.hashCode()));
        when(item.getMediaType()).thenReturn(MediaType.OCTET_STREAM);
        when(item.getLength()).thenReturn(file != null ? file.length() : null);
        if (file != null) {
            try {
                when(item.getBufferedInputStream())
                        .thenAnswer(inv -> new BufferedInputStream(new FileInputStream(file)));
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }
        return item;
    }

    /**
     * The database as indexed: the sub-item of the encrypted one, with the secrets.json whose
     * key decrypted it, when IPED did; else a plain copy found in its place.
     */
    private static IItemReader databaseItem(File db, String keyPath) {
        IItemReader item = keyPath != null ? item(DB_PATH + ">>signal.db", "signal.db", db, "db") : item(DB_PATH, db, "db");
        // As indexed by the first pass
        when(item.getMediaType()).thenReturn(SignalParser.SIGNAL_DB_F);
        Metadata metadata = new Metadata();
        if (keyPath != null)
            metadata.set(SignalFiles.METADATA_KEY_PATH, keyPath);
        when(item.getMetadata()).thenReturn(metadata);
        return item;
    }

    /**
     * The encrypted signal.db as indexed once SignalCryptoParser decrypted it: what the
     * parser of app_parts finds, as the decrypted sub-item is indexed only after its second
     * pass.
     */
    private static IItemReader encryptedDatabaseItem(String keyPath) throws URISyntaxException {
        IItemReader item = item(DB_PATH, resource("test_signal_encrypted.db"), "enc-db");
        when(item.getMediaType()).thenReturn(SignalCryptoParser.SIGNAL_DB_ENCRYPTED);
        Metadata metadata = new Metadata();
        metadata.set(SignalFiles.METADATA_DECRYPTION_STATUS, "decrypted");
        metadata.set(SignalFiles.METADATA_KEY_PATH, keyPath);
        when(item.getMetadata()).thenReturn(metadata);
        return item;
    }

    private static IItemReader partItem(String part) throws URISyntaxException {
        return item(PARTS_DIR + part, resource("test_signal_app_parts/" + part), "enc-" + part);
    }

    /** Answers the queries the parsers make, as the case index would. */
    private IItemSearcher searcher() {
        return new IItemSearcher() {
            @Override
            public void close() {}

            @Override
            public Iterable<IItemReader> searchIterable(String luceneQuery) {
                return search(luceneQuery);
            }

            @Override
            public List<IItemReader> search(String query) {
                List<IItemReader> result = new ArrayList<>();
                try {
                    if (query.contains("secrets.json") && withSecrets) {
                        if (secrets.isEmpty())
                            secrets.add(resource("test_signal_secrets.json"));
                        for (int i = 0; i < secrets.size(); i++)
                            result.add(item("/case" + i + "/extra/Secrets/secrets.json", secrets.get(i), "s" + i));
                    }
                    else if (query.contains("\"" + DB_PATH + "-wal\"") && walFixture != null)
                        result.add(item(DB_PATH + "-wal", resource(walFixture), "w"));
                    else if (query.contains("databases/\"") && database != null)
                        result.add(database);
                    else if (query.startsWith("parentId:")) {
                        Set<String> terms = new HashSet<>(Arrays.asList(query.split(" OR ")));
                        for (IItemReader child : children)
                            if (terms.contains("parentId:" + child.getParentId()))
                                result.add(child);
                    }
                    else if (query.contains("app_parts"))
                        for (String part : PARTS)
                            if (query.contains(part))
                                result.add(partItem(part));
                } catch (URISyntaxException e) {
                    throw new AssertionError(e);
                }
                return result;
            }

            @Override
            public IItemReader searchFirst(String luceneQuery) {
                List<IItemReader> result = search(luceneQuery);
                return result.isEmpty() ? null : result.get(0);
            }

            @Override
            public String escapeQuery(String string) {
                return string;
            }
        };
    }

    /** A fresh record of the sub-items, as each item is parsed apart. */
    private void newTracker() {
        signalTracker = new EmbeddedSignalParser();
        signalContext.set(org.apache.tika.parser.Parser.class, signalTracker);
    }

    // ── The stages of the processing ─────────────────────────────────────────

    /** SignalCryptoParser on an encrypted signal.db. */
    private Metadata decryptDatabase(File db, boolean inProcessing) throws Exception {
        signalContext.set(IItemSearcher.class, searcher());
        signalContext.set(IItemReader.class, inProcessing ? item(DB_PATH, db, "db") : null);
        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, SignalCryptoParser.SIGNAL_DB_ENCRYPTED.toString());
        try (TikaInputStream is = TikaInputStream.get(new FileInputStream(db))) {
            new SignalCryptoParser().parse(is, new BodyContentHandler(-1), metadata, signalContext);
        }
        return metadata;
    }

    /** The encrypted fixture decrypted, with its write-ahead log, as its sub-item holds it. */
    private File decryptedFixture() throws Exception {
        newTracker();
        decryptDatabase(resource("test_signal_encrypted.db"), true);
        byte[] plain = signalTracker.decoded.get("signal.db");
        assertNotNull("The decrypted database is a sub-item named as the encrypted one", plain);
        File file = File.createTempFile("signal_decrypted", ".db");
        file.deleteOnExit();
        Files.write(file.toPath(), plain);
        newTracker();
        return file;
    }

    /** SignalParser on a plain database, in the processing or outside it. */
    private Metadata parse(File db, MediaType type, boolean inProcessing) throws Exception {
        return parse(db, type, inProcessing, null);
    }

    private Metadata parse(File db, MediaType type, boolean inProcessing, String keyPath) throws Exception {
        signalContext.set(IItemSearcher.class, searcher());
        signalContext.set(ItemInfo.class, new ItemInfo(0, "signal.db", null, null, DB_PATH, false));
        signalContext.set(IItemReader.class, inProcessing ? databaseItem(db, keyPath) : null);
        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, type.toString());
        try (TikaInputStream is = TikaInputStream.get(new FileInputStream(db))) {
            new SignalParser().parse(is, new BodyContentHandler(-1), metadata, signalContext);
        }
        return metadata;
    }

    /**
     * SignalAttachmentCryptoParser on each file of app_parts, once the database is indexed.
     * Returns the name of the decrypted sub-item by file, each indexed as a child of it.
     */
    private Map<String, String> decryptParts(File db, String keyPath) throws Exception {
        database = keyPath != null ? encryptedDatabaseItem(keyPath) : databaseItem(db, null);
        signalContext.set(IItemSearcher.class, searcher());
        Map<String, String> decrypted = new LinkedHashMap<>();
        for (String part : PARTS) {
            IItemReader file = partItem(part);
            signalContext.set(IItemReader.class, file);
            signalContext.set(ItemInfo.class, new ItemInfo(0, part, null, null, PARTS_DIR + part, false));
            Set<String> before = new HashSet<>(signalTracker.decoded.keySet());
            Metadata metadata = new Metadata();
            metadata.set(StandardParser.INDEXER_CONTENT_TYPE,
                    SignalAttachmentCryptoParser.SIGNAL_ATTACHMENT_ENCRYPTED.toString());
            try (TikaInputStream is = TikaInputStream.get(file.getBufferedInputStream())) {
                new SignalAttachmentCryptoParser().parse(is, new BodyContentHandler(-1), metadata, signalContext);
            } catch (EncryptedDocumentException e) {
                // Left encrypted, flagged as such
                assertNotNull(metadata.get(SignalFiles.METADATA_DECRYPTION_STATUS));
                continue;
            }
            assertEquals("decrypted", metadata.get(SignalFiles.METADATA_DECRYPTION_STATUS));
            for (String name : signalTracker.decoded.keySet()) {
                if (before.contains(name))
                    continue;
                Integer parentId = file.getId();
                IItemReader child = item(PARTS_DIR + part + ">>" + name, name, null, "dec-" + name);
                when(child.getParentId()).thenReturn(parentId);
                children.add(child);
                decrypted.put(part, name);
            }
        }
        return decrypted;
    }

    /** The second pass of SignalParser, with a fresh tracker. */
    private void chats(File db, String keyPath) throws Exception {
        newTracker();
        parse(db, SignalParser.SIGNAL_DB_F, true, keyPath);
    }

    /** A copy of the plain fixture with the given SQL applied, e.g. the hash columns of newer Signal versions. */
    private static File plainCopy(String... sql) throws Exception {
        File copy = File.createTempFile("signal", ".db");
        copy.deleteOnExit();
        Files.copy(resource("test_signal_attachments.db").toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + copy.getAbsolutePath());
                Statement st = conn.createStatement()) {
            for (String s : sql)
                st.execute(s);
        }
        return copy;
    }

    private static String sha256(String plainFixture) throws Exception {
        byte[] content = Files.readAllBytes(resource("test_signal_app_parts/" + plainFixture).toPath());
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(content));
    }

    /** secrets.json of another extraction: a Signal entry with another attachment key. */
    private static File otherExtractionSecrets() throws IOException {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        String json = "[{\"app\": \"org.thoughtcrime.securesms\", \"script_output\": ["
                + "{\"payload\": {\"sqlite db key\": \"" + "11".repeat(32) + "\"}},"
                + "{\"payload\": {\"signal attachment key\": {\"modernKey\": \""
                + Base64.getEncoder().withoutPadding().encodeToString(key) + "\"}}}]}]";
        File file = File.createTempFile("secrets", ".json");
        file.deleteOnExit();
        Files.write(file.toPath(), json.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static final String[] HASH_COLUMNS = {
            "ALTER TABLE attachment ADD COLUMN data_hash_start TEXT",
            "ALTER TABLE attachment ADD COLUMN data_hash_end TEXT" };

    private static String[] withHashes(String... sql) {
        List<String> all = new ArrayList<>(Arrays.asList(HASH_COLUMNS));
        all.addAll(Arrays.asList(sql));
        return all.toArray(new String[0]);
    }

    // ── Encrypted database ───────────────────────────────────────────────────

    public void testEncryptedDatabaseWithoutKeyIsFlagged() throws Exception {
        withSecrets = false;
        signalContext.set(ItemInfo.class, new ItemInfo(0, "signal.db", null, null, DB_PATH, false));
        Metadata metadata = new Metadata();
        try {
            metadata = decryptDatabase(resource("test_signal_encrypted.db"), true);
            fail("An encrypted database with no key must be flagged as encrypted");
        } catch (EncryptedDocumentException e) {
            // expected: the processing marks the item as encrypted
        }
        assertTrue("Nothing can be extracted without the key", signalTracker.decoded.isEmpty());
    }

    public void testDatabaseIsDecryptedIntoASubItem() throws Exception {
        Metadata metadata = decryptDatabase(resource("test_signal_encrypted.db"), true);
        assertEquals("decrypted", metadata.get(SignalFiles.METADATA_DECRYPTION_STATUS));
        assertEquals("The key comes from the secrets.json of the device", OWN_SECRETS,
                metadata.get(SignalFiles.METADATA_KEY_PATH));
        assertEquals(List.of("signal.db"), new ArrayList<>(signalTracker.decoded.keySet()));
        byte[] plain = signalTracker.decoded.get("signal.db");
        assertTrue(SignalCrypto.isPlainSqlite(Arrays.copyOf(plain, 16)));
        assertFalse("Nothing but the database: conversations come from its own parsing",
                signalTracker.contentTypes.contains(SignalParser.SIGNAL_CHAT.toString()));
    }

    /** A UFDR database decrypted or not, as phoneParsersToUse is all or external. */
    private Metadata decryptUfdrDatabase(boolean externalOnly) throws Exception {
        newTracker();
        signalContext.set(IItemSearcher.class, searcher());
        File db = resource("test_signal_encrypted.db");
        IItemReader item = item(DB_PATH, db, "db");
        when(item.getExtraAttribute(ExtraProperties.DATASOURCE_READER)).thenReturn("UfedXmlReader");
        signalContext.set(IItemReader.class, item);
        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, SignalCryptoParser.SIGNAL_DB_ENCRYPTED.toString());
        PhoneParsingConfig.setUfdrReaderName("UfedXmlReader");
        if (externalOnly)
            PhoneParsingConfig.enableExternalPhoneParsersOnly();
        try (TikaInputStream is = TikaInputStream.get(new FileInputStream(db))) {
            new SignalCryptoParser().parse(is, new BodyContentHandler(-1), metadata, signalContext);
        } finally {
            System.clearProperty(PhoneParsingConfig.PHONE_PARSERS_KEY);
            PhoneParsingConfig.setUfdrReaderName(null);
        }
        return metadata;
    }

    public void testUfdrDatabaseIsNotDecryptedWithExternalParsersOnly() throws Exception {
        decryptUfdrDatabase(false);
        assertEquals("With every parser, the UFDR database is decrypted", List.of("signal.db"),
                new ArrayList<>(signalTracker.decoded.keySet()));

        Metadata metadata = decryptUfdrDatabase(true);
        assertTrue("With phoneParsersToUse = external, no decrypted copy feeds SignalParser",
                signalTracker.decoded.isEmpty());
        assertNull(metadata.get(SignalFiles.METADATA_DECRYPTION_STATUS));
    }

    public void testWrongKeyIsRejected() throws Exception {
        // The plain fixture stands in for a key that does not match: decrypting a file
        // with the wrong key fails every page HMAC
        File copy = File.createTempFile("signal", ".db");
        copy.deleteOnExit();
        byte[] data = Files.readAllBytes(resource("test_signal_encrypted.db").toPath());
        data[100] ^= 1;
        Files.write(copy.toPath(), data);
        File out = File.createTempFile("signal_plain", ".db");
        out.deleteOnExit();
        SignalCrypto.Result result = SignalCrypto.decryptDatabase(copy, null, "00".repeat(32), out);
        assertEquals("No page may authenticate with a wrong key", 0, result.getVerified());
    }

    public void testDamagedFirstPageDoesNotRejectTheKey() throws Exception {
        // As in a database recovered after deletion: page 1 damaged, past the salt
        File copy = File.createTempFile("signal", ".db");
        copy.deleteOnExit();
        byte[] data = Files.readAllBytes(resource("test_signal_encrypted.db").toPath());
        data[100] ^= 1;
        Files.write(copy.toPath(), data);
        File out = File.createTempFile("signal_plain", ".db");
        out.deleteOnExit();
        SignalCrypto.Result result = SignalCrypto.decryptDatabase(copy, null,
                "6a1f0e9b3c5d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e2f", out);
        assertTrue(result.getPages() > 1);
        assertEquals("Only the damaged page fails", result.getPages() - 1, result.getVerified());
    }

    public void testDamagedDatabaseIsReportedNotSkipped() throws Exception {
        // The key still opens it, but page 1 holds the schema: unreadable, and an error
        // instead of a case that looks like it has no Signal data
        walFixture = null;
        File copy = File.createTempFile("signal", ".db");
        copy.deleteOnExit();
        byte[] data = Files.readAllBytes(resource("test_signal_encrypted.db").toPath());
        data[100] ^= 1;
        Files.write(copy.toPath(), data);
        try {
            decryptDatabase(copy, true);
            fail("A damaged database must be reported");
        } catch (EncryptedDocumentException e) {
            fail("The key opens it: it is damaged, not encrypted");
        } catch (TikaException e) {
            // expected: a parsing error on the item
        }
    }

    /** Random bytes that are neither SQLite nor a whole number of SQLCipher pages. */
    private static File notADatabase() throws IOException {
        byte[] data = new byte[5000];
        new java.util.Random(1).nextBytes(data);
        File other = File.createTempFile("signal", ".db");
        other.deleteOnExit();
        Files.write(other.toPath(), data);
        return other;
    }

    public void testOtherFileNamedSignalDbIsNotFlaggedAsEncrypted() throws Exception {
        withSecrets = false;
        decryptDatabase(notADatabase(), true);
        assertTrue(signalTracker.decoded.isEmpty());
    }

    public void testOtherFileNamedSignalDbIsNotFlaggedWithKeysInTheCase() throws Exception {
        decryptDatabase(notADatabase(), true);
        assertTrue(signalTracker.decoded.isEmpty());
    }

    public void testOtherFileOfWholePagesIsNotFlagged() throws Exception {
        // The size of a SQLCipher file, but outside Signal's folder and opened by no key:
        // another app's file, not an encrypted Signal database
        byte[] data = new byte[2 * 4096];
        new java.util.Random(2).nextBytes(data);
        File other = File.createTempFile("signal", ".db");
        other.deleteOnExit();
        Files.write(other.toPath(), data);
        Metadata metadata = decryptDatabase(other, true);
        assertNull(metadata.get(StandardParser.ENCRYPTED_DOCUMENT));
        assertNull(metadata.get(SignalFiles.METADATA_DECRYPTION_STATUS));
        assertTrue(signalTracker.decoded.isEmpty());
    }

    public void testTruncatedDatabaseInSignalsFolderIsFlagged() throws Exception {
        withSecrets = false;
        signalContext.set(ItemInfo.class, new ItemInfo(0, "db", null, null, DB_PATH, false));
        try {
            decryptDatabase(notADatabase(), true);
            fail("A cut-short signal.db in Signal's folder is still an encrypted database");
        } catch (EncryptedDocumentException e) {
            // expected
        }
    }

    public void testEveryPageAuthenticatesWithTheRightKey() throws Exception {
        File out = File.createTempFile("signal_plain", ".db");
        out.deleteOnExit();
        SignalCrypto.Result result = SignalCrypto.decryptDatabase(resource("test_signal_encrypted.db"),
                resource("test_signal_encrypted.db-wal"),
                "6a1f0e9b3c5d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e2f", out);
        assertTrue(result.getPages() > 0);
        assertEquals("Every page, main file and log, must pass its HMAC", result.getPages(), result.getVerified());
    }

    public void testEncryptedDatabaseIsReadWithTheKey() throws Exception {
        // Outside the processing: the decrypted sub-item is parsed as any plain database
        decryptDatabase(resource("test_signal_encrypted.db"), false);
        File plain = File.createTempFile("signal_decrypted", ".db");
        plain.deleteOnExit();
        Files.write(plain.toPath(), signalTracker.decoded.get("signal.db"));
        newTracker();
        parse(plain, SignalParser.SIGNAL_DB, false);
        assertTrue("Conversations must be read from the decrypted database",
                signalTracker.contentTypes.contains(SignalParser.SIGNAL_CHAT.toString()));
        assertTrue(signalTracker.messageBodies.contains("Hello from Alice!"));
    }

    public void testWriteAheadLogIsApplied() throws Exception {
        parse(decryptedFixture(), SignalParser.SIGNAL_DB, false);
        assertTrue("A message only in the -wal must be read",
                signalTracker.messageBodies.contains("only in the write-ahead log"));
    }

    // ── Attachments ──────────────────────────────────────────────────────────

    public void testFirstPassLeavesTheFilesToTheirParser() throws Exception {
        File db = decryptedFixture();
        Metadata metadata = parse(db, SignalParser.SIGNAL_DB, true, OWN_SECRETS);
        assertEquals("The conversations come in the second pass", SignalParser.SIGNAL_DB_F.toString(),
                metadata.get(StandardParser.INDEXER_CONTENT_TYPE));
        assertFalse(signalTracker.contentTypes.contains(SignalParser.SIGNAL_CHAT.toString()));
        assertTrue("Attachments are not decrypted by the database parser", signalTracker.decoded.isEmpty());
    }

    public void testAttachmentFilesAreDecrypted() throws Exception {
        Map<String, String> decrypted = decryptParts(decryptedFixture(), OWN_SECRETS);
        // Named as sent, or else as stored with the extension of the type; part1004 is shared
        // by two rows and comes out once, named after the first
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("part1001.mms", "part1001.png");
        expected.put("part1002.mms", "contrato.pdf");
        expected.put("part1004.mms", "part1004.png");
        expected.put("part1005.mms", "part1005.png");
        assertEquals(expected, decrypted);
        for (Map.Entry<String, String> e : decrypted.entrySet()) {
            byte[] content = Files.readAllBytes(resource("test_signal_app_parts/" + e.getKey() + ".plain").toPath());
            assertTrue("Attachment must decrypt to the original content",
                    Arrays.equals(content, signalTracker.decoded.get(e.getValue())));
        }
    }

    public void testSecondPassLinksDecryptedAttachments() throws Exception {
        File db = decryptedFixture();
        decryptParts(db, OWN_SECRETS);
        chats(db, OWN_SECRETS);

        // One item per attachment sent, under its message: 3, 6, 7, 16, 22 (file not in the
        // case) and 23 (never downloaded); the one of message 21 is a quoted thumbnail
        assertEquals(6, signalTracker.contentTypes.stream()
                .filter(SignalParser.SIGNAL_ATTACHMENT.toString()::equals).count());
        assertTrue(signalTracker.linkedItems.contains("hash:dec-part1001.png"));
        assertTrue(signalTracker.linkedItems.contains("hash:dec-contrato.pdf"));
        // Sent by the owner: the image of message 3 and the media of message 7
        assertTrue(signalTracker.sharedHashes.contains("hash:dec-part1001.png"));
        assertTrue(signalTracker.sharedHashes.contains("hash:dec-part1004.png"));
        // Received, and a quoted thumbnail: not shared by the owner
        assertFalse(signalTracker.sharedHashes.contains("hash:dec-contrato.pdf"));
        assertFalse(signalTracker.sharedHashes.contains("hash:dec-part1005.png"));

        assertTrue(signalTracker.messageBodies.contains("[Attachment: image/png]"));
        // Messages 16 and 22 were deleted for everyone, but their attachment rows remain
        assertTrue(signalTracker.messageBodies.contains("[Message deleted] [Attachment: contrato.pdf]"));
        assertTrue(signalTracker.messageBodies.stream()
                .anyMatch(b -> b.startsWith("[Message deleted by") && b.endsWith("[Attachment: Voice message]")));
        assertTrue("Text and attachment are both kept", signalTracker.messageBodies
                .contains("🔒 Evidência & <prova> \"anexada\" [Attachment: image/png]"));

        String html = String.join("\n", signalTracker.chatHtml);
        // j2html escapes the quotes of attribute values, which the browser reads back
        assertTrue(html.contains("app.open(&#x27;hash:dec-part1001.png&#x27;)"));
        assertTrue(html.contains("foto da prova"));
        assertTrue(html.contains(SignalEvents.text("Attachment.Missing")));
        assertTrue(html.contains(SignalEvents.text("Attachment.NoFile")));
        assertFalse(html.contains(SignalEvents.text("Attachment.Encrypted")));
        assertFalse(html.contains(SignalEvents.text("Attachment.NotDecrypted")));
    }

    public void testAttachmentKeyOfAnotherExtractionIsNotTriedOnAnEncryptedDatabase() throws Exception {
        // The extraction that opens the database captured no attachment key; another one did
        File databaseKeyOnly = File.createTempFile("secrets", ".json");
        databaseKeyOnly.deleteOnExit();
        Files.write(databaseKeyOnly.toPath(), ("[{\"app\": \"org.thoughtcrime.securesms\", \"script_output\": ["
                + "{\"payload\": {\"sqlite db key\": \"6a1f0e9b3c5d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e2f\"}}]}]")
                .getBytes(StandardCharsets.UTF_8));
        secrets.add(databaseKeyOnly);
        secrets.add(otherExtractionSecrets());
        File db = decryptedFixture();
        assertTrue(decryptParts(db, OWN_SECRETS).isEmpty());

        chats(db, OWN_SECRETS);
        String html = String.join("\n", signalTracker.chatHtml);
        assertTrue(html.contains(SignalEvents.text("Attachment.Encrypted")));
        assertFalse(html.contains(SignalEvents.text("Attachment.NotDecrypted")));
    }

    public void testUnverifiedKeyWithoutStoredHashIsNotTakenForTheFile() throws Exception {
        // A plain copy, no hash columns (older Signal), and only another device's key
        walFixture = null;
        secrets.add(otherExtractionSecrets());
        assertTrue("Random bytes from a wrong key are not the file",
                decryptParts(resource("test_signal_attachments.db"), null).isEmpty());
    }

    public void testAttachmentsStayEncryptedWithoutTheKey() throws Exception {
        // A plain copy of the database, but no secrets.json in the case
        withSecrets = false;
        walFixture = null;
        File db = resource("test_signal_attachments.db");
        Metadata metadata = parse(db, SignalParser.SIGNAL_DB, true);
        assertEquals(SignalParser.SIGNAL_DB_F.toString(), metadata.get(StandardParser.INDEXER_CONTENT_TYPE));
        assertTrue("Nothing can be decrypted without the key", decryptParts(db, null).isEmpty());

        chats(db, null);
        // Linked to the encrypted file itself, which is still the evidence
        assertTrue(signalTracker.linkedItems.contains("hash:enc-part1001.mms"));
        assertTrue("The hash of an encrypted copy is not a shared file", signalTracker.sharedHashes.isEmpty());
        String html = String.join("\n", signalTracker.chatHtml);
        assertTrue(html.contains(SignalEvents.text("Attachment.Encrypted")));
    }

    public void testAttachmentNotMatchingTheStoredHashIsNotExtracted() throws Exception {
        walFixture = null;
        File db = plainCopy(withHashes(
                "UPDATE attachment SET data_hash_end = '" + sha256("part1001.mms.plain") + "' WHERE _id = 1",
                // What a wrong key or a damaged file would decrypt to
                "UPDATE attachment SET data_hash_start = 'bm90IHRoZSBzYW1lIGNvbnRlbnQ=' WHERE _id = 2"));
        Map<String, String> decrypted = decryptParts(db, null);
        assertEquals("part1001.png", decrypted.get("part1001.mms"));
        assertFalse("Content that does not match Signal's hash is not the file",
                decrypted.containsKey("part1002.mms"));

        chats(db, null);
        assertFalse(signalTracker.sharedHashes.contains("hash:dec-contrato.pdf"));
        String html = String.join("\n", signalTracker.chatHtml);
        assertTrue(html.contains(SignalEvents.text("Attachment.NotDecrypted")));
        assertFalse(html.contains(SignalEvents.text("Attachment.Encrypted")));
    }

    public void testKeysOfSeveralExtractionsAreToldApartByHash() throws Exception {
        walFixture = null;
        // The other extraction's key comes first
        secrets.add(otherExtractionSecrets());
        secrets.add(resource("test_signal_secrets.json"));
        File db = plainCopy(withHashes(
                "UPDATE attachment SET data_hash_end = '" + sha256("part1001.mms.plain") + "' WHERE _id = 1"));
        Map<String, String> decrypted = decryptParts(db, null);
        assertEquals("The key matched by one hash decrypts the files with none", 4, decrypted.size());
        byte[] expected = Files.readAllBytes(resource("test_signal_app_parts/part1002.mms.plain").toPath());
        assertTrue(Arrays.equals(expected, signalTracker.decoded.get("contrato.pdf")));
    }

    public void testKeysOfSeveralExtractionsWithoutHashesAreNotGuessed() throws Exception {
        walFixture = null;
        secrets.add(otherExtractionSecrets());
        secrets.add(resource("test_signal_secrets.json"));
        File db = resource("test_signal_attachments.db");
        assertTrue("With no way to tell the keys apart, none is taken", decryptParts(db, null).isEmpty());

        chats(db, null);
        String html = String.join("\n", signalTracker.chatHtml);
        assertFalse("Keys were found, just not one that could be told apart",
                html.contains(SignalEvents.text("Attachment.Encrypted")));
        assertTrue(html.contains(SignalEvents.text("Attachment.NotDecrypted")));
    }

    public void testSharedFileWithTwoNamesIsExtractedOnce() throws Exception {
        walFixture = null;
        // Attachments 5 and 6 share part1004.mms
        File db = plainCopy("UPDATE attachment SET file_name = 'a.png' WHERE _id = 5",
                "UPDATE attachment SET file_name = 'b.png' WHERE _id = 6");
        assertEquals("a.png", decryptParts(db, null).get("part1004.mms"));

        chats(db, null);
        // Both messages link the one sub-item; message 7 was sent by the owner
        assertTrue(signalTracker.linkedItems.contains("hash:dec-a.png"));
        assertFalse(signalTracker.linkedItems.stream().anyMatch(l -> l.contains("b.png")));
        assertTrue(signalTracker.sharedHashes.contains("hash:dec-a.png"));
        String html = String.join("\n", signalTracker.chatHtml);
        assertFalse("Neither row is left without its file", html.contains(SignalEvents.text("Attachment.Encrypted"))
                || html.contains(SignalEvents.text("Attachment.NotDecrypted")));
    }

    public void testFileNotInTheDatabaseIsLeftEncrypted() throws Exception {
        walFixture = null;
        // A database that does not know the files of app_parts, e.g. another app's
        File db = plainCopy("DELETE FROM attachment");
        assertTrue(decryptParts(db, null).isEmpty());
    }

    public void testPlainDatabaseWithoutAttachmentsIsUnchanged() throws Exception {
        // Outside the processing, both passes run at once
        signalContext.set(IItemSearcher.class, searcher());
        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, SignalParser.SIGNAL_DB.toString());
        try (TikaInputStream is = TikaInputStream.get(new FileInputStream(resource("test_signal.db")))) {
            new SignalParser().parse(is, new BodyContentHandler(-1), metadata, signalContext);
        }
        assertTrue(signalTracker.decoded.isEmpty());
        assertTrue(signalTracker.linkedItems.isEmpty());
        assertEquals(Collections.emptyList(), new ArrayList<>(signalTracker.sharedHashes));
    }

    // ── Replies and reactions ────────────────────────────────────────────────

    private static final String[] QUOTE_COLUMNS = {
            "ALTER TABLE message ADD COLUMN quote_id INTEGER DEFAULT 0",
            "ALTER TABLE message ADD COLUMN quote_author INTEGER DEFAULT 0",
            "ALTER TABLE message ADD COLUMN quote_body TEXT DEFAULT NULL",
            "ALTER TABLE message ADD COLUMN quote_missing INTEGER DEFAULT 0" };

    private static String[] withQuotes(String... sql) {
        List<String> all = new ArrayList<>(Arrays.asList(QUOTE_COLUMNS));
        all.addAll(Arrays.asList(sql));
        return all.toArray(new String[0]);
    }

    private String chatHtmlOf(File db) throws Exception {
        walFixture = null;
        // Outside the processing: the conversations are built at once
        parse(db, SignalParser.SIGNAL_DB, false);
        return String.join("\n", signalTracker.chatHtml);
    }

    public void testReplyShowsTheQuotedMessage() throws Exception {
        // Message 2, from the owner, replies to Alice's message 1
        String html = chatHtmlOf(plainCopy(withQuotes(
                "UPDATE message SET quote_id = 1700000010000, quote_author = 1, quote_body = 'Hello from Alice!' WHERE _id = 2")));
        // As the WhatsApp report draws a reply
        assertTrue(html.contains("<div class=\"quoteTo\" onclick=\"goToAnchorId(&#x27;1&#x27;,0);\"><div class=\"quoteContent\">"
                + "<div class=\"quoteMsg\"><span class=\"quoteUser\">Alice Walker (+5511999990001)</span><br>Hello from Alice!"
                + "</div></div></div>\nHi Alice, how are you?<br>"));
        assertTrue("The original is the anchor the reply jumps to", html.contains("<div id=\"1\" class=\"line\">"));
    }

    public void testChatPageHasEveryElementChatJsLooksUp() throws Exception {
        // chat.js fails on a missing element, as the notice of a quoted message that is in
        // another fragment of the conversation
        String html = chatHtmlOf(plainCopy());
        String js;
        try (java.io.InputStream in = SignalParser.class.getResourceAsStream("/iped/parsers/util/js/chat.js")) {
            js = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("getElementById\\(['\"]([\\w-]+)['\"]\\)").matcher(js);
        Set<String> missing = new java.util.TreeSet<>();
        while (m.find())
            if (!html.contains("id=\"" + m.group(1) + "\""))
                missing.add(m.group(1));
        // Only on the pages that show it while they load
        missing.remove("loading-modal");
        assertEquals(Collections.emptySet(), missing);
    }

    public void testReplyToAMessageNoLongerOnTheDevice() throws Exception {
        String html = chatHtmlOf(plainCopy(withQuotes(
                "UPDATE message SET quote_id = 1699999999999, quote_author = 1, quote_body = 'gone', quote_missing = 1 WHERE _id = 2")));
        assertTrue(html.contains("<div class=\"quoteTo\"><div class=\"quoteContent\"><div class=\"quoteMsg\">"
                + "<span class=\"quoteUser\">Alice Walker (+5511999990001)</span><br>gone"));
        assertTrue(html.contains(iped.parsers.util.Messages.getString("WhatsAppReport.QuoteNotFound")));
    }

    public void testOriginalFoundLaterIsNotReportedMissing() throws Exception {
        // quote_missing is what Signal knew when the reply arrived; the original is here now
        String html = chatHtmlOf(plainCopy(withQuotes(
                "UPDATE message SET quote_id = 1700000010000, quote_author = 1, quote_body = 'Hello from Alice!', quote_missing = 1 WHERE _id = 2")));
        assertTrue(html.contains("goToAnchorId(&#x27;1&#x27;,0)"));
        assertFalse(html.contains(iped.parsers.util.Messages.getString("WhatsAppReport.QuoteNotFound")));
    }

    // ── Edited messages ──────────────────────────────────────────────────────

    /**
     * The columns of an edit, and message 14 edited twice as Signal writes it: each edit
     * is a new row with the date it was sent, the date_received of the edited message
     * and the id of the first revision; the superseded rows name the last one.
     */
    private static final String[] EDITED_TWICE = {
            "ALTER TABLE message ADD COLUMN original_message_id INTEGER DEFAULT NULL",
            "ALTER TABLE message ADD COLUMN revision_number INTEGER DEFAULT 0",
            "UPDATE message SET original_message_id = 14, revision_number = 1, date_received = 1700000045000 WHERE _id = 15",
            "INSERT INTO message (_id, thread_id, from_recipient_id, date_sent, date_received, body, type, "
                    + "original_message_id, revision_number) "
                    + "SELECT 40, thread_id, from_recipient_id, 1700000050000, 1700000045000, 'Meet at 11am', type, 14, 2 "
                    + "FROM message WHERE _id = 14",
            "UPDATE message SET latest_revision_id = 40 WHERE _id IN (14, 15)" };

    private static String[] editedTwice(String... sql) {
        List<String> all = new ArrayList<>(Arrays.asList(EDITED_TWICE));
        all.addAll(Arrays.asList(sql));
        return all.toArray(new String[0]);
    }

    private Metadata messageWithBody(String body) {
        for (Metadata m : signalTracker.communications)
            if (body.equals(m.get(ExtraProperties.MESSAGE_BODY)))
                return m;
        return null;
    }

    private static String time(long millis) {
        return ReportGenerator.formatDateTime(new Date(millis));
    }

    public void testEditedMessageShowsItsPreviousVersions() throws Exception {
        String html = chatHtmlOf(plainCopy(EDITED_TWICE));
        String edited = iped.parsers.util.Messages.getString("WhatsAppReport.EditedOn");
        // One message, where it was first sent, with the date of its last edit
        assertTrue(html.contains("Meet at 11am<br>\n<span class=\"time\">" + time(1700000045000L) + "<br>" + edited
                + " " + time(1700000050000L) + "</span>"));
        // And what it said before, from the first version, each with its own date
        assertTrue(html.contains("<div class=\"previousVersions\"><span class=\"previousVersionsTitle\">"
                + iped.parsers.util.Messages.getString("SignalReport.Message.PreviousVersions") + "</span>"
                + "<div class=\"previousVersion\"><span class=\"previousVersionNumber\">1</span><span>Meet at 9am"
                + "<span class=\"time\">" + time(1700000045000L) + "</span></span></div>"
                + "<div class=\"previousVersion\"><span class=\"previousVersionNumber\">2</span><span>Meet at 10am"
                + "<span class=\"time\">" + time(1700000046000L) + "</span></span></div></div>"));
        assertFalse(html.contains(iped.parsers.util.Messages.getString("SignalReport.Message.EarlierRevision")));
        assertFalse("The earlier revisions are not messages of the conversation",
                html.contains("<div id=\"14\" class=\"line\">") || html.contains("<div id=\"15\" class=\"line\">"));

        Metadata msg = messageWithBody("Meet at 11am");
        assertEquals("true", msg.get(ExtraProperties.COMMUNICATION_IS_EDITED));
        assertEquals(new Date(1700000050000L), msg.getDate(ExtraProperties.COMMUNICATION_EDIT_DATE));
        assertEquals(new Date(1700000045000L), msg.getDate(ExtraProperties.COMMUNICATION_DATE));
        assertEquals(List.of("Meet at 9am", "Meet at 10am"),
                Arrays.asList(msg.getValues(ExtraProperties.COMMUNICATION_PREVIOUS_VERSIONS)));
        assertNull(messageWithBody("Meet at 10am"));
    }

    public void testPreviousVersionWithOnlyMediaIsNotShownAsEmpty() throws Exception {
        // Message 3 is a picture with no text, which got a caption in an edit
        String html = chatHtmlOf(plainCopy(editedTwice(
                "INSERT INTO message (_id, thread_id, from_recipient_id, date_sent, date_received, body, type, "
                        + "original_message_id, revision_number) "
                        + "SELECT 41, thread_id, from_recipient_id, 1700000035000, 1700000030000, 'With a caption now', type, 3, 1 "
                        + "FROM message WHERE _id = 3",
                "UPDATE message SET latest_revision_id = 41 WHERE _id = 3")));
        assertTrue(html.contains("<span class=\"previousVersionNumber\">1</span><span><i>image/png</i>"
                + "<span class=\"time\">" + time(1700000030000L) + "</span></span>"));
        // Only the texts are previous versions in the metadata
        Metadata msg = messageWithBody("With a caption now");
        assertEquals("true", msg.get(ExtraProperties.COMMUNICATION_IS_EDITED));
        assertNull(msg.get(ExtraProperties.COMMUNICATION_PREVIOUS_VERSIONS));
    }

    public void testEditWithoutItsEarlierRevisionsStaysInPlace() throws Exception {
        // Only the last revision is left: it is still an edit, by its original_message_id,
        // and its date_received, copied from the first revision, is where Signal shows it
        chatHtmlOf(plainCopy(editedTwice("DELETE FROM message WHERE _id IN (14, 15)")));
        Metadata msg = messageWithBody("Meet at 11am");
        assertEquals("true", msg.get(ExtraProperties.COMMUNICATION_IS_EDITED));
        assertEquals(new Date(1700000050000L), msg.getDate(ExtraProperties.COMMUNICATION_EDIT_DATE));
        assertEquals(new Date(1700000045000L), msg.getDate(ExtraProperties.COMMUNICATION_DATE));
        assertNull(msg.get(ExtraProperties.COMMUNICATION_PREVIOUS_VERSIONS));
    }

    public void testEarlierRevisionWithoutTheLastOneIsKeptAndFlagged() throws Exception {
        String html = chatHtmlOf(plainCopy("DELETE FROM message WHERE _id = 15"));
        assertTrue(html.contains(iped.parsers.util.Messages.getString("SignalReport.Message.EarlierRevision")));
        Metadata msg = messageWithBody("[Edited, earlier version] Meet at 9am");
        assertNotNull(msg);
        assertNull(msg.get(ExtraProperties.COMMUNICATION_IS_EDITED));
    }

    public void testReplyToAnEarlierRevisionGoesToTheMessage() throws Exception {
        // Signal moves the quotes to each new revision; one left behind still finds the message
        String html = chatHtmlOf(plainCopy(withQuotes(editedTwice(
                "UPDATE message SET quote_id = 1700000045000, quote_author = 1, quote_body = 'Meet at 9am' WHERE _id = 21"))));
        assertTrue(html.contains("goToAnchorId(&#x27;40&#x27;,0)"));
    }

    public void testQuoteWithoutAuthorOrTextIsNotAReply() throws Exception {
        // Signal's own rule: a quote id, an author, and text or a quoted attachment
        String html = chatHtmlOf(plainCopy(withQuotes(
                "UPDATE message SET quote_id = 1700000010000, quote_author = 0, quote_body = 'x' WHERE _id = 2",
                "UPDATE message SET quote_id = 1700000010000, quote_author = 1, quote_body = '' WHERE _id = 14")));
        assertFalse(html.contains("<div class=\"quoteContent\">"));
    }

    public void testQuotedAttachmentIsShownInsideTheQuote() throws Exception {
        // Attachment 7 is the thumbnail of the media message 21 quotes
        String html = chatHtmlOf(plainCopy(withQuotes(
                "UPDATE message SET quote_id = 1700000010000, quote_author = 1 WHERE _id = 21")));
        int quote = html.indexOf("<div class=\"quoteContent\">");
        int replyBody = html.indexOf("see you tomorrow<br>");
        assertTrue("The quoted media is shown in the quote, above the reply", quote >= 0 && replyBody > quote);
        // Outside the processing there is no file, so no thumbnail: an icon stands for it,
        // and the media is not shown again below the reply
        String reply = html.substring(quote, html.indexOf("</div></div>", replyBody));
        assertFalse(reply.contains("class=\"attachImg\""));
        assertFalse(reply.contains("class=\"imageImg\""));
    }

    public void testReactionsAreShownWithTheirAuthor() throws Exception {
        String html = chatHtmlOf(plainCopy(
                "CREATE TABLE reaction (_id INTEGER PRIMARY KEY, message_id INTEGER NOT NULL, author_id INTEGER NOT NULL,"
                        + " emoji TEXT NOT NULL, date_sent INTEGER NOT NULL, date_received INTEGER NOT NULL)",
                "INSERT INTO reaction VALUES (1, 1, 5, '\uD83D\uDE00', 1700000025000, 1700000025000)",
                "INSERT INTO reaction VALUES (2, 1, 1, '\u2764\uFE0F', 1700000026000, 1700000026000)"));
        // As the WhatsApp report shows them: the emojis below the bubble, who and when on hover
        assertTrue(html.contains("<div class=\"reaction from\">"));
        assertTrue("The tooltip has who and when",
                html.matches("(?s).*<span class=\"tt\">.*Device Owner \\([^)]*\\) \\[\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}[^\\]]*\\]<br>.*Alice Walker \\([^)]*\\) \\[.*"));
    }

    // ── Detection ────────────────────────────────────────────────────────────

    public void testPlainDatabaseIsDetectedByItsTables() throws Exception {
        try (TikaInputStream tis = TikaInputStream.get(resource("test_signal_attachments.db").toPath())) {
            assertEquals(SignalParser.SIGNAL_DB, new SQLiteContainerDetector().detect(tis, new Metadata(), new ParseContext()));
        }
    }

    // ── Keys ─────────────────────────────────────────────────────────────────

    public void testKeysAreReadFromTheSignalEntry() throws Exception {
        SignalKeys keys;
        try (TikaInputStream is = TikaInputStream.get(new FileInputStream(resource("test_signal_secrets.json")))) {
            keys = SignalKeys.read(is);
        }
        // Another app's entry, listed first, must not be taken
        assertEquals("6a1f0e9b3c5d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e2f", keys.getDatabaseKey());
        assertEquals(32, keys.getAttachmentKey().length);
        assertEquals(31, keys.getAttachmentKey()[31]);
    }

    public void testUnreadableAttachmentKeyKeepsTheDatabaseKey() throws Exception {
        String json = "[{\"app\": \"org.thoughtcrime.securesms\", \"script_output\": ["
                + "{\"payload\": {\"sqlite db key\": \"abcd\"}},"
                + "{\"payload\": {\"signal attachment key\": \"not json\"}}]}]";
        SignalKeys keys = SignalKeys.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        assertEquals("abcd", keys.getDatabaseKey());
        assertNull(keys.getAttachmentKey());
    }
}
