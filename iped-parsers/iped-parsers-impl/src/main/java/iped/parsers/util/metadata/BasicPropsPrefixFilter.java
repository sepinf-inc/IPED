package iped.parsers.util.metadata;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

/**
 * Prefixes the keys with names already used by the basic item properties.
 */
public class BasicPropsPrefixFilter extends MetadataFilterBase {

    @Override
    protected void filter(Metadata metadata) {
        for (String key : metadata.names()) {
            if (BasicProps.SET.contains(key)) {
                String[] values = metadata.getValues(key);
                metadata.remove(key);
                for (String val : values) {
                    metadata.add(ExtraProperties.GENERIC_META_PREFIX + key, val);
                }
            }
        }
    }

}
