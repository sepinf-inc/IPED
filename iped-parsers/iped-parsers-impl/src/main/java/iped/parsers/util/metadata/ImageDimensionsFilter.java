package iped.parsers.util.metadata;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

import iped.properties.ExtraProperties;

/**
 * Removes the unit from the width and height of the images, like in "800
 * pixels".
 */
public class ImageDimensionsFilter extends MetadataFilterBase {

    @Override
    protected void filter(Metadata metadata) {
        fixImageDimension(metadata, ExtraProperties.IMAGE_META_PREFIX + "Width");
        fixImageDimension(metadata, ExtraProperties.IMAGE_META_PREFIX + "Height");
    }

    private static void fixImageDimension(Metadata metadata, String key) {
        String value = metadata.get(key);
        if (value != null) {
            int pos = value.toLowerCase().indexOf("pixels");
            if (pos > 0) {
                value = value.substring(0, pos).strip();
                if (!value.isEmpty()) {
                    metadata.setTrusted(key, value);
                }
            }

        }
    }

}
