package iped.properties;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.filter.LegacyKeyMigrationFilter;

/**
 * Tika 4 renamed most of its metadata keys, e.g. resourceName became
 * tk:resource-name and Message-From became message:from.
 * <p>
 * Parsers work with the names of the current Tika, but IPED keeps the names
 * used up to Tika 3 in the metadata of the items and in the index, so existing
 * cases, filters, scripts and translations stay valid. The names are converted
 * when the metadata of an item is normalized after parsing.
 */
public class LegacyTikaKeys {

    /**
     * Prefix of the internal keys of Tika, "tk:" since Tika 4.
     */
    public static final String TIKA_META_PREFIX = TikaCoreProperties.LEGACY_TIKA_META_PREFIX;

    /**
     * Prefix of the email keys, "message:" since Tika 4.
     */
    public static final String MESSAGE_PREFIX = "Message:";

    /**
     * Prefix of the named entities keys, "ner:" since Tika 4.
     */
    public static final String NER_PREFIX = "NER_";

    // converts the keys of Tika 4 to the ones of Tika 3, other keys are not changed
    private static final LegacyKeyMigrationFilter FILTER = new LegacyKeyMigrationFilter();

    // families of keys that had no prefix up to Tika 3 and are not handled by the filter of Tika
    private static final String[] UNPREFIXED_FAMILIES = { "flv:" };

    // keys renamed by Tika 4 that its filter does not convert
    private static final Map<String, String> EXTRA_RENAMES = Map.of(
            "pdf:found-non-adobe-extension-name", "pdf:foundNonAdobeExtensionName",
            // protected worksheet of Excel files (xls, xlsx, xlsb)
            "msoffice:excel:protected-worksheet", "protected");

    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    /**
     * Renames the keys of the given metadata to the names used up to Tika 3. Keys
     * that already have those names and keys not created by Tika are kept.
     */
    public static void restore(Metadata metadata) {
        List<Metadata> list = new ArrayList<>(1);
        list.add(metadata);
        try {
            FILTER.filter(list);
        } catch (TikaException e) {
            throw new IllegalStateException(e);
        }
        for (String key : metadata.names()) {
            String renamed = EXTRA_RENAMES.get(key);
            if (renamed != null) {
                rename(metadata, key, renamed);
                continue;
            }
            for (String prefix : UNPREFIXED_FAMILIES) {
                if (key.startsWith(prefix) && key.length() > prefix.length()) {
                    rename(metadata, key, key.substring(prefix.length()));
                    break;
                }
            }
        }
    }

    private static void rename(Metadata metadata, String key, String newKey) {
        String[] values = metadata.getValues(key);
        metadata.remove(key);
        for (String value : values) {
            metadata.addTrusted(newKey, value);
        }
    }

    /**
     * @return the name that the given property had up to Tika 3
     */
    public static String of(Property property) {
        return of(property.getName());
    }

    /**
     * @return the name that the given key had up to Tika 3
     */
    public static String of(String key) {
        return CACHE.computeIfAbsent(key, k -> {
            Metadata metadata = new Metadata();
            metadata.addTrusted(k, "");
            restore(metadata);
            return metadata.names()[0];
        });
    }

}
