package iped.parsers.util.metadata;

import java.util.Map;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

/**
 * Renames the keys that differ only by case from a key already seen, to the
 * spelling of the first one.
 */
public class KeyCaseFilter extends MetadataFilterBase {

    private final Map<String, String> metaCaseMap;

    /**
     * @param metaCaseMap
     *            known spellings by their lower case form. It is updated with the
     *            new keys found, so it is shared by all the items.
     */
    public KeyCaseFilter(Map<String, String> metaCaseMap) {
        this.metaCaseMap = metaCaseMap;
    }

    @Override
    protected void filter(Metadata metadata) {
        for (String key : metadata.names()) {
            String lower = key.toLowerCase();
            String first = null;
            synchronized (metaCaseMap) {
                first = metaCaseMap.get(lower);
                if (first == null) {
                    metaCaseMap.put(lower, key);
                    continue;
                }
            }
            if (first.equals(key))
                continue;
            String[] values = metadata.getValues(key);
            metadata.remove(key);
            for (String val : values)
                metadata.addTrusted(first, val);
        }
    }

}
