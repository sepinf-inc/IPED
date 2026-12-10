package iped.parsers.util.metadata;

import java.util.Set;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

import iped.properties.ExtraProperties;

/**
 * Prefixes the keys set by parsers of different file types, like the title and
 * the author, so they have the same name in all of them.
 */
public class CommonPrefixFilter extends MetadataFilterBase {

    private final Set<String> commonKeys;

    public CommonPrefixFilter(Set<String> commonKeys) {
        this.commonKeys = commonKeys;
    }

    @Override
    protected void filter(Metadata metadata) {
        for (String key : metadata.names()) {
            if (commonKeys.contains(key) && !key.startsWith(ExtraProperties.COMMON_META_PREFIX)) {
                String[] values = metadata.getValues(key);
                metadata.remove(key);
                for (String val : values) {
                    metadata.add(ExtraProperties.COMMON_META_PREFIX + key, val);
                }
            }
        }
    }

}
