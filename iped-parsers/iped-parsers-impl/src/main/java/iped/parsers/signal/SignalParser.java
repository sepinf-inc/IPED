package iped.parsers.signal;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.JSoupParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.data.IItemReader;
import iped.parsers.sqlite.SQLite3DBParser;
import iped.parsers.sqlite.SQLite3Parser;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.ConversationConstants;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.PhoneParsingConfig;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;

/**
 * Parser for Signal Messenger Android databases (signal.db).
 *
 * Extracts individual and group conversations with messages, calls and attachments
 * from a plain database: Signal keeps it encrypted with SQLCipher, and
 * {@link SignalCryptoParser} decrypts it into a sub-item first, unless the extraction tool
 * already did. The attachment files of app_parts, encrypted too, are decrypted by
 * {@link SignalAttachmentCryptoParser} into sub-items of their own.
 *
 * Inside the processing the database is parsed twice, as the WhatsApp and Threema
 * parsers do: the first pass, once the database is indexed, lets the files of app_parts be
 * decrypted with its attachment rows; the second, in a later queue, builds the
 * conversations, linking the decrypted files from the messages.
 */
@TikaComponent(name = "iped-signal-parser", spi = false)
public class SignalParser extends SQLite3DBParser {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(SignalParser.class);

    // Service name used in USER_ACCOUNT_TYPE, as TelegramParser and ThreemaParser do:
    // it becomes the service of the account nodes in link analysis. Note this keeps
    // Signal accounts on their own nodes instead of merging them into phone nodes,
    // which is what WhatsAppParser opts into (see GraphTask.getAccountNodeValues).
    public static final String SIGNAL = "Signal";
    // The app's package, the name of its data folder
    public static final String SIGNAL_PACKAGE = SignalFiles.SIGNAL_PACKAGE;

    // A plain database, detected by its tables
    public static final MediaType SIGNAL_DB      = MediaType.application("x-signal-db");
    // The database once the files of app_parts could be decrypted with it
    public static final MediaType SIGNAL_DB_F    = MediaType.application("x-signal-db-f");
    public static final MediaType SIGNAL_CHAT    = MediaType.application("x-signal-chat");
    public static final MediaType SIGNAL_MESSAGE = MediaType.parse("message/x-signal-message");
    public static final MediaType SIGNAL_ATTACHMENT = MediaType.parse("message/x-signal-attachment");
    // A call: a message item of its own type, as WhatsApp and Telegram calls are
    public static final MediaType SIGNAL_CALL = MediaType.parse("call/x-signal-call");
    public static final MediaType SIGNAL_CONTACT = MediaType.parse("contact/x-signal-contact");
    public static final MediaType SIGNAL_ACCOUNT = MediaType.application("x-signal-account");

    private static final Set<MediaType> SUPPORTED_TYPES = MediaType.set(SIGNAL_DB, SIGNAL_DB_F, SIGNAL_MESSAGE,
            SIGNAL_ATTACHMENT, SIGNAL_CALL);

    private static final String KEY_VALUE_DB = SignalFiles.KEY_VALUE_DB;
    // Name prefix of the decrypted profile pictures extracted from app_avatars
    private static final String AVATAR_PREFIX = "avatar_";
    private static final int FILE_SEARCH_BATCH_SIZE = 200;

    // ReportGenerator uses ThreadLocal formatters; singleton is safe
    private static final ReportGenerator REPORT_GEN = new ReportGenerator();

    private final SQLite3Parser sqliteParser = new SQLite3Parser();

    private boolean extractMessages = true;
    private int minChatSplitSize = 6000000;

    public void setExtractMessages(boolean extractMessages) {
        this.extractMessages = extractMessages;
    }

    public void setMinChatSplitSize(int minChatSplitSize) {
        this.minChatSplitSize = minChatSplitSize;
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        // With phoneParsersToUse = external, what came from a UFDR is left to the external
        // (UFED) decoding, as the WhatsApp and Telegram parsers do
        if (PhoneParsingConfig.isExternalPhoneParsersOnly()
                && PhoneParsingConfig.isFromUfdrDatasourceReader(context.get(IItemReader.class)))
            return;

        String contentType = metadata.get(StandardParser.INDEXER_CONTENT_TYPE);
        if (SIGNAL_MESSAGE.toString().equals(contentType) || SIGNAL_ATTACHMENT.toString().equals(contentType)
                || SIGNAL_CALL.toString().equals(contentType)) {
            // A message item: its content is the HTML view with the message in JSON
            new JSoupParser().parse(stream, handler, metadata, context);
            return;
        }

        if (!EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context).shouldParseEmbedded(metadata, context)) {
            // No conversations to create, as for the HTML preview of the database: its
            // tables, as the WhatsApp databases show them
            sqliteParser.parse(stream, handler, metadata, context);
            return;
        }

        IItemSearcher searcher = context.get(IItemSearcher.class);
        IItemReader dbItem = context.get(IItemReader.class);
        boolean firstPass = !SIGNAL_DB_F.toString().equals(contentType);
        // Outside the processing there is no case to find the attachment files in: the
        // conversations are built at once, with attachments listed but not extracted
        boolean twoPasses = dbItem != null && searcher != null;

        try (TemporaryResources tmp = new TemporaryResources()) {
            TikaInputStream tis = stream;

            ItemInfo itemInfo = context.get(ItemInfo.class);
            String itemPath = itemInfo != null ? itemInfo.getPath() : "";

            if (isCopyOfDecryptedOriginal(searcher, dbItem)) {
                // The encrypted original was decrypted by SignalCryptoParser, with its
                // write-ahead log: reading this copy too would duplicate the conversations
                LOGGER.info("Skipping {}, a copy decrypted by UFED of a database decrypted with a key of the case",
                        itemPath);
                return;
            }

            Connection connection;
            try {
                connection = getConnection(tis, metadata, context);
            } catch (IOException e) {
                LOGGER.warn("Could not open {} as a SQLite database: {}", itemPath, e.getMessage());
                return;
            }

            List<SignalKeys> candidates = SignalKeys.findAll(searcher);
            // The extraction whose database key decrypted this database, when IPED did
            Metadata dbMetadata = dbItem != null ? dbItem.getMetadata() : null;
            SignalKeys own = SignalKeys.bySource(candidates,
                    dbMetadata != null ? dbMetadata.get(SignalFiles.METADATA_KEY_PATH) : null);

            boolean unsupported;
            try {
                SignalExtractor signalExtractor = new SignalExtractor(connection, itemPath);
                // Recipient ids repeat across devices: those of unidentified contacts are
                // qualified by the database, the start of its hash
                String hash = dbItem != null ? dbItem.getHash() : null;
                if (hash != null && hash.length() >= 8)
                    signalExtractor.setDatabaseTag(hash.substring(0, 8).toLowerCase(Locale.ROOT));
                unsupported = !signalExtractor.isValidSignalDatabase();
                if (unsupported) {
                    // A decrypted file is not something the generic parser could read
                    if (!signalExtractor.isReadableDatabase()) {
                        LOGGER.warn("DB at {} is not a supported Signal database, skipping it", itemPath);
                        unsupported = false;
                    }
                } else if (firstPass && twoPasses) {
                    // The database is indexed now: the files of app_parts are decrypted with
                    // its attachment rows, and the conversations come in a later queue, once
                    // those files are indexed and can be linked
                    List<byte[]> keys = own != null
                            ? (own.getAttachmentKey() != null ? List.of(own.getAttachmentKey()) : List.of())
                            : SignalKeys.attachmentKeys(candidates);
                    extractAvatars(searcher, dbItem, keys, handler, context, itemPath);
                    metadata.set(StandardParser.INDEXER_CONTENT_TYPE, SIGNAL_DB_F.toString());
                    return;
                } else {
                    // The owner's account, from the key-value store next to the database
                    SignalAccount account = readAccount(searcher, dbItem, tmp, itemPath);
                    signalExtractor.setAccount(account);
                    List<SignalAttachment> attachments = signalExtractor.extractAttachments();
                    findAttachmentFiles(attachments, searcher, dbItem);
                    // Left encrypted although a key was found: it could not decrypt them
                    boolean keyFound = own != null ? own.getAttachmentKey() != null
                            : !SignalKeys.attachmentKeys(candidates).isEmpty();
                    linkDecryptedAttachments(attachments, keyFound, searcher);
                    loadAvatars(signalExtractor.getRecipients(), searcher, dbItem);

                    List<SignalChat> chats = signalExtractor.extractChats();
                    SignalContact selfContact = signalExtractor.findSelfContact();
                    markOwnMessagesAsOutgoing(chats, selfContact);
                    if (selfContact == null)
                        LOGGER.warn("Could not identify the device owner in {}: outgoing messages will have no sender",
                                itemPath);
                    createReports(chats, selfContact, handler, context);
                    createAccount(account, selfContact, handler, context);
                    createContacts(signalExtractor.getRecipients(), selfContact, handler, context);
                }
            } finally {
                // Closed before any fallback: the generic parser opens the same temporary
                // file and would rewrite and delete its -wal/-shm under this connection
                try { connection.close(); } catch (SQLException e) { /* ignore */ }
            }

            if (unsupported) {
                // An older Signal database or an unrelated file: the generic SQLite parser
                // still gives the examiner a table preview. A failure here is not a Signal
                // parsing error, so it is logged instead of thrown.
                LOGGER.debug("DB at {} is not a supported Signal database, parsing it as plain SQLite", itemPath);
                try {
                    sqliteParser.parse(tis, handler, metadata, context);
                } catch (SAXException e) {
                    throw e;
                } catch (Exception e) {
                    LOGGER.warn("Could not parse {} as a plain SQLite database: {}", itemPath, e.getMessage());
                }
            }

        } catch (SAXException e) {
            // SAXException (WriteLimitReachedException among them) stops Tika's pipeline
            throw e;
        } catch (Exception e) {
            LOGGER.warn("Error parsing Signal database", e);
            throw new TikaException("SignalParser error", e);
        }
    }

    /**
     * Whether the database is the copy UFED decrypted into the UFDR, kept in a folder with
     * the path of the encrypted original (signal.db/signal.db.decrypted), and the original
     * was decrypted by SignalCryptoParser too, in an earlier queue.
     */
    private static boolean isCopyOfDecryptedOriginal(IItemSearcher searcher, IItemReader dbItem) {
        if (searcher == null || dbItem == null || dbItem.getName() == null
                || !dbItem.getName().toLowerCase().endsWith(SignalFiles.DECRYPTED_SUFFIX))
            return false;
        String path = SignalFiles.normalize(dbItem.getPath());
        int folder = path.lastIndexOf('/');
        IItemReader original = folder > 0 ? SignalFiles.findItem(searcher, dbItem, path.substring(0, folder)) : null;
        Metadata metadata = original != null ? original.getMetadata() : null;
        return metadata != null && SignalFiles.DecryptionStatus.decrypted.toString()
                .equals(metadata.get(SignalFiles.METADATA_DECRYPTION_STATUS));
    }

    /**
     * Looks up the stored file of each attachment under app_parts, next to the databases
     * folder the database is in. Files found are marked ENCRYPTED until decrypted.
     */
    private static void findAttachmentFiles(List<SignalAttachment> attachments, IItemSearcher searcher,
            IItemReader dbItem) {
        if (searcher == null || dbItem == null || attachments.isEmpty())
            return;
        List<String> partsDirs = appFolders(dbItem, SignalFiles.PARTS_DIR);
        if (partsDirs.isEmpty())
            return;

        Set<String> names = new LinkedHashSet<>();
        for (SignalAttachment a : attachments) {
            if (a.getStoredFileName() != null)
                names.add(a.getStoredFileName());
            if (a.getStoredThumbnailName() != null)
                names.add(a.getStoredThumbnailName());
        }
        Map<String, List<IItemReader>> files = findInFolders(searcher, partsDirs, names);

        for (SignalAttachment a : attachments) {
            IItemReader file = a.getStoredFileName() != null ? best(files.get(lower(a.getStoredFileName()))) : null;
            if (file != null) {
                a.setItem(file);
                a.setState(SignalAttachment.State.ENCRYPTED);
            } else if (a.getStoredFileName() != null) {
                a.setState(SignalAttachment.State.MISSING);
            }
            // Thumbnails, a smaller copy some versions keep apart from the media
            if (a.getStoredThumbnailName() != null)
                a.setThumbnailItem(best(files.get(lower(a.getStoredThumbnailName()))));
        }
    }

    /**
     * A folder of the app's data folder, next to the databases folder the database is in,
     * under each name the extraction may list the data folder by (/data/data/ and
     * /data/user/0/).
     */
    private static List<String> appFolders(IItemReader dbItem, String folder) {
        String databases = SignalFiles.folderOf(dbItem, SignalFiles.DATABASES_DIR);
        if (databases == null)
            return Collections.emptyList();
        String appDir = databases.substring(0, databases.length() - SignalFiles.DATABASES_DIR.length() + 1);
        return SignalFiles.appFolderAliases(appDir + folder);
    }

    /** The files with the given names in any of the folders, by lower-case name. */
    private static Map<String, List<IItemReader>> findInFolders(IItemSearcher searcher, List<String> folders,
            java.util.Collection<String> names) {
        List<String> paths = new ArrayList<>();
        for (String folder : folders)
            for (String name : names)
                paths.add(folder + name);
        Map<String, List<IItemReader>> found = new HashMap<>();
        for (int i = 0; i < paths.size(); i += FILE_SEARCH_BATCH_SIZE) {
            StringBuilder query = new StringBuilder();
            for (String path : paths.subList(i, Math.min(paths.size(), i + FILE_SEARCH_BATCH_SIZE)))
                query.append(BasicProps.PATH).append(":\"").append(searcher.escapeQuery(path)).append("\" ");
            for (IItemReader item : searcher.search(query.toString())) {
                String name = item.isDir() ? null : SignalFiles.relativePath(folders, item);
                if (name != null && name.indexOf('/') < 0)
                    found.computeIfAbsent(name, k -> new ArrayList<>()).add(item);
            }
        }
        return found;
    }

    /** One of the copies of a file: a deleted one only when nothing better was found. */
    private static IItemReader best(List<IItemReader> copies) {
        IItemReader best = null;
        if (copies != null)
            for (IItemReader item : copies)
                if (best == null || (best.isDeleted() && !item.isDeleted()))
                    best = item;
        return best;
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    /**
     * Points each attachment, and its thumbnail, at the sub-item its encrypted file was
     * decrypted into. Those left encrypted although a key was found could not be decrypted
     * with it.
     */
    private static void linkDecryptedAttachments(List<SignalAttachment> attachments, boolean keyFound,
            IItemSearcher searcher) {
        if (searcher == null || attachments.isEmpty())
            return;
        Set<Integer> files = new LinkedHashSet<>();
        for (SignalAttachment a : attachments) {
            if (a.getItem() != null)
                files.add(a.getItem().getId());
            if (a.getThumbnailItem() != null)
                files.add(a.getThumbnailItem().getId());
        }
        Map<Integer, IItemReader> decrypted = new HashMap<>();
        List<Integer> ids = new ArrayList<>(files);
        for (int i = 0; i < ids.size(); i += FILE_SEARCH_BATCH_SIZE) {
            StringBuilder query = new StringBuilder();
            for (Integer id : ids.subList(i, Math.min(ids.size(), i + FILE_SEARCH_BATCH_SIZE)))
                query.append(query.length() == 0 ? "" : " OR ").append(BasicProps.PARENTID).append(":").append(id);
            for (IItemReader child : searcher.search(query.toString())) {
                Metadata meta = child.getMetadata();
                boolean flagged = meta != null
                        && Boolean.parseBoolean(meta.get(SignalFiles.METADATA_IS_DECRYPTED));
                // The decrypted copy, flagged as such, when the file has other children
                if (child.getParentId() != null && (flagged || !decrypted.containsKey(child.getParentId())))
                    decrypted.put(child.getParentId(), child);
            }
        }
        // Files the extraction tool decrypted: UFED keeps the copy in a folder with the path
        // of the encrypted file (part1234.mms/part1234.mms.)
        Map<Integer, IItemReader> encrypted = new HashMap<>();
        for (SignalAttachment a : attachments) {
            for (IItemReader file : new IItemReader[] { a.getItem(), a.getThumbnailItem() })
                if (file != null && !decrypted.containsKey(file.getId()))
                    encrypted.put(file.getId(), file);
        }
        decrypted.putAll(findDecryptedByUfed(encrypted.values(), searcher));

        for (SignalAttachment a : attachments) {
            IItemReader child = a.getItem() != null ? decrypted.get(a.getItem().getId()) : null;
            if (child != null) {
                a.setItem(child);
                a.setState(SignalAttachment.State.DECRYPTED);
            } else if (keyFound && a.getState() == SignalAttachment.State.ENCRYPTED) {
                a.setState(SignalAttachment.State.NOT_DECRYPTED);
            }
            // Only the decrypted thumbnail is linked: the encrypted file shows nothing
            IItemReader thumbnail = a.getThumbnailItem();
            a.setThumbnailItem(thumbnail != null ? decrypted.get(thumbnail.getId()) : null);
        }
    }

    /**
     * The copies the extraction tool decrypted of the given files, by file id. UFED keeps
     * each one in a folder with the path of the encrypted file, which the UFDR reader lists
     * as a folder next to it; its decrypted copy, named after it, is preferred to any other
     * file there.
     */
    private static Map<Integer, IItemReader> findDecryptedByUfed(java.util.Collection<IItemReader> files,
            IItemSearcher searcher) {
        Map<Integer, IItemReader> copies = new HashMap<>();
        Map<String, IItemReader> byFolder = new HashMap<>();
        for (IItemReader file : files)
            if (PhoneParsingConfig.isFromUfdrDatasourceReader(file))
                byFolder.put(SignalFiles.normalize(file.getPath()) + "/", file);
        List<String> folders = new ArrayList<>(byFolder.keySet());
        for (int i = 0; i < folders.size(); i += FILE_SEARCH_BATCH_SIZE) {
            StringBuilder query = new StringBuilder();
            for (String folder : folders.subList(i, Math.min(folders.size(), i + FILE_SEARCH_BATCH_SIZE)))
                query.append(query.length() == 0 ? "" : " OR ").append(BasicProps.PATH).append(":\"")
                        .append(searcher.escapeQuery(folder)).append("\"");
            for (IItemReader item : searcher.search(query.toString())) {
                String path = SignalFiles.normalize(item.getPath());
                int slash = path.lastIndexOf('/');
                IItemReader file = slash < 0 ? null : byFolder.get(path.substring(0, slash + 1));
                if (file == null || item.isDir() || (item.getLength() != null && item.getLength() == 0))
                    continue;
                boolean named = item.getName() != null && item.getName().startsWith(file.getName());
                IItemReader previous = copies.get(file.getId());
                if (previous == null || (named && !previous.getName().startsWith(file.getName())))
                    copies.put(file.getId(), item);
            }
        }
        return copies;
    }

    /** The profile pictures of app_avatars, next to the databases folder. */
    private static List<IItemReader> findAvatarFiles(IItemSearcher searcher, IItemReader dbItem) {
        List<IItemReader> files = new ArrayList<>();
        if (searcher == null || dbItem == null)
            return files;
        List<String> avatarsDirs = appFolders(dbItem, SignalFiles.AVATARS_DIR);
        StringBuilder query = new StringBuilder();
        for (String dir : avatarsDirs)
            query.append(BasicProps.PATH).append(":\"").append(searcher.escapeQuery(dir)).append("\" ");
        if (query.length() == 0)
            return files;
        for (IItemReader item : searcher.search(query.toString())) {
            String name = item.isDir() ? null : SignalFiles.relativePath(avatarsDirs, item);
            // Files named after the recipient id, "<id>" or "<id>-sync"
            if (name != null && name.indexOf('/') < 0 && SignalFiles.recipientId(item.getName()) != null)
                files.add(item);
        }
        return files;
    }

    /**
     * Decrypts the profile and group pictures of app_avatars (AvatarHelper) into sub-items
     * named after their recipient. They carry no hash: one that decrypts to no known image
     * is taken for a wrong key, and the next key in the case is tried.
     */
    private static void extractAvatars(IItemSearcher searcher, IItemReader dbItem, List<byte[]> keys,
            ContentHandler handler, ParseContext context, String itemPath)
            throws SAXException, IOException {
        if (keys.isEmpty())
            return;
        for (IItemReader item : findAvatarFiles(searcher, dbItem)) {
            // UFED already decrypted it: its copy is loaded in the second pass
            if (PhoneParsingConfig.isDecryptedByUfed(item, searcher))
                continue;
            byte[] encrypted;
            try (InputStream in = item.getBufferedInputStream()) {
                encrypted = in.readAllBytes();
            } catch (IOException e) {
                LOGGER.warn("Could not read Signal avatar {} of {}: {}", item.getName(), itemPath, e.getMessage());
                continue;
            }
            for (byte[] key : keys) {
                byte[] plain = SignalCrypto.decryptInline(encrypted, key);
                if (plain != null && SignalFiles.hasKnownFormat(plain)) {
                    SignalFiles.extract(plain, SignalFiles.decryptedMetadata(AVATAR_PREFIX + item.getName(), item, null),
                            handler, context);
                    break;
                }
            }
        }
    }

    /** Sets the decrypted pictures the first pass extracted on their recipients. */
    private static void loadAvatars(Map<Long, SignalContact> recipients, IItemSearcher searcher, IItemReader dbItem) {
        if (searcher == null || dbItem == null)
            return;
        // Pictures the extraction tool decrypted, kept next to the encrypted ones
        List<IItemReader> avatarFiles = findAvatarFiles(searcher, dbItem);
        Map<Integer, IItemReader> copies = findDecryptedByUfed(avatarFiles, searcher);
        for (IItemReader file : avatarFiles) {
            IItemReader copy = copies.get(file.getId());
            SignalContact contact = copy == null ? null : recipients.get(SignalFiles.recipientId(file.getName()));
            boolean sync = file.getName().endsWith("-sync");
            if (contact == null || (sync && contact.getAvatar() != null))
                continue;
            try (InputStream in = copy.getBufferedInputStream()) {
                contact.setAvatar(in.readAllBytes());
            } catch (IOException e) {
                LOGGER.warn("Could not read Signal avatar {}: {}", copy.getPath(), e.getMessage());
            }
        }
        for (IItemReader child : searcher.search(BasicProps.PARENTID + ":" + dbItem.getId())) {
            String name = child.getName();
            Long id = name != null && name.startsWith(AVATAR_PREFIX)
                    ? SignalFiles.recipientId(name.substring(AVATAR_PREFIX.length()))
                    : null;
            if (id == null)
                continue;
            boolean sync = name.endsWith("-sync");
            SignalContact contact = recipients.get(id);
            // The profile picture is preferred to the one synced from the address book
            if (contact == null || (sync && contact.getAvatar() != null))
                continue;
            try (InputStream in = child.getBufferedInputStream()) {
                contact.setAvatar(in.readAllBytes());
            } catch (IOException e) {
                LOGGER.warn("Could not read Signal avatar {}: {}", name, e.getMessage());
            }
        }
    }

    /**
     * Reads the owner's account from signal-key-value.db, in the databases folder. Signal
     * encrypts it with the key of signal.db: what is read is its decrypted copy, the one
     * {@link SignalCryptoParser} extracted as a sub-item or the one the extraction tool made
     * (Physical Analyzer keeps it as signal-key-value.db/signal-key-value.db.decrypted).
     */
    private SignalAccount readAccount(IItemSearcher searcher, IItemReader dbItem, TemporaryResources tmp,
            String itemPath) {
        String folder = SignalFiles.folderOf(dbItem, SignalFiles.DATABASES_DIR);
        if (folder == null)
            return null;
        String[] copies = { folder + KEY_VALUE_DB + ">>" + KEY_VALUE_DB,
                folder + KEY_VALUE_DB + "/" + KEY_VALUE_DB + SignalFiles.DECRYPTED_SUFFIX, folder + KEY_VALUE_DB };
        for (String path : copies) {
            IItemReader item = SignalFiles.findItemInAppFolder(searcher, dbItem, path);
            if (item == null)
                continue;
            try {
                File store = SignalFiles.copyToTemp(item, tmp);
                // A copy may miss the data, still in the write-ahead log the tool did not apply
                SignalAccount account = SignalFiles.isPlainSqlite(store) ? readAccount(store, itemPath) : null;
                if (account != null)
                    return account;
            } catch (IOException | SQLException e) {
                LOGGER.warn("Could not read the Signal key-value store {}: {}", item.getPath(), e.getMessage());
            }
        }
        return null;
    }

    private static SignalAccount readAccount(File store, String itemPath) throws SQLException {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + store.getAbsolutePath())) {
            SignalAccount account = SignalAccount.read(connection, itemPath);
            return account != null && account.isIdentified() ? account : null;
        }
    }

    /** The account of the device owner, as an item of its own. */
    private void createAccount(SignalAccount account, SignalContact self, ContentHandler handler,
            ParseContext context) throws SAXException, IOException {
        if (account == null)
            return;
        String phone = account.getE164() != null ? account.getE164() : self != null ? self.getPhone() : null;
        String name = self != null ? self.getFullId() : phone != null ? phone : account.getAci();
        Metadata meta = new Metadata();
        meta.set(TikaCoreProperties.TITLE, "Signal Account - " + name);
        meta.set(StandardParser.INDEXER_CONTENT_TYPE, SIGNAL_ACCOUNT.toString());
        meta.set(ExtraProperties.USER_NAME, self != null ? self.getDisplayName() : null);
        meta.set(ExtraProperties.USER_PHONE, phone);
        meta.set(ExtraProperties.USER_ACCOUNT, account.getAci());
        meta.set(ExtraProperties.USER_ACCOUNT_TYPE, SIGNAL);
        meta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
        if (self != null && self.getAvatar() != null)
            meta.set(ExtraProperties.THUMBNAIL_BASE64, Base64.getEncoder().encodeToString(self.getAvatar()));
        SignalFiles.extract(REPORT_GEN.generateAccountHtml(account, self, name), meta, handler, context);
    }

    /** One item per person in the recipient table, the owner aside. */
    private void createContacts(Map<Long, SignalContact> recipients, SignalContact self, ContentHandler handler,
            ParseContext context) throws SAXException, IOException {
        List<SignalContact> contacts = new ArrayList<>(recipients.values());
        contacts.sort(java.util.Comparator.comparingLong(SignalContact::getId));
        for (SignalContact c : contacts) {
            if (!c.isIndividual() || !c.hasAccountId() || (self != null && c.getId() == self.getId()))
                continue;
            Metadata meta = new Metadata();
            meta.set(TikaCoreProperties.TITLE, "Signal Contact - " + c.getFullId());
            meta.set(StandardParser.INDEXER_CONTENT_TYPE, SIGNAL_CONTACT.toString());
            meta.set(ExtraProperties.USER_NAME, c.getDisplayName());
            meta.set(ExtraProperties.USER_PHONE, c.getPhone());
            meta.set(ExtraProperties.USER_ACCOUNT, c.getAci() != null ? c.getAci() : c.getUsername());
            meta.set(ExtraProperties.USER_ACCOUNT_TYPE, SIGNAL);
            if (c.getAbout() != null || c.getNote() != null)
                meta.set(ExtraProperties.USER_NOTES, String.join(" ",
                        java.util.Arrays.asList(c.getAbout(), c.getNote()).stream()
                                .filter(java.util.Objects::nonNull).toArray(String[]::new)));
            meta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
            if (c.getAvatar() != null)
                meta.set(ExtraProperties.THUMBNAIL_BASE64, Base64.getEncoder().encodeToString(c.getAvatar()));
            SignalFiles.extract(REPORT_GEN.generateContactHtml(c), meta, handler, context);
        }
    }

    /**
     * Base types carry no direction for some rows, group calls among them, so a message
     * whose sender is the device owner is marked as outgoing here, where the owner is known.
     */
    private static void markOwnMessagesAsOutgoing(List<SignalChat> chats, SignalContact selfContact) {
        if (selfContact == null)
            return;
        for (SignalChat chat : chats) {
            for (SignalMessage m : chat.getMessages()) {
                // Only where the base type carries no direction: the owner is found by a
                // heuristic, and an incoming row already knows it is incoming
                if (m.getMessageType() != SignalMessage.MessageType.INCOMING
                        && m.getSender() != null && m.getSender().getId() == selfContact.getId())
                    m.setFromMe(true);
                // Rows of the call table name no sender: the owner made what is outgoing
                if (m.isFromMe() && m.getSender() == null)
                    m.setSender(selfContact);
            }
        }
    }

    private void createReports(List<SignalChat> chats, SignalContact selfContact,
            ContentHandler handler, ParseContext context) throws SAXException, IOException {

        // Virtual ids of the sub-items: conversations, messages and attachments draw from
        // the same sequence, so that a message can be the parent of its attachments
        int[] nextVirtualId = { 0 };
        for (SignalChat chat : chats) {
            String chatTitle = chat.getTitle();
            List<SignalMessage> allMessages = chat.getMessages();
            // Of the whole conversation, as the other parsers count: system events aside
            int messagesCount = (int) allMessages.stream()
                    .filter(m -> m.getMessageType() != SignalMessage.MessageType.SYSTEM).count();

            int firstMessage = 0;
            int fragmentNum = 0;
            // The fragment each message was written to, for the replies that quote it
            Map<String, Integer> fragmentOfMessage = new HashMap<>();
            boolean hasMore;

            // A long conversation becomes several items, as the WhatsApp, Telegram and
            // Threema parsers do, instead of one huge preview held whole in memory
            do {
                int chatVirtualId = nextVirtualId[0]++;
                ReportGenerator.Fragment fragment = REPORT_GEN.generateChatFragment(chat, firstMessage,
                        minChatSplitSize, fragmentNum, fragmentOfMessage);
                List<SignalMessage> fragmentMessages =
                        allMessages.subList(firstMessage, fragment.getNextMessage());
                hasMore = fragment.getNextMessage() < allMessages.size();

                String fragmentTitle = (fragmentNum > 0 || hasMore)
                        ? chatTitle + "_" + fragmentNum
                        : chatTitle;

                // Count only indexable (non-system) messages for HASCHILD
                long indexableCount = fragmentMessages.stream()
                        .filter(m -> m.getMessageType() != SignalMessage.MessageType.SYSTEM)
                        .count();

                Metadata chatMeta = new Metadata();
                chatMeta.set(TikaCoreProperties.TITLE, fragmentTitle);
                chatMeta.set(StandardParser.INDEXER_CONTENT_TYPE, SIGNAL_CHAT.toString());
                chatMeta.set(ExtraProperties.ITEM_VIRTUAL_ID, Integer.toString(chatVirtualId));
                chatMeta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                addConversationFields(chatMeta, chat, selfContact, messagesCount);

                // Period covered by this fragment, so split conversations are readable
                // on the timeline without opening each one
                Date firstDate = messageDate(fragmentMessages, true);
                Date lastDate = messageDate(fragmentMessages, false);
                if (firstDate != null)
                    chatMeta.set(TikaCoreProperties.CREATED, firstDate);
                if (lastDate != null)
                    chatMeta.set(TikaCoreProperties.MODIFIED, lastDate);

                if (extractMessages && indexableCount > 0)
                    chatMeta.set(BasicProps.HASCHILD, Boolean.TRUE.toString());

                storeLinkedItems(fragmentMessages, chatMeta);

                if (SignalFiles.extract(fragment.getHtml(), chatMeta, handler, context)) {
                    if (extractMessages) {
                        extractMessages(fragmentTitle, chat, fragmentMessages, selfContact,
                                chatVirtualId, nextVirtualId, handler, context);
                    }
                }

                firstMessage = fragment.getNextMessage();
                fragmentNum++;
            } while (hasMore);
        }
    }

    private void extractMessages(String chatTitle, SignalChat chat, List<SignalMessage> messages,
            SignalContact selfContact, int parentVirtualId, int[] nextVirtualId, ContentHandler handler,
            ParseContext context) throws SAXException, IOException {

        int msgCount = 0;
        for (SignalMessage m : messages) {
            // System messages are rendered only in the HTML report; not indexed individually
            if (m.getMessageType() == SignalMessage.MessageType.SYSTEM)
                continue;

            Metadata msgMeta = new Metadata();
            String msgTitle = chatTitle + "_message_" + msgCount++;
            msgMeta.set(TikaCoreProperties.TITLE, msgTitle);
            msgMeta.set(StandardParser.INDEXER_CONTENT_TYPE, (isCall(m) ? SIGNAL_CALL : SIGNAL_MESSAGE).toString());
            msgMeta.set(ExtraProperties.PARENT_VIRTUAL_ID, Integer.toString(parentVirtualId));
            // Anchor of the message in the conversation report, where "go to chat" scrolls
            msgMeta.set(ExtraProperties.PARENT_VIEW_POSITION, ReportGenerator.anchor(m));
            msgMeta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

            // fall back to dateReceived like ReportGenerator does, so a message
            // with no dateSent (e.g. a locally-originated draft/failed send)
            // doesn't silently drop out of date-based search/filtering while
            // still showing a date in the HTML report
            Date msgDate = m.getDateSent() != null ? m.getDateSent() : m.getDateReceived();
            if (msgDate != null) {
                msgMeta.set(ExtraProperties.COMMUNICATION_DATE, msgDate);
                msgMeta.set(TikaCoreProperties.CREATED, msgDate);
            }

            addEditMetadata(msgMeta, m);

            msgMeta.set(ExtraProperties.MESSAGE_BODY, resolveBody(m));
            msgMeta.set(ExtraProperties.USER_ACCOUNT_TYPE, SIGNAL);

            // Files sent with the message are its sub-items: the message keeps its JSON view
            // and each attachment item shows its file
            List<SignalAttachment> attached = new ArrayList<>();
            for (SignalAttachment a : m.getAttachments())
                if (!a.isQuote())
                    attached.add(a);
            int msgVirtualId = nextVirtualId[0]++;
            msgMeta.set(ExtraProperties.ITEM_VIRTUAL_ID, Integer.toString(msgVirtualId));
            if (!attached.isEmpty())
                msgMeta.set(BasicProps.HASCHILD, Boolean.TRUE.toString());

            if (chat.isGroupChat())
                msgMeta.set(ExtraProperties.IS_GROUP_MESSAGE, Boolean.TRUE.toString());

            SignalContact contact = chat.getContact();
            SignalContact from;
            SignalContact to = null;
            if (m.isFromMe()) {
                // The row's own sender is more precise than the global heuristic, which
                // picks a single recipient row even when the owner changed numbers
                from = m.getSender() != null ? m.getSender() : selfContact;
                if (!chat.isGroupChat())
                    to = contact;
            } else if (chat.isGroupChat()) {
                // Resolved from the recipient table, so former members are named too.
                // Left unset when the sender cannot be resolved: an "Unknown" literal
                // would merge unrelated people into one node in link analysis
                from = m.getSender();
            } else {
                from = contact;
                to = selfContact;
            }
            addPartyFields(msgMeta, ExtraProperties.COMMUNICATION_FROM, from);
            if (chat.isGroupChat()) {
                // Built from the conversation title, not the fragment one, so splitting a
                // long conversation does not split its group node; the Signal group_id
                // keeps untitled or same-named groups apart
                msgMeta.add(ExtraProperties.COMMUNICATION_TO,
                        chat.getTitle() + " (id:" + contact.getGroupId() + ")");
                addIfPresent(msgMeta, ExtraProperties.COMMUNICATION_TO + ExtraProperties.CONVERSATION_SUFFIX_ID,
                        contact.getGroupId());
                addIfPresent(msgMeta, ExtraProperties.COMMUNICATION_TO + ExtraProperties.CONVERSATION_SUFFIX_NAME,
                        chat.getGroupTitle());
            } else {
                addPartyFields(msgMeta, ExtraProperties.COMMUNICATION_TO, to);
            }
            String direction = direction(chat, m);
            if (direction != null)
                msgMeta.set(ExtraProperties.COMMUNICATION_DIRECTION, direction);

            // The content is the message in JSON, which becomes its view, as UFED messages do
            if (!SignalFiles.extract(SignalMessageJson.html(chat, m), msgMeta, handler, context))
                continue;

            int attachmentCount = 0;
            for (SignalAttachment a : attached) {
                Metadata meta = new Metadata();
                meta.set(TikaCoreProperties.TITLE, msgTitle + "_attachment_" + attachmentCount++);
                meta.set(StandardParser.INDEXER_CONTENT_TYPE, SIGNAL_ATTACHMENT.toString());
                meta.set(ExtraProperties.PARENT_VIRTUAL_ID, Integer.toString(msgVirtualId));
                meta.set(ExtraProperties.ITEM_VIRTUAL_ID, Integer.toString(nextVirtualId[0]++));
                meta.set(ExtraProperties.PARENT_VIEW_POSITION, ReportGenerator.anchor(m));
                meta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
                meta.set(ExtraProperties.USER_ACCOUNT_TYPE, SIGNAL);
                if (msgDate != null) {
                    meta.set(ExtraProperties.COMMUNICATION_DATE, msgDate);
                    meta.set(TikaCoreProperties.CREATED, msgDate);
                }
                meta.set(ExtraProperties.MESSAGE_BODY, "[Attachment: " + a.getLabel() + "]");
                if (chat.isGroupChat())
                    meta.set(ExtraProperties.IS_GROUP_MESSAGE, Boolean.TRUE.toString());
                if (direction != null)
                    meta.set(ExtraProperties.COMMUNICATION_DIRECTION, direction);
                // The file of the attachment, which the viewer of this type shows. Sender and
                // recipients stay on the message, so that link analysis counts it once
                storeLinkedItems(m, a, meta);
                SignalFiles.extract(SignalMessageJson.html(chat, m, a), meta, handler, context);
            }
        }
    }

    /**
     * The Conversation metadata of a chat item, as the other chat parsers set them: its id,
     * name and type, its participants and administrators, the owner's account and the
     * number of messages of the whole conversation.
     */
    private static void addConversationFields(Metadata meta, SignalChat chat, SignalContact self,
            int messagesCount) {
        SignalContact contact = chat.getContact();
        // By recipient id: the owner first, and nobody twice (as in Note to Self, where the
        // owner is the chat contact too)
        Map<Long, SignalContact> participants = new LinkedHashMap<>();
        String type;
        String name = null;
        if (chat.isGroupChat()) {
            type = ConversationConstants.TYPE_GROUP;
            name = chat.getGroupTitle();
            if (self != null)
                participants.put(self.getId(), self);
            for (SignalContact member : chat.getParticipants())
                participants.putIfAbsent(member.getId(), member);
            // Administrators are participants too
            for (SignalContact admin : chat.getAdmins()) {
                participants.putIfAbsent(admin.getId(), admin);
                addPartyFields(meta, ExtraProperties.CONVERSATION_ADMINS, admin);
                if (self != null && admin.getId() == self.getId())
                    meta.set(ExtraProperties.CONVERSATION_IS_OWNER_ADMIN, true);
            }
        } else {
            if (self != null)
                participants.put(self.getId(), self);
            if (contact == null) {
                type = ConversationConstants.TYPE_UNKNOWN;
            } else if (contact.isDistributionList()) {
                // Outgoing stories, sent to every member of the list
                type = ConversationConstants.TYPE_BROADCAST;
                name = contact.getDistributionListName();
            } else if (contact.isIndividual()) {
                type = ConversationConstants.TYPE_ONEONONE;
                name = contact.getName();
                participants.putIfAbsent(contact.getId(), contact);
            } else {
                // A call link: neither a person nor a group
                type = ConversationConstants.TYPE_UNKNOWN;
            }
        }
        for (SignalContact participant : participants.values())
            addPartyFields(meta, ExtraProperties.CONVERSATION_PARTICIPANTS, participant);

        meta.set(ExtraProperties.CONVERSATION_TYPE, type);
        String id = conversationId(chat);
        if (id != null)
            meta.set(ExtraProperties.CONVERSATION_ID, id);
        if (StringUtils.isNotBlank(name))
            meta.set(ExtraProperties.CONVERSATION_NAME, name.strip());
        addPartyFields(meta, ExtraProperties.CONVERSATION_ACCOUNT, self);
        meta.set(ExtraProperties.CONVERSATION_MESSAGES_COUNT, messagesCount);
        meta.set(ExtraProperties.CONVERSATION_IS_EMPTY, messagesCount == 0);
    }

    /**
     * What identifies the conversation outside this database: the group id, or the account
     * id (ACI), phone number or username of the contact. Otherwise the id of its thread.
     */
    private static String conversationId(SignalChat chat) {
        SignalContact contact = chat.getContact();
        if (contact != null && contact.isGroup())
            return contact.getGroupId();
        if (contact != null && contact.isIndividual()) {
            String id = StringUtils.firstNonBlank(accountId(contact), contact.getPhone(), contact.getUsername());
            if (id != null)
                return id;
        }
        return chat.getId() > 0 ? Long.toString(chat.getId()) : null;
    }

    /** The account id (ACI) of a contact, without its prefix; null when it has none. */
    private static String accountId(SignalContact contact) {
        return StringUtils.stripToNull(StringUtils.removeStartIgnoreCase(contact.getAci(), "ACI:"));
    }

    /**
     * Adds a party to a Conversation or Communication field, with its id, name, phone number
     * and username in the fields of their own. The id is the account id (ACI): the recipient
     * id the party string falls back to is only a row of this database.
     */
    private static void addPartyFields(Metadata meta, String field, SignalContact contact) {
        if (contact == null)
            return;
        meta.add(field, contact.getFullId());
        addIfPresent(meta, field + ExtraProperties.CONVERSATION_SUFFIX_ID, accountId(contact));
        addIfPresent(meta, field + ExtraProperties.CONVERSATION_SUFFIX_NAME, contact.getName());
        addIfPresent(meta, field + ExtraProperties.CONVERSATION_SUFFIX_PHONE, contact.getPhone());
        addIfPresent(meta, field + ExtraProperties.CONVERSATION_SUFFIX_USERNAME, contact.getUsername());
    }

    private static void addIfPresent(Metadata meta, String field, String value) {
        if (StringUtils.isNotBlank(value))
            meta.add(field, value.strip());
    }

    /**
     * Incoming or outgoing; null for a group call nobody is known to have started, whose
     * row carries no direction.
     */
    private static String direction(SignalChat chat, SignalMessage m) {
        if (m.isFromMe())
            return ConversationConstants.DIRECTION_OUTGOING;
        if (chat.isGroupChat() && isCall(m) && m.getSender() == null)
            return null;
        return ConversationConstants.DIRECTION_INCOMING;
    }

    /** Links the file of one attachment; it counts as shared when the owner sent it decrypted. */
    private static void storeLinkedItems(SignalMessage m, SignalAttachment a, Metadata metadata) {
        if (a.getItem() == null || a.getItem().getHash() == null)
            return;
        String query = BasicProps.HASH + ":" + a.getItem().getHash();
        metadata.add(ExtraProperties.LINKED_ITEMS, query);
        if (m.isFromMe() && a.getState() == SignalAttachment.State.DECRYPTED)
            metadata.add(ExtraProperties.SHARED_HASHES, query);
    }

    /**
     * Links the attachment files found in the case, so they are listed as referenced by
     * the message or the conversation. Only decrypted files count as shared: the hash of
     * an encrypted copy is unique to the device. Returns whether any file was linked.
     */
    private static boolean storeLinkedItems(List<SignalMessage> messages, Metadata metadata) {
        Set<String> linked = new LinkedHashSet<>();
        Set<String> shared = new LinkedHashSet<>();
        for (SignalMessage m : messages) {
            for (SignalAttachment a : m.getAttachments()) {
                if (a.getItem() == null || a.getItem().getHash() == null)
                    continue;
                String query = BasicProps.HASH + ":" + a.getItem().getHash();
                linked.add(query);
                if (m.isFromMe() && !a.isQuote() && a.getState() == SignalAttachment.State.DECRYPTED)
                    shared.add(query);
            }
        }
        for (String query : linked)
            metadata.add(ExtraProperties.LINKED_ITEMS, query);
        for (String query : shared)
            metadata.add(ExtraProperties.SHARED_HASHES, query);
        return !linked.isEmpty();
    }

    /**
     * An edited message: when it was last edited and the texts it had before, in the
     * fields the other chat parsers fill.
     */
    private static void addEditMetadata(Metadata meta, SignalMessage m) {
        if (!m.isEdited())
            return;
        meta.set(ExtraProperties.COMMUNICATION_IS_EDITED, true);
        if (m.getEditDate() != null)
            meta.set(ExtraProperties.COMMUNICATION_EDIT_DATE, m.getEditDate());
        for (SignalMessage previous : m.getPreviousVersions())
            if (previous.getBody() != null && !previous.getBody().isBlank())
                meta.add(ExtraProperties.COMMUNICATION_PREVIOUS_VERSIONS, previous.getBody());
    }

    private static Date messageDate(List<SignalMessage> messages, boolean first) {
        for (int i = 0; i < messages.size(); i++) {
            SignalMessage m = messages.get(first ? i : messages.size() - 1 - i);
            Date date = m.getDateSent() != null ? m.getDateSent() : m.getDateReceived();
            if (date != null)
                return date;
        }
        return null;
    }

    private static String resolveBody(SignalMessage m) {
        // Also for a deleted message: an attachment row that outlived the deletion is
        // evidence of what was sent
        String attachments = attachmentsLabel(m);
        String text = resolveText(m, attachments == null);
        if (attachments == null)
            return text;
        return text != null ? text + " " + attachments : attachments;
    }

    private static String resolveText(SignalMessage m, boolean noAttachments) {
        String text = resolveContent(m, noAttachments);
        if (m.isStory())
            text = "[" + SignalEvents.text("Story.Label") + "] " + (text != null ? text : "");
        else if (m.isStoryReply())
            text = "[" + SignalEvents.text("Story.Reply") + "] " + (text != null ? text : "");
        if (m.getCallDeletedAt() != null)
            text = (text != null ? text : "") + " [" + SignalEvents.text("Call.DeletedFromHistory", ReportGenerator.formatDateTime(m.getCallDeletedAt())) + "]";
        return text;
    }

    /** A call event, from the call table or from a call row of the message table. */
    static boolean isCall(SignalMessage m) {
        return m.getCallDetail() != null || m.getMessageType().name().startsWith("CALL_");
    }

    private static String resolveContent(SignalMessage m, boolean noAttachments) {
        // Calls read from the call table describe their own type and outcome
        if (m.isRemoteDeleted())
            return m.getDeletedBy() != null
                    ? "[Message deleted by " + m.getDeletedBy().getFullId() + "]"
                    : "[Message deleted]";
        if (m.isViewOnce() && m.getBody() == null)
            return "[View-once media]";
        if (m.getCallDetail() != null)
            return "[" + m.getCallDetail() + "]";
        if (m.isEarlierRevision())
            return "[Edited, earlier version] " + (m.getBody() != null ? m.getBody() : "[Empty message]");
        if (m.isScheduled())
            return "[Scheduled, never sent] " + (m.getBody() != null ? m.getBody() : "[Empty message]");
        switch (m.getMessageType()) {
            case CALL_OUTGOING: return "[Outgoing Call]";
            case CALL_INCOMING: return "[Incoming Call]";
            case CALL_MISSED:   return "[Missed Call]";
            case CALL_GROUP:    return "[Group Call]";
            default:
                // Body is also null for deleted, expired and reaction-only rows
                if (m.getBody() != null)
                    return m.getBody();
                return noAttachments ? "[Empty message]" : null;
        }
    }

    /**
     * E.g. "[Attachment: photo.jpg]", or null when the message has none. Contact cards
     * count too: like attachments, they are the content of a message with no text.
     */
    static String attachmentsLabel(SignalMessage m) {
        StringBuilder sb = new StringBuilder();
        for (SignalAttachment a : m.getAttachments()) {
            sb.append(sb.length() == 0 ? "" : " ");
            sb.append(a.isQuote() ? "[Quoted attachment: " : "[Attachment: ").append(a.getLabel()).append("]");
        }
        for (String contact : m.getSharedContacts()) {
            sb.append(sb.length() == 0 ? "" : " ");
            sb.append("[Shared contact: ").append(contact).append("]");
        }
        return sb.length() > 0 ? sb.toString() : null;
    }
}
