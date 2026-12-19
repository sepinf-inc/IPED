package iped.engine.cache;

import java.io.Serializable;
import java.util.HashMap;

/**
 * Result of the creation of the thumbnail of an item, to be stored in the
 * cache.
 */
public class ThumbCacheEntry implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Thumbnail image. It may be null if the item has only a preview. */
    public byte[] thumb;

    /** Larger image used to preview the item, like the frames of a video. Optional. */
    public byte[] preview;

    public String previewExt;

    /** Extra attributes set while creating the thumbnail. */
    public HashMap<String, String> extraAttributes = new HashMap<>();

    /** Metadata extracted while creating the thumbnail, like the video duration. */
    public HashMap<String, String[]> metadata = new HashMap<>();

    public long size() {
        return (thumb != null ? thumb.length : 0) + (preview != null ? preview.length : 0);
    }
}
