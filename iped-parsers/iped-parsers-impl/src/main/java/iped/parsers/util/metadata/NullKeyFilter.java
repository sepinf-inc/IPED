package iped.parsers.util.metadata;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

/**
 * Removes a possible null key (#329).
 */
public class NullKeyFilter extends MetadataFilterBase {

    @Override
    protected void filter(Metadata metadata) {
        metadata.remove((String) null);
    }

}
