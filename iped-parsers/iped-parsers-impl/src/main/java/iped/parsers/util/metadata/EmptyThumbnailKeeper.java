package iped.parsers.util.metadata;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.filter.MetadataFilter;
import org.apache.tika.parser.ParseContext;

import iped.properties.ExtraProperties;

/**
 * Applies other filter and adds again the empty thumbnail that it removes with
 * the other empty values. An empty thumbnail means that the thumbnail of the
 * item is corrupted or could not be created.
 */
public class EmptyThumbnailKeeper extends MetadataFilter {

    private final MetadataFilter filter;

    public EmptyThumbnailKeeper(MetadataFilter filter) {
        this.filter = filter;
    }

    @Override
    protected void doFilter(List<Metadata> metadataList, ParseContext parseContext) throws TikaException {
        // empty thumbnails are rare, nothing is allocated for the other items
        List<Metadata> withEmptyThumb = null;
        for (Metadata metadata : metadataList) {
            String thumb = metadata.get(ExtraProperties.THUMBNAIL_BASE64);
            if (thumb != null && thumb.isEmpty()) {
                if (withEmptyThumb == null) {
                    withEmptyThumb = new ArrayList<>(1);
                }
                withEmptyThumb.add(metadata);
            }
        }
        filter.filter(metadataList, parseContext);
        if (withEmptyThumb != null) {
            // add again removed empty/corrupted thumbnails
            for (Metadata metadata : withEmptyThumb) {
                metadata.set(ExtraProperties.THUMBNAIL_BASE64, "");
            }
        }
    }

    @Override
    public void close() throws IOException {
        filter.close();
    }

}
