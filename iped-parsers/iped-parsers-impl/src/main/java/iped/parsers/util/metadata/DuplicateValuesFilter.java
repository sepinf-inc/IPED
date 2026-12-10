package iped.parsers.util.metadata;

import java.util.ArrayList;
import java.util.Arrays;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

/**
 * Removes the repeated values of each key. As a side effect of sorting the
 * array returned by the metadata, the values of all the keys become sorted.
 */
public class DuplicateValuesFilter extends MetadataFilterBase {

    @Override
    protected void filter(Metadata metadata) {
        for (String key : metadata.names()) {
            String[] values = metadata.getValues(key);
            Arrays.sort(values);
            ArrayList<String> unique = new ArrayList<>();
            String prev = null;
            for (String val : values) {
                if (!val.isEmpty() && !val.equals(prev))
                    unique.add(val);
                prev = val;
            }
            if (unique.size() != values.length) {
                metadata.remove(key);
                for (String val : unique)
                    metadata.addTrusted(key, val);
            }
        }
    }

}
