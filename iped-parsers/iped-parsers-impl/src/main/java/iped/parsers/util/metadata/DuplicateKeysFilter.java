package iped.parsers.util.metadata;

import java.util.Map;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.filter.MetadataFilterBase;

import iped.parsers.image.TiffPageParser;

/**
 * Removes the keys that just repeat the values of other key: the secondary
 * properties of the composite ones and the number of pages of TIFF images.
 */
public class DuplicateKeysFilter extends MetadataFilterBase {

    private final Map<String, Property> compositeProps;

    /**
     * @param compositeProps
     *            properties that may have secondary ones, by their names
     */
    public DuplicateKeysFilter(Map<String, Property> compositeProps) {
        this.compositeProps = compositeProps;
    }

    @Override
    protected void filter(Metadata metadata) {
        for (String key : metadata.names()) {
            Property prop = compositeProps.get(key);
            String[] values = metadata.getValues(key);
            if (prop != null && prop.getSecondaryExtractProperties() != null) {
                for (Property p : prop.getSecondaryExtractProperties()) {
                    String[] secValues = metadata.getValues(p.getName());
                    if (values.length == secValues.length) {
                        boolean equal = true;
                        for (int i = 0; i < values.length; i++) {
                            if (!values[i].equals(secValues[i])) {
                                equal = false;
                                break;
                            }
                        }
                        if (equal) {
                            metadata.remove(p.getName());
                        }
                    }
                }
            }
        }
        if (metadata.get(TiffPageParser.propNumPages) != null) {
            metadata.remove(TiffPageParser.propExifPageCount);
        }
    }

}
