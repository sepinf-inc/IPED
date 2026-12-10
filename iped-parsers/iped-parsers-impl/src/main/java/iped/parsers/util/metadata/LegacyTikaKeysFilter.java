package iped.parsers.util.metadata;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

import iped.properties.LegacyTikaKeys;

/**
 * Tika 4 renamed its keys, the ones of Tika 3 are kept in the items and in the
 * index.
 * 
 * @see LegacyTikaKeys
 */
public class LegacyTikaKeysFilter extends MetadataFilterBase {

    @Override
    protected void filter(Metadata metadata) {
        LegacyTikaKeys.restore(metadata);
    }

}
