package iped.parsers.telegram;

import java.util.Collections;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.apache.tika.metadata.Metadata;

import iped.parsers.util.MetadataUtil;
import iped.utils.DateUtil;

/**
 * Fields decoded by telegram-decoder that have no standard property in IPED. They are added to the
 * metadata of the items with the prefix {@link #PREFIX}, so they can be searched and seen by the
 * examiner.
 */
public class DecodedFields {

    public static final String PREFIX = "telegram:";

    /**
     * Keeps the prefix when the metadata of the items is normalized. The parser
     * calls it from its static block: this class is only loaded when a database is
     * parsed, and a report normalizes the metadata of the chats and contacts of a
     * case before that, or without parsing any database.
     */
    static void init() {
        MetadataUtil.addCustomMetadataPrefix(PREFIX);
    }

    /** Values of the optional fields that are absent in the decoded object. */
    private static final Set<String> DEFAULT_VALUES = Set.of("", "0", "0.0", "false", "[]", "null");

    /** Raw bit masks, already decoded into the other fields, and fields without meaning out of the app. */
    private static final Set<String> IGNORED = Set.of("flags", "flags2", "access_hash", "stickerVerified", "disableFree");

    /** Fields of the users that already have a standard property. */
    static final Set<String> USER_MAPPED = Set.of("id", "first_name", "last_name", "username", "phone", "photo");

    /** Fields of the groups and channels that already have a standard property. */
    static final Set<String> CHAT_MAPPED = Set.of("id", "title", "username", "photo", "participants_count");

    /** Fields of the messages that already have a standard property. */
    static final Set<String> MESSAGE_MAPPED = Set.of("id", "message", "date", "edit_date", "out", "from_id", "peer_id");

    /** Fields with a Unix time in seconds. */
    private static final Set<String> DATES = Set.of("date");

    /**
     * Selects the fields to be added to the metadata: the ones with default values and the ones
     * already mapped to a standard property are skipped.
     */
    static Map<String, String> select(Map<String, Object> decoded, Set<String> mapped) {
        if (decoded == null || decoded.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> fields = new TreeMap<>();
        for (Map.Entry<String, Object> entry : decoded.entrySet()) {
            String key = entry.getKey();
            if (entry.getValue() == null || IGNORED.contains(key) || mapped.contains(key)) {
                continue;
            }
            String value = entry.getValue().toString().strip();
            if (DEFAULT_VALUES.contains(value)) {
                continue;
            }
            if (DATES.contains(key)) {
                value = toDate(value);
            }
            fields.put(key, value);
        }
        return fields.isEmpty() ? Collections.emptyMap() : fields;
    }

    private static String toDate(String seconds) {
        try {
            return DateUtil.dateToString(new Date(Long.parseLong(seconds) * 1000));
        } catch (NumberFormatException e) {
            return seconds;
        }
    }

    static void addTo(Metadata metadata, Map<String, String> fields) {
        if (fields == null) {
            return;
        }
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            metadata.set(PREFIX + entry.getKey(), entry.getValue());
        }
    }
}
