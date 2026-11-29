package iped.parsers.signal;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.apache.commons.io.IOUtils;
import org.apache.tika.config.TikaConfig;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypeException;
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
import iped.properties.BasicProps;
import iped.search.IItemSearcher;

/**
 * Decrypts the files Signal for Android encrypts with its attachment secret, the
 * "signal attachment key" (modernKey) of the secrets.json the extraction captured:
 * <ul>
 * <li>the media and thumbnails of app_parts (part*.mms), AES-CTR with a key derived from the
 * data_random or thumbnail_random of their row in the attachment table, so the database of
 * the app, decrypted, must be in the case;</li>
 * <li>the files of the Glide image cache, which carry their random and a check value.</li>
 * </ul>
 * The decrypted file is created as a sub-item of the encrypted one, which {@link SignalParser}
 * links to the messages. The content of a media file is checked against the hash Signal
 * stored for it; with none, a key not known to belong to the database must yield a known
 * format, as AES-CTR has no authentication and a wrong key gives random bytes.
 */
public class SignalAttachmentCryptoParser extends AbstractParser {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(SignalAttachmentCryptoParser.class);

    // A file of app_parts as found on the device, matched by its name
    public static final MediaType SIGNAL_ATTACHMENT_ENCRYPTED = MediaType.application("x-signal-attachment-encrypted");
    // A file of Signal's Glide disk cache, matched by its magic bytes
    public static final MediaType SIGNAL_IMAGE_CACHE = MediaType.application("x-signal-image-cache");

    private static final Set<MediaType> SUPPORTED_TYPES = MediaType.set(SIGNAL_ATTACHMENT_ENCRYPTED, SIGNAL_IMAGE_CACHE);

    private static final String THUMBNAIL_SUFFIX = "_thumbnail";
    private static final String DECRYPTED_SUFFIX = "_decrypted";

    // The attachment rows of the last databases read, as every file of app_parts needs them.
    // Each database is read by the first of its files; the others wait for that read only
    private static final int CACHED_DATABASES = 4;
    private static final Map<String, CompletableFuture<Attachments>> CACHE = Collections
            .synchronizedMap(new LinkedHashMap<String, CompletableFuture<Attachments>>(CACHED_DATABASES, 0.75f, true) {
                private static final long serialVersionUID = 1L;

                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CompletableFuture<Attachments>> eldest) {
                    return size() > CACHED_DATABASES;
                }
            });

    /** The rows of the attachment table of one database, by stored file. */
    private static class Attachments {
        final Map<String, List<SignalAttachment>> byFile = new HashMap<>();
        final Map<String, List<SignalAttachment>> byThumbnail = new HashMap<>();
        // The secrets.json whose database key opened the database, if it was encrypted
        String keyPath;
        // With keys of several extractions and no keyPath, the one that decrypted some
        // file of the database to the hash Signal stored for it
        boolean probed;
        byte[] verifiedKey;
    }

    // Files decrypted to tell apart the keys of several extractions
    private static final int MAX_KEY_PROBES = 3;

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        if (metadata.get(SignalFiles.METADATA_DECRYPTION_STATUS) != null) {
            // Already handled when the case was processed: a later parsing by the analysis app
            return;
        }
        EmbeddedDocumentExtractor extractor = context.get(EmbeddedDocumentExtractor.class,
                new ParsingEmbeddedDocumentExtractor(context));
        String contentType = metadata.get(StandardParser.INDEXER_CONTENT_TYPE);
        if (SIGNAL_IMAGE_CACHE.toString().equals(contentType))
            parseImageCache(stream, handler, metadata, context, extractor);
        else
            parsePart(handler, metadata, context, extractor);
    }

    private static void parsePart(ContentHandler handler, Metadata metadata, ParseContext context,
            EmbeddedDocumentExtractor extractor) throws IOException, SAXException, TikaException {
        ItemInfo info = context.get(ItemInfo.class);
        String path = SignalFiles.normalize(info != null ? info.getPath() : "");
        // Only inside Signal's own folder: other apps may name files alike
        if (!path.contains(SignalFiles.SIGNAL_PACKAGE + "/" + SignalFiles.PARTS_DIR))
            return;

        metadata.set(StandardParser.ENCRYPTED_DOCUMENT, Boolean.toString(true));
        IItemReader item = context.get(IItemReader.class);
        IItemSearcher searcher = context.get(IItemSearcher.class);
        if (item == null || searcher == null)
            throw new EncryptedDocumentException("Signal attachment file, encrypted on the device");
        if (PhoneParsingConfig.isDecryptedByUfed(item, searcher)) {
            // UFED already decrypted it and the UFDR includes the decrypted file
            // (part1234.mms/part1234.mms.), which SignalParser links instead
            LOGGER.debug("Skipping {}, it was already decrypted by UFED", path);
            metadata.set(SignalFiles.METADATA_DECRYPTION_STATUS, DecryptionStatus.alreadyDecrypted.toString());
            return;
        }

        try (TemporaryResources tmp = new TemporaryResources()) {
            // The rows that name this file, in the first database of the app that has any
            String name = item.getName();
            Attachments attachments = null;
            List<SignalAttachment> rows = null, thumbnailRows = null;
            List<SignalKeys> candidates = SignalKeys.findAll(searcher);
            for (IItemReader db : findDatabases(searcher, item)) {
                Attachments a = attachmentsOf(db, searcher, candidates, tmp);
                if (a == null)
                    continue;
                rows = a.byFile.get(name);
                thumbnailRows = a.byThumbnail.get(name);
                if (rows != null || thumbnailRows != null) {
                    attachments = a;
                    break;
                }
            }
            if (attachments == null)
                throw failed(metadata, DecryptionStatus.notInDatabase,
                        "No decrypted Signal database in the case refers to this attachment file");

            // The extraction whose database key opened the database: its attachment key is
            // the one, and no other is tried
            SignalKeys own = SignalKeys.bySource(candidates, attachments.keyPath);
            List<byte[]> keys = own != null
                    ? (own.getAttachmentKey() != null ? List.of(own.getAttachmentKey()) : List.of())
                    : SignalKeys.attachmentKeys(candidates);
            if (own == null && keys.size() > 1) {
                byte[] verified = verifiedKey(attachments, keys, searcher, item);
                if (verified != null)
                    keys = List.of(verified);
            }
            if (keys.isEmpty())
                throw failed(metadata, DecryptionStatus.keyNotFound,
                        "Signal attachment key not found in the case");

            Decrypted decrypted = rows != null ? decryptMedia(item, rows, keys, own != null, tmp)
                    : decryptThumbnail(item, thumbnailRows, keys, tmp);
            if (decrypted == null)
                throw failed(metadata, DecryptionStatus.failed,
                        "No Signal attachment key found in the case decrypts this file to its content");

            metadata.set(SignalFiles.METADATA_DECRYPTION_STATUS, DecryptionStatus.decrypted.toString());
            String keyPath = keyPath(candidates, decrypted.key);
            if (keyPath != null)
                metadata.set(SignalFiles.METADATA_KEY_PATH, keyPath);
            SignalFiles.extract(decrypted.file, SignalFiles.decryptedMetadata(decrypted.name, item, keyPath), handler,
                    extractor);
        }
    }

    private static class Decrypted {
        final File file;
        final String name;
        final byte[] key;

        Decrypted(File file, String name, byte[] key) {
            this.file = file;
            this.name = name;
            this.key = key;
        }
    }

    /**
     * Media: rows can share a stored file (Signal deduplicates identical media), which is
     * named after the first row. Its content must match the hash Signal stored; with none,
     * the key of the database is taken, or else the only key in the case if the content
     * has a known format. Keys of several extractions with no hash are not guessed.
     */
    private static Decrypted decryptMedia(IItemReader item, List<SignalAttachment> rows, List<byte[]> keys,
            boolean ownKey, TemporaryResources tmp) throws IOException {
        SignalAttachment a = rows.stream().filter(r -> r.getDataRandom() != null).findFirst().orElse(null);
        if (a == null)
            return null;
        boolean hashed = rows.stream().anyMatch(SignalAttachment::hasDataHash);
        if (!hashed && !ownKey && keys.size() > 1) {
            LOGGER.warn("Signal keys of {} extractions found in the case, and {} has no stored hash to tell them apart: it stays encrypted",
                    keys.size(), item.getPath());
            return null;
        }
        for (byte[] key : keys) {
            File plain = tmp.createTemporaryFile();
            byte[] hash;
            try (OutputStream out = Files.newOutputStream(plain.toPath())) {
                hash = decrypt(item, key, a.getDataRandom(), out);
            } catch (IOException e) {
                LOGGER.warn("Could not decrypt Signal attachment {}: {}", item.getPath(), e.getMessage());
                return null;
            }
            boolean matches = hashed ? rows.stream().anyMatch(r -> r.matchesDataHash(hash))
                    : ownKey || SignalFiles.hasKnownFormat(plain);
            if (matches)
                return new Decrypted(plain, decryptedName(rows.get(0)), key);
        }
        LOGGER.warn("Signal attachment {} {} after decryption, not extracting it", item.getPath(),
                hashed ? "does not match the hash stored by Signal" : "decrypts to no known format");
        return null;
    }

    /**
     * The key of the database when keys of several extractions are in the case and none is
     * known to belong to it: the one that decrypts some of its files to the hash Signal
     * stored for them. Probed once per database.
     */
    private static byte[] verifiedKey(Attachments attachments, List<byte[]> keys, IItemSearcher searcher,
            IItemReader part) {
        synchronized (attachments) {
            if (attachments.probed)
                return attachments.verifiedKey;
            attachments.probed = true;
            String parts = SignalFiles.folderOf(part, "/" + SignalFiles.PARTS_DIR);
            int tried = 0;
            for (Map.Entry<String, List<SignalAttachment>> entry : attachments.byFile.entrySet()) {
                List<SignalAttachment> rows = entry.getValue();
                SignalAttachment a = rows.stream().filter(r -> r.getDataRandom() != null).findFirst().orElse(null);
                if (a == null || rows.stream().noneMatch(SignalAttachment::hasDataHash))
                    continue;
                IItemReader file = SignalFiles.findItem(searcher, part, parts + entry.getKey());
                if (file == null)
                    continue;
                for (byte[] key : keys) {
                    try {
                        byte[] hash = decrypt(file, key, a.getDataRandom(), OutputStream.nullOutputStream());
                        if (rows.stream().anyMatch(r -> r.matchesDataHash(hash))) {
                            attachments.verifiedKey = key;
                            return key;
                        }
                    } catch (IOException e) {
                        break;
                    }
                }
                if (++tried == MAX_KEY_PROBES)
                    break;
            }
            return null;
        }
    }

    /** Thumbnails carry no hash: one that decrypts to no known format is a wrong key. */
    private static Decrypted decryptThumbnail(IItemReader item, List<SignalAttachment> rows, List<byte[]> keys,
            TemporaryResources tmp) throws IOException {
        SignalAttachment a = rows.stream().filter(r -> r.getThumbnailRandom() != null).findFirst().orElse(null);
        if (a == null)
            return null;
        for (byte[] key : keys) {
            File plain = tmp.createTemporaryFile();
            try (OutputStream out = Files.newOutputStream(plain.toPath())) {
                decrypt(item, key, a.getThumbnailRandom(), out);
            } catch (IOException e) {
                LOGGER.warn("Could not decrypt Signal thumbnail {}: {}", item.getPath(), e.getMessage());
                return null;
            }
            if (SignalFiles.hasKnownFormat(plain))
                return new Decrypted(plain, thumbnailName(a), key);
        }
        return null;
    }

    /** Decrypts the file into out and returns the SHA-256 of the plain content. */
    private static byte[] decrypt(IItemReader item, byte[] key, byte[] random, OutputStream out) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (InputStream in = new DigestInputStream(
                SignalCrypto.decryptAttachment(item.getBufferedInputStream(), key, random), digest)) {
            IOUtils.copy(in, out);
        }
        return digest.digest();
    }

    /**
     * Name of the decrypted media: the original name of the file, as sent; with none, the
     * stored file with the extension of its type, e.g. part1234.jpg.
     */
    static String decryptedName(SignalAttachment a) {
        if (a.getFileName() != null && !a.getFileName().isBlank()) {
            // Some are paths, as the images of Signal's own stories
            String name = a.getFileName().strip().replace('\\', '/');
            name = name.substring(name.lastIndexOf('/') + 1);
            if (!name.isBlank())
                return name;
        }
        String stored = a.getStoredFileName();
        int dot = stored.lastIndexOf('.');
        return (dot > 0 ? stored.substring(0, dot) : stored) + extensionOf(a.getContentType());
    }

    /** The usual extension of a media type, e.g. ".jpg", or none. */
    static String extensionOf(String contentType) {
        if (contentType == null || contentType.isBlank())
            return "";
        String type = contentType.strip().toLowerCase(Locale.ROOT);
        String extension = registeredExtension(type);
        // Some types Signal records are registered in Tika only by their x- name, as
        // audio/aac of the voice notes, known as audio/x-aac
        int slash = type.indexOf('/');
        if (extension.isEmpty() && slash > 0 && !type.startsWith("x-", slash + 1))
            extension = registeredExtension(type.substring(0, slash + 1) + "x-" + type.substring(slash + 1));
        return extension;
    }

    private static String registeredExtension(String contentType) {
        try {
            return TikaConfig.getDefaultConfig().getMimeRepository().forName(contentType).getExtension();
        } catch (MimeTypeException | RuntimeException e) {
            return "";
        }
    }

    /** Name of the decrypted thumbnail. */
    static String thumbnailName(SignalAttachment a) {
        String stored = a.getStoredThumbnailName();
        int dot = stored.lastIndexOf('.');
        return (dot > 0 ? stored.substring(0, dot) : stored) + THUMBNAIL_SUFFIX;
    }

    private static String keyPath(List<SignalKeys> candidates, byte[] key) {
        for (SignalKeys k : candidates)
            if (k.getAttachmentKey() != null && java.util.Arrays.equals(k.getAttachmentKey(), key))
                return k.getSource();
        return null;
    }

    private static TikaException failed(Metadata metadata, DecryptionStatus status, String message) {
        metadata.set(SignalFiles.METADATA_DECRYPTION_STATUS, status.toString());
        metadata.set(SignalFiles.METADATA_DECRYPTION_ERROR, message);
        // Flagged as an encrypted item by the processing
        return new EncryptedDocumentException(message);
    }

    /**
     * The Signal databases of the app the file belongs to, in its databases folder, the ones
     * not deleted first: the encrypted signal.db SignalCryptoParser decrypted, indexed in an
     * earlier queue (its decrypted sub-item waits for the conversations, in a later one),
     * and plain databases already indexed.
     */
    private static List<IItemReader> findDatabases(IItemSearcher searcher, IItemReader part) {
        List<IItemReader> found = new ArrayList<>();
        String parts = SignalFiles.folderOf(part, "/" + SignalFiles.PARTS_DIR);
        if (parts == null)
            return found;
        String databases = parts.substring(0, parts.length() - SignalFiles.PARTS_DIR.length() - 1)
                + SignalFiles.DATABASES_DIR;
        List<String> folders = new ArrayList<>(List.of(databases));
        if (databases.contains("/data/data/"))
            folders.add(databases.replace("/data/data/", "/data/user/0/"));
        else if (databases.contains("/data/user/0/"))
            folders.add(databases.replace("/data/user/0/", "/data/data/"));
        for (String folder : folders) {
            // By path, and the type checked here: a phrase query on the content type would
            // also match the encrypted database, application/x-signal-db-encrypted
            String query = BasicProps.PATH + ":\"" + searcher.escapeQuery(folder) + "\"";
            for (IItemReader db : searcher.search(query)) {
                MediaType type = db.getMediaType();
                if (db.isDir() || !SignalFiles.normalize(db.getPath()).startsWith(folder))
                    continue;
                if (SignalParser.SIGNAL_DB.equals(type) || SignalParser.SIGNAL_DB_F.equals(type)
                        || (SignalCryptoParser.SIGNAL_DB_ENCRYPTED.equals(type) && db.getMetadata() != null
                                && DecryptionStatus.decrypted.toString()
                                        .equals(db.getMetadata().get(SignalFiles.METADATA_DECRYPTION_STATUS))))
                    found.add(db);
            }
        }
        found.sort(Comparator.comparing(IItemReader::isDeleted));
        return found;
    }

    /**
     * The attachment rows of a database, read once for all the files of app_parts. An
     * encrypted one is decrypted again, with the key that opened it and its write-ahead log.
     */
    private static Attachments attachmentsOf(IItemReader db, IItemSearcher searcher, List<SignalKeys> candidates,
            TemporaryResources tmp) {
        String cacheKey = db.getId() + "|" + db.getPath() + "|" + db.getHash();
        CompletableFuture<Attachments> future;
        boolean reader = false;
        synchronized (CACHE) {
            future = CACHE.get(cacheKey);
            if (future == null) {
                future = new CompletableFuture<>();
                CACHE.put(cacheKey, future);
                reader = true;
            }
        }
        if (reader) {
            Attachments attachments = null;
            boolean read = false;
            try {
                attachments = readAttachments(db, searcher, candidates, tmp);
                read = true;
            } catch (IOException | SQLException e) {
                LOGGER.warn("Could not read the attachments of the Signal database {}: {}", db.getPath(), e.getMessage());
            } finally {
                // A failure may be transient: the next file of the database reads it again
                if (!read)
                    CACHE.remove(cacheKey, future);
                future.complete(attachments);
            }
        }
        return future.join();
    }

    /** Reads the attachment rows, or null when the database cannot be decrypted or is not Signal's. */
    private static Attachments readAttachments(IItemReader db, IItemSearcher searcher, List<SignalKeys> candidates,
            TemporaryResources tmp) throws IOException, SQLException {
        Metadata dbMetadata = db.getMetadata();
        String keyPath = dbMetadata != null ? dbMetadata.get(SignalFiles.METADATA_KEY_PATH) : null;
        File file = SignalFiles.copyToTemp(db, tmp);
        if (SignalCryptoParser.SIGNAL_DB_ENCRYPTED.equals(db.getMediaType())) {
            SignalKeys keys = SignalKeys.bySource(candidates, keyPath);
            IItemReader walItem = SignalFiles.findItemInAppFolder(searcher, db, SignalFiles.normalize(db.getPath()) + "-wal");
            File wal = walItem != null ? SignalFiles.copyToTemp(walItem, tmp) : null;
            File plain = tmp.createTemporaryFile();
            SignalCrypto.Result[] opened = new SignalCrypto.Result[1];
            boolean decrypted = keys != null && SignalCryptoParser.decrypt(file, wal, List.of(keys), plain, opened) != null;
            Files.deleteIfExists(file.toPath());
            if (!decrypted) {
                LOGGER.warn("Could not decrypt the Signal database {} again", db.getPath());
                return null;
            }
            file = plain;
        }
        Attachments attachments = null;
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath())) {
            SignalExtractor signal = new SignalExtractor(connection, db.getPath());
            if (signal.isValidSignalDatabase()) {
                attachments = new Attachments();
                for (SignalAttachment a : signal.extractAttachments()) {
                    if (a.getStoredFileName() != null)
                        attachments.byFile.computeIfAbsent(a.getStoredFileName(), k -> new ArrayList<>()).add(a);
                    if (a.getStoredThumbnailName() != null)
                        attachments.byThumbnail.computeIfAbsent(a.getStoredThumbnailName(), k -> new ArrayList<>())
                                .add(a);
                }
                attachments.keyPath = keyPath;
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
        return attachments;
    }

    /** Forgets the databases read, for tests that reuse paths and ids. */
    static void clearCache() {
        CACHE.clear();
    }

    /**
     * A file of Signal's Glide image cache: decrypted with the attachment key of the case
     * whose encrypted check value matches (EncryptedCoder), and extracted as a sub-item.
     */
    private static void parseImageCache(InputStream stream, ContentHandler handler, Metadata metadata,
            ParseContext context, EmbeddedDocumentExtractor extractor) throws IOException, SAXException, TikaException {
        byte[] data = stream.readAllBytes();
        metadata.set(StandardParser.ENCRYPTED_DOCUMENT, Boolean.toString(true));
        IItemReader item = context.get(IItemReader.class);
        List<SignalKeys> candidates = SignalKeys.findAll(context.get(IItemSearcher.class));
        List<byte[]> keys = SignalKeys.attachmentKeys(candidates);
        for (byte[] key : keys) {
            byte[] plain = SignalCrypto.decryptImageCache(data, key);
            if (plain != null) {
                String keyPath = keyPath(candidates, key);
                metadata.set(SignalFiles.METADATA_DECRYPTION_STATUS, DecryptionStatus.decrypted.toString());
                if (keyPath != null)
                    metadata.set(SignalFiles.METADATA_KEY_PATH, keyPath);
                String name = metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
                SignalFiles.extract(plain,
                        SignalFiles.decryptedMetadata((name != null ? name : "image_cache") + DECRYPTED_SUFFIX, item, keyPath),
                        handler, extractor);
                return;
            }
        }
        throw failed(metadata, keys.isEmpty() ? DecryptionStatus.keyNotFound : DecryptionStatus.failed,
                keys.isEmpty() ? "Signal image cache file, encrypted; the Signal attachment key was not found in the case"
                        : "No Signal attachment key found in the case decrypts this image cache file");
    }
}
