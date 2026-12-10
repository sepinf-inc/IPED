package iped.parsers.util.metadata;

import java.util.Set;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

/**
 * Removes the extra values of the keys that must have just one.
 */
public class SingleValueFilter extends MetadataFilterBase {

    private final Set<String> singleValueKeys;

    public SingleValueFilter(Set<String> singleValueKeys) {
        this.singleValueKeys = singleValueKeys;
    }

    // currently keeps just last value, how to choose?
    @Override
    protected void filter(Metadata metadata) {
        for (String key : singleValueKeys) {
            String[] values = metadata.getValues(key);
            if (values != null && values.length > 1) {
                metadata.setTrusted(key, values[values.length - 1]);
            }
        }
    }

}
