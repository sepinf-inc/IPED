package iped.parsers.util.metadata;

import java.util.ArrayList;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

/**
 * Removes the null or empty values and the keys without any other value.
 */
public class EmptyValuesFilter extends MetadataFilterBase {

    @Override
    protected void filter(Metadata metadata) {
        for (String key : metadata.names()) {
            String[] values = metadata.getValues(key);
            // paranoid cleaning
            if (values == null || values.length == 0) {
                metadata.remove(key);
                continue;
            }
            // removes null or empty values
            ArrayList<String> nonEmpty = new ArrayList<>(values.length);
            for (String val : values) {
                if (val != null && !(val = val.strip()).isEmpty()) {
                    nonEmpty.add(val);
                }
            }
            if (nonEmpty.size() < values.length) {
                metadata.remove(key);
                for (String val : nonEmpty) {
                    metadata.addTrusted(key, val);
                }
            }
        }
    }

}
