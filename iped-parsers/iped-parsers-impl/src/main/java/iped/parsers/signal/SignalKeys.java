package iped.parsers.signal;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import iped.data.IItemReader;
import iped.properties.BasicProps;
import iped.search.IItemSearcher;

/**
 * Signal keys captured by the extraction tool. Extractions that capture app secrets
 * (UFED full file system, for one) include extra/Secrets/secrets.json, where the entry
 * of org.thoughtcrime.securesms holds the database key and the attachment secret.
 */
public class SignalKeys {

    private static final Logger LOGGER = LoggerFactory.getLogger(SignalKeys.class);

    private static final String SIGNAL_PACKAGE = "org.thoughtcrime.securesms";
    private static final String SECRETS_FILE = "secrets.json";
    private static final String DATABASE_KEY = "sqlite db key";
    private static final String ATTACHMENT_KEY = "signal attachment key";
    private static final String MODERN_KEY = "modernKey";

    private static final SignalKeys NONE = new SignalKeys(null, null);

    private final String databaseKey;
    private final byte[] attachmentKey;
    // Path of the secrets.json the keys were read from, which tells the extraction apart
    private String source;

    SignalKeys(String databaseKey, byte[] attachmentKey) {
        this.databaseKey = databaseKey;
        this.attachmentKey = attachmentKey;
    }

    /** Path of the secrets.json in the case the keys come from, or null. */
    public String getSource() { return source; }

    /**
     * The keys read from the given secrets.json, among the ones found, or null. Used to take
     * the attachment key of the same extraction whose database key opened a database.
     */
    public static SignalKeys bySource(List<SignalKeys> candidates, String source) {
        if (source == null)
            return null;
        for (SignalKeys keys : candidates)
            if (source.equals(keys.source))
                return keys;
        return null;
    }

    /** The distinct attachment keys among the ones found. */
    public static List<byte[]> attachmentKeys(List<SignalKeys> candidates) {
        List<byte[]> keys = new ArrayList<>();
        for (SignalKeys k : candidates) {
            byte[] key = k.getAttachmentKey();
            if (key != null && keys.stream().noneMatch(other -> java.util.Arrays.equals(other, key)))
                keys.add(key);
        }
        return keys;
    }

    /** Passphrase of the SQLCipher database, or null. */
    public String getDatabaseKey() { return databaseKey; }

    /** The modernKey of Signal's AttachmentSecret, or null. */
    public byte[] getAttachmentKey() { return attachmentKey; }

    public static SignalKeys none() { return NONE; }

    /**
     * Every set of Signal keys in the case. A case may hold more than one extraction, so
     * the caller checks which key actually opens the database at hand.
     */
    public static List<SignalKeys> findAll(IItemSearcher searcher) {
        List<SignalKeys> found = new ArrayList<>();
        if (searcher == null)
            return found;
        // Searched every time, as a secrets.json may be indexed after the first files are
        // parsed; each one is read only once, as every Signal file of the case needs them
        String query = BasicProps.NAME + ":\"" + searcher.escapeQuery(SECRETS_FILE) + "\"";
        for (IItemReader item : searcher.search(query)) {
            if (item.isDir() || !SECRETS_FILE.equalsIgnoreCase(item.getName()))
                continue;
            String cacheKey = item.getId() + "|" + item.getPath();
            Optional<SignalKeys> keys = READ.get(cacheKey);
            if (keys == null) {
                keys = Optional.empty();
                try (InputStream is = item.getBufferedInputStream()) {
                    SignalKeys read = read(is);
                    if (read.databaseKey != null || read.attachmentKey != null) {
                        read.source = item.getPath();
                        keys = Optional.of(read);
                    }
                    READ.put(cacheKey, keys);
                } catch (Exception e) {
                    // Not cached: a failure to read the file may be transient
                    LOGGER.warn("Could not read Signal keys from {}: {}", item.getPath(), e.getMessage());
                }
            }
            keys.ifPresent(found::add);
        }
        return found;
    }

    // The keys read from each secrets.json, or none, by item
    private static final int CACHED_FILES = 64;
    private static final Map<String, Optional<SignalKeys>> READ = Collections
            .synchronizedMap(new LinkedHashMap<String, Optional<SignalKeys>>(16, 0.75f, true) {
                private static final long serialVersionUID = 1L;

                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Optional<SignalKeys>> eldest) {
                    return size() > CACHED_FILES;
                }
            });

    /** Forgets the files read, for tests that reuse paths and ids. */
    static void clearCache() {
        READ.clear();
    }

    /**
     * Reads a secrets.json: a list of entries, one per app, each with the "payload" objects
     * its extraction script produced.
     */
    static SignalKeys read(InputStream secrets) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode root = mapper.readTree(secrets);
        String databaseKey = null;
        byte[] attachmentKey = null;
        if (root == null || !root.isArray())
            return NONE;
        for (JsonNode entry : root) {
            if (!SIGNAL_PACKAGE.equals(entry.path("app").asText()))
                continue;
            for (JsonNode output : entry.path("script_output")) {
                JsonNode payload = output.path("payload");
                JsonNode dbKey = payload.path(DATABASE_KEY);
                if (dbKey.isTextual() && !dbKey.asText().isBlank())
                    databaseKey = dbKey.asText().strip();
                JsonNode secret = payload.path(ATTACHMENT_KEY);
                // Signal serializes its AttachmentSecret as JSON; accept it kept as text too
                if (secret.isTextual()) {
                    try {
                        secret = mapper.readTree(secret.asText());
                    } catch (IOException e) {
                        LOGGER.warn("Signal attachment key in secrets.json is not valid JSON");
                        secret = null;
                    }
                }
                JsonNode modernKey = secret == null ? null : secret.path(MODERN_KEY);
                if (modernKey != null && modernKey.isTextual() && !modernKey.asText().isBlank()) {
                    // Android's Base64 without padding
                    String encoded = modernKey.asText().strip().replace("=", "");
                    try {
                        attachmentKey = Base64.getDecoder().decode(encoded);
                    } catch (IllegalArgumentException e) {
                        LOGGER.warn("Signal attachment key in secrets.json is not valid base64");
                    }
                }
            }
        }
        return new SignalKeys(databaseKey, attachmentKey);
    }
}
