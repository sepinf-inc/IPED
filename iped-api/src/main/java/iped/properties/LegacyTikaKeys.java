package iped.properties;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.filter.LegacyKeyMigrationFilter;

/**
 * Tika 4 renamed most of its metadata keys, e.g. X-TIKA:Parsed-By became
 * tk:parsed-by and pdf:PDFVersion became pdf:pdf-version. The items and the
 * index use the names of the current Tika.
 * <p>
 * The exception is the small set of keys handled by this class, which the code
 * of IPED uses to build its own properties: the addresses of emails, the name
 * of the resource, the id of embedded items and the named entities. They keep
 * the names used before Tika 4 and are converted when the metadata of an item is
 * normalized after parsing.
 */
public class LegacyTikaKeys {

    /**
     * Prefix of the email keys created by IPED. The ones of Tika use "message:".
     */
    public static final String MESSAGE_PREFIX = "Message:";

    /**
     * Prefix of the named entities keys, "ner:" in Tika 4.
     */
    public static final String NER_PREFIX = "NER_";

    private static final String TIKA_NER_PREFIX = "ner:";

    private static final Property[] KEPT = { Message.MESSAGE_FROM, Message.MESSAGE_TO, Message.MESSAGE_CC,
            Message.MESSAGE_BCC, Message.MESSAGE_FROM_NAME, Message.MESSAGE_FROM_EMAIL, Message.MESSAGE_TO_NAME,
            Message.MESSAGE_TO_DISPLAY_NAME, Message.MESSAGE_TO_EMAIL, Message.MESSAGE_CC_NAME,
            Message.MESSAGE_CC_DISPLAY_NAME, Message.MESSAGE_CC_EMAIL, Message.MESSAGE_BCC_NAME,
            Message.MESSAGE_BCC_DISPLAY_NAME, Message.MESSAGE_BCC_EMAIL, TikaCoreProperties.RESOURCE_NAME_KEY,
            TikaCoreProperties.EMBEDDED_RELATIONSHIP_ID };

    // name in Tika 4 -> name used before it
    private static final Map<String, String> RENAMES = loadRenames();

    private static Map<String, String> loadRenames() {
        Map<String, String> renames = new HashMap<>();
        LegacyKeyMigrationFilter filter = new LegacyKeyMigrationFilter();
        for (Property property : KEPT) {
            Metadata metadata = new Metadata();
            metadata.addTrusted(property.getName(), "");
            List<Metadata> list = new ArrayList<>(1);
            list.add(metadata);
            try {
                filter.filter(list);
            } catch (TikaException e) {
                throw new IllegalStateException(e);
            }
            renames.put(property.getName(), metadata.names()[0]);
        }
        return renames;
    }

    /**
     * Renames the keys handled by this class to the names used before Tika 4. All
     * the other keys are kept.
     */
    public static void restore(Metadata metadata) {
        for (String key : metadata.names()) {
            String renamed = of(key);
            if (!renamed.equals(key)) {
                String[] values = metadata.getValues(key);
                metadata.remove(key);
                for (String value : values) {
                    metadata.addTrusted(renamed, value);
                }
            }
        }
    }

    /**
     * @return the name used by IPED for the given property of Tika
     */
    public static String of(Property property) {
        return of(property.getName());
    }

    /**
     * @return the name used by IPED for the given key of Tika
     */
    public static String of(String key) {
        String renamed = RENAMES.get(key);
        if (renamed != null) {
            return renamed;
        }
        if (key.startsWith(TIKA_NER_PREFIX)) {
            return NER_PREFIX + key.substring(TIKA_NER_PREFIX.length());
        }
        return key;
    }

}
