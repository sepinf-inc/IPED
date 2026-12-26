package iped.parsers.signal;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.content.TikaManager;
import iped.data.IItemReader;
import iped.parsers.util.EmbeddedDocuments;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;

/**
 * Files of Signal's data folder, as the parsers of the databases and of the encrypted files
 * look them up in the case, and the metadata they record about the decryption.
 */
final class SignalFiles {

    static final String SIGNAL_PACKAGE = "org.thoughtcrime.securesms";
    // Folders of the app's data folder
    static final String DATABASES_DIR = "/databases/";
    static final String PARTS_DIR = "app_parts/";
    static final String AVATARS_DIR = "app_avatars/";
    static final String KEY_VALUE_DB = "signal-key-value.db";
    // Suffix of the copies Physical Analyzer decrypts, stored under the original
    static final String DECRYPTED_SUFFIX = ".decrypted";

    static final String METADATA_PREFIX = "signal:";
    /** Result of the decryption of an encrypted file, one of the {@link DecryptionStatus} values. */
    static final String METADATA_DECRYPTION_STATUS = METADATA_PREFIX + "decryptionStatus";
    /** Details about why the decryption failed or what it could not verify. */
    static final String METADATA_DECRYPTION_ERROR = METADATA_PREFIX + "decryptionError";
    /** The secrets.json whose key decrypted the file. */
    static final String METADATA_KEY_PATH = METADATA_PREFIX + "decryptionKeyPath";
    /** Flags the sub-item as the decrypted content of its encrypted parent. */
    static final String METADATA_IS_DECRYPTED = METADATA_PREFIX + "isDecrypted";

    /** Possible values of {@link #METADATA_DECRYPTION_STATUS}. */
    enum DecryptionStatus {
        decrypted, alreadyDecrypted, keyNotFound, failed, notInDatabase;
    }

    // The data folder of an app is reachable as /data/data/<package> and /data/user/0/<package>,
    // and extractions may list a file under either
    private static final String[][] APP_FOLDER_ALIASES = { { "/data/data/", "/data/user/0/" } };

    private SignalFiles() {
    }

    static String normalize(String path) {
        return path == null ? null : path.replace('\\', '/');
    }

    /** The folder of the app's data folder the item is in, e.g. its databases folder, or null. */
    static String folderOf(IItemReader item, String folder) {
        if (item == null)
            return null;
        String path = normalize(item.getPath());
        int dir = path.lastIndexOf(folder);
        return dir < 0 ? null : path.substring(0, dir + folder.length());
    }

    /**
     * A file of the case by its path, or null. Extractions may also list a folder node under
     * the path of a file, as the one Physical Analyzer puts its decrypted copy in, and empty
     * files: both are skipped. With a choice, the one with the deleted status of reference.
     */
    static IItemReader findItem(IItemSearcher searcher, IItemReader reference, String path) {
        if (searcher == null || path == null)
            return null;
        // The name follows the last folder, or the last container for a sub-item (a>>b)
        String name = path.substring(Math.max(path.lastIndexOf('/') + 1, path.lastIndexOf(">>") + 2));
        String query = BasicProps.PATH + ":\"" + searcher.escapeQuery(path) + "\"";
        IItemReader found = null;
        for (IItemReader item : searcher.search(query)) {
            if (item.isDir() || !name.equalsIgnoreCase(item.getName()) || !path.equalsIgnoreCase(normalize(item.getPath()))
                    || (item.getLength() != null && item.getLength() == 0))
                continue;
            if (found == null || (reference != null && item.isDeleted() == reference.isDeleted()))
                found = item;
        }
        return found;
    }

    /** As {@link #findItem}, also looking under the other path of the app's data folder. */
    static IItemReader findItemInAppFolder(IItemSearcher searcher, IItemReader reference, String path) {
        IItemReader item = null;
        for (String alias : appFolderAliases(path)) {
            item = findItem(searcher, reference, alias);
            if (item != null)
                break;
        }
        return item;
    }

    /** The path, then the same path under the other names of the app's data folder. */
    static List<String> appFolderAliases(String path) {
        List<String> paths = new ArrayList<>();
        paths.add(path);
        for (String[] aliases : APP_FOLDER_ALIASES)
            for (int i = 0; i < aliases.length; i++)
                if (path.contains(aliases[i]))
                    paths.add(path.replace(aliases[i], aliases[1 - i]));
        return paths;
    }

    /**
     * The path of the item inside one of the given folders, in lower case, or null when it
     * is in none of them. Folders are compared ignoring case, as extractions may differ.
     */
    static String relativePath(List<String> folders, IItemReader item) {
        String path = normalize(item.getPath()).toLowerCase(Locale.ROOT);
        for (String folder : folders) {
            String f = folder.toLowerCase(Locale.ROOT);
            if (path.startsWith(f))
                return path.substring(f.length());
        }
        return null;
    }

    /** The recipient id a file is named after ("123", "123-sync"), or null when it is none. */
    static Long recipientId(String name) {
        if (name == null || !name.matches("\\d{1,18}(-sync)?"))
            return null;
        return Long.valueOf(name.endsWith("-sync") ? name.substring(0, name.length() - 5) : name);
    }

    /** The content of the item in a temporary file. */
    static File copyToTemp(IItemReader item, TemporaryResources tmp) throws IOException {
        File file = tmp.createTemporaryFile();
        try (InputStream in = item.getBufferedInputStream()) {
            Files.copy(in, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    static boolean isPlainSqlite(File file) throws IOException {
        byte[] prefix = new byte[16];
        try (InputStream in = Files.newInputStream(file.toPath())) {
            return in.readNBytes(prefix, 0, prefix.length) == prefix.length && SignalCrypto.isPlainSqlite(prefix);
        }
    }

    /**
     * Whether decrypted bytes start like some known format or are text, as decrypted media
     * does. AES-CTR has no authentication: a wrong key yields random bytes, which have none.
     */
    static boolean hasKnownFormat(byte[] data) throws IOException {
        try (TikaInputStream in = TikaInputStream.get(data)) {
            return hasKnownFormat(in);
        }
    }

    static boolean hasKnownFormat(File file) throws IOException {
        try (TikaInputStream in = TikaInputStream.get(file.toPath())) {
            return hasKnownFormat(in);
        }
    }

    private static boolean hasKnownFormat(TikaInputStream in) throws IOException {
        // Taken when needed, as the other parsers do: the custom signatures of the
        // processing must be loaded before Tika's types are
        return !MediaType.OCTET_STREAM.equals(TikaManager.getDetector().detect(in, new Metadata(), new ParseContext()));
    }

    /** Metadata of the decrypted sub-item of an encrypted file. */
    static Metadata decryptedMetadata(String name, IItemReader encrypted, String keyPath) {
        Metadata meta = new Metadata();
        meta.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        meta.set(TikaCoreProperties.TITLE, name);
        meta.set(METADATA_IS_DECRYPTED, Boolean.toString(true));
        meta.set(ExtraProperties.DECODED_DATA, Boolean.toString(true));
        if (keyPath != null)
            meta.set(METADATA_KEY_PATH, keyPath);
        if (encrypted != null) {
            if (encrypted.getCreationDate() != null)
                meta.set(TikaCoreProperties.CREATED, encrypted.getCreationDate());
            if (encrypted.getModDate() != null)
                meta.set(TikaCoreProperties.MODIFIED, encrypted.getModDate());
        }
        return meta;
    }

    /**
     * Creates a sub-item with the given content, if the processing takes it.
     *
     * @return whether the sub-item was created
     */
    static boolean extract(byte[] content, Metadata meta, ContentHandler handler, ParseContext context)
            throws SAXException, IOException {
        return extract(new ByteArrayInputStream(content), meta, handler, context);
    }

    static boolean extract(File content, Metadata meta, ContentHandler handler, ParseContext context)
            throws SAXException, IOException {
        try (InputStream in = Files.newInputStream(content.toPath())) {
            return extract(in, meta, handler, context);
        }
    }

    private static boolean extract(InputStream content, Metadata meta, ContentHandler handler, ParseContext context)
            throws SAXException, IOException {
        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        if (!extractor.shouldParseEmbedded(meta, context))
            return false;
        EmbeddedDocuments.parseEmbedded(extractor, content, handler, meta, context, false);
        return true;
    }
}
