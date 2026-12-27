package iped.parsers.util.metadata;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.metadata.Geographic;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilterBase;

import iped.properties.ExtraProperties;

/**
 * Stores a valid latitude and longitude, from the different keys used for them,
 * as one location. Without a valid location, the altitude is removed.
 */
public class GpsFilter extends MetadataFilterBase {

    @Override
    protected void filter(Metadata metadata) {
        String lat = StringUtils.firstNonBlank(metadata.get(Geographic.LATITUDE),
                metadata.get(ExtraProperties.UFED_META_PREFIX + "Latitude"),
                metadata.get(ExtraProperties.UFED_META_PREFIX + "Associated Location Latitude"));

        String lon = StringUtils.firstNonBlank(metadata.get(Geographic.LONGITUDE),
                metadata.get(ExtraProperties.UFED_META_PREFIX + "Longitude"),
                metadata.get(ExtraProperties.UFED_META_PREFIX + "Associated Location Longitude"));

        boolean valid = StringUtils.isNoneBlank(lat, lon);
        if (valid) {
            lat = lat.replace(',', '.');
            lon = lon.replace(',', '.');
            try {
                Float lati = Float.valueOf(lat);
                Float longit = Float.valueOf(lon);
                if ((lati < -90 || lati > 90 || longit < -180 || longit > 180 || Float.isNaN(lati)
                        || Float.isNaN(longit)) || (lati == 0.0 && longit == 0.0)) {
                    valid = false;
                }
            } catch (NumberFormatException e) {
                valid = false;
            }
        }
        if (valid) {
            metadata.add(ExtraProperties.LOCATIONS, lat + ";" + lon);

            // always remove these, if valid, they were stored above
            metadata.remove(Geographic.LATITUDE.getName());
            metadata.remove(Geographic.LONGITUDE.getName());
            metadata.remove(ExtraProperties.UFED_META_PREFIX + "Latitude");
            metadata.remove(ExtraProperties.UFED_META_PREFIX + "Longitude");
            metadata.remove(ExtraProperties.UFED_META_PREFIX + "Associated Location Latitude");
            metadata.remove(ExtraProperties.UFED_META_PREFIX + "Associated Location Longitude");
        } else {
            metadata.remove(Geographic.ALTITUDE.getName());
        }
    }

}
