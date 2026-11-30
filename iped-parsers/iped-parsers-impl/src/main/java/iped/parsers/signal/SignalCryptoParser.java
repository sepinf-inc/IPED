package iped.parsers.signal;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.data.IItemReader;
import iped.parsers.signal.SignalFiles.DecryptionStatus;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.PhoneParsingConfig;
import iped.search.IItemSearcher;

/**
 * Decrypts the SQLCipher databases of Signal for Android: signal.db, with the messages,
 * and signal-key-value.db, with the account, both encrypted with the "sqlite db key" of
 * the secrets.json the extraction captured. The decrypted database, with its write-ahead
 * log applied, is created as a sub-item of the encrypted one, with the same name, and is
 * parsed as any other database: signal.db by {@link SignalParser}.
 *
 * A database UFED already decrypted into the UFDR (signal.db/signal.db.decrypted) is still
 * decrypted when a key of the case opens it, unlike {@code WhatsAppCryptoParser} does with
 * WhatsApp backups: the copy of Physical Analyzer misses what the write-ahead log holds (the
 * frames of page 1 are left encrypted in its signal.db.decrypted-wal, so SQLite discards the
 * log), and here every page is authenticated. {@link SignalParser} then skips the copy; with
 * no key that opens the original, the copy is what is read.
 */
public class SignalCryptoParser extends AbstractParser {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(SignalCryptoParser.class);

    // signal.db as found on the device: SQLCipher, matched by file name
    public static final MediaType SIGNAL_DB_ENCRYPTED = MediaType.application("x-signal-db-encrypted");
    // signal-key-value.db as found on the device, matched by file name
    public static final MediaType SIGNAL_KEY_VALUE_ENCRYPTED = MediaType.application("x-signal-key-value-encrypted");

    private static final Set<MediaType> SUPPORTED_TYPES = MediaType.set(SIGNAL_DB_ENCRYPTED, SIGNAL_KEY_VALUE_ENCRYPTED);

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        if (metadata.get(SignalFiles.METADATA_DECRYPTION_STATUS) != null) {
            // Already handled when the case was processed: this is a later parsing done by
            // the analysis app, e.g. to build the text view
            return;
        }

        IItemReader item = context.get(IItemReader.class);
        // With phoneParsersToUse = external, what came from a UFDR is left to the external
        // (UFED) decoding. The decrypted database is a sub-item that does not carry the
        // UFDR origin, so SignalParser would build the chats from it: it is not created
        if (PhoneParsingConfig.isExternalPhoneParsersOnly() && PhoneParsingConfig.isFromUfdrDatasourceReader(item))
            return;

        EmbeddedDocumentExtractor extractor = context.get(EmbeddedDocumentExtractor.class,
                new ParsingEmbeddedDocumentExtractor(context));
        IItemSearcher searcher = context.get(IItemSearcher.class);
        ItemInfo itemInfo = context.get(ItemInfo.class);
        String itemPath = itemInfo != null ? itemInfo.getPath() : item != null ? item.getPath() : "";

        try (TemporaryResources tmp = new TemporaryResources()) {
            TikaInputStream tis = TikaInputStream.get(stream, tmp);
            byte[] prefix = new byte[16];
            int read = tis.peek(prefix);
            // A deleted database overwritten with zeros, or a truncated one, is not an
            // encrypted database and must not be flagged as one
            if (read < prefix.length || Arrays.equals(prefix, new byte[prefix.length])) {
                LOGGER.debug("{} has no database content, skipping it", itemPath);
                return;
            }
            if (SignalCrypto.isPlainSqlite(prefix)) {
                LOGGER.debug("{} is not encrypted, skipping it", itemPath);
                return;
            }
            // Signal's SQLCipher file is a whole number of pages. Outside the app's folder,
            // anything else with the name is another app's file, not an encrypted database,
            // and so is one no key of the case opens; inside it, a truncated copy is still
            // tried, and flagged if no key opens it
            File database = tis.getFile();
            String path = SignalFiles.normalize(itemPath);
            boolean inSignalFolder = path != null && path.contains(SignalFiles.SIGNAL_PACKAGE + "/");
            if (!inSignalFolder && database.length() % SignalCrypto.PAGE_SIZE != 0) {
                LOGGER.debug("{} is not a SQLCipher database, skipping it", itemPath);
                return;
            }

            boolean decryptedByUfed = PhoneParsingConfig.isDecryptedByUfed(item, searcher);

            List<SignalKeys> candidates = SignalKeys.findAll(searcher);
            boolean anyDatabaseKey = candidates.stream().anyMatch(k -> k.getDatabaseKey() != null);
            File wal = null;
            if (anyDatabaseKey && item != null) {
                IItemReader walItem = SignalFiles.findItemInAppFolder(searcher, item,
                        SignalFiles.normalize(item.getPath()) + "-wal");
                wal = walItem != null ? SignalFiles.copyToTemp(walItem, tmp) : null;
            }

            File plain = tmp.createTemporaryFile();
            SignalCrypto.Result[] opened = new SignalCrypto.Result[1];
            SignalKeys keys = anyDatabaseKey ? decrypt(database, wal, candidates, plain, opened) : null;
            if (keys == null && !inSignalFolder) {
                LOGGER.debug("{} is not in Signal's folder and no Signal key opens it, skipping it", itemPath);
                return;
            }
            metadata.set(StandardParser.ENCRYPTED_DOCUMENT, Boolean.toString(true));
            if (keys == null && decryptedByUfed) {
                // The copy UFED decrypted into the UFDR is read instead
                LOGGER.info("Skipping {}, no key of the case opens it and it was already decrypted by UFED", itemPath);
                metadata.set(SignalFiles.METADATA_DECRYPTION_STATUS, DecryptionStatus.alreadyDecrypted.toString());
                return;
            }
            if (keys == null) {
                String message = anyDatabaseKey ? "No Signal key found in the case opens this database"
                        : "Signal database is encrypted and its key was not found in the case";
                metadata.set(SignalFiles.METADATA_DECRYPTION_STATUS,
                        (anyDatabaseKey ? DecryptionStatus.failed : DecryptionStatus.keyNotFound).toString());
                metadata.set(SignalFiles.METADATA_DECRYPTION_ERROR, message);
                // Flagged as an encrypted item by the processing
                throw new EncryptedDocumentException(message);
            }

            metadata.set(SignalFiles.METADATA_DECRYPTION_STATUS, DecryptionStatus.decrypted.toString());
            if (keys.getSource() != null)
                metadata.set(SignalFiles.METADATA_KEY_PATH, keys.getSource());
            SignalCrypto.Result result = opened[0];
            if (result.getVerified() < result.getPages()) {
                String warning = (result.getPages() - result.getVerified()) + " of " + result.getPages()
                        + " pages failed authentication; the data read from them may be incomplete";
                LOGGER.warn("Signal database {}: {}", itemPath, warning);
                metadata.set(SignalFiles.METADATA_DECRYPTION_ERROR, warning);
                // Opened by its key but unreadable: reported as a parsing error, instead of
                // a case that looks like it has no Signal data at all
                if (!isReadable(plain))
                    throw new TikaException("Signal database " + itemPath
                            + " was decrypted, but its damaged pages leave it unreadable");
            }

            String name = item != null && item.getName() != null ? item.getName()
                    : metadata.get(org.apache.tika.metadata.TikaCoreProperties.RESOURCE_NAME_KEY);
            Metadata decrypted = SignalFiles.decryptedMetadata(name != null ? name : "signal.db", item,
                    keys.getSource());
            SignalFiles.extract(plain, decrypted, handler, extractor);
        }
    }

    /**
     * Tries each key found in the case and returns the one that opens the database, or null.
     * Every page carries an HMAC, so a key from another extraction is told apart at once.
     */
    static SignalKeys decrypt(File database, File wal, List<SignalKeys> candidates, File output,
            SignalCrypto.Result[] opened) throws IOException {
        for (SignalKeys keys : candidates) {
            if (keys.getDatabaseKey() == null)
                continue;
            SignalCrypto.Result result = SignalCrypto.decryptDatabase(database, wal, keys.getDatabaseKey(), output);
            if (result.getVerified() == 0)
                continue;
            opened[0] = result;
            return keys;
        }
        return null;
    }

    /** Whether SQLite reads the schema of the decrypted database. */
    private static boolean isReadable(File plain) {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + plain.getAbsolutePath());
                Statement st = connection.createStatement()) {
            st.executeQuery("SELECT count(*) FROM sqlite_master").close();
            return true;
        } catch (SQLException e) {
            return false;
        }
    }
}
