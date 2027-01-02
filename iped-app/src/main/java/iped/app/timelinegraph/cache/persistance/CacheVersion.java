package iped.app.timelinegraph.cache.persistance;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import org.jfree.data.time.Day;

/**
 * The first field of a saved cache: 0 while it is being written, then the version
 * that created it.
 */
public class CacheVersion {

    static final short INCOMPLETE = 0;

    /**
     * Version 1 could start to create the cache of days, the first one, before all
     * the event types were known, and the events of the others were lost.
     */
    static final short CURRENT = 2;

    private CacheVersion() {
    }

    /**
     * @return false if the cache must be created again
     */
    public static boolean canBeUsed(String periodName, File cacheFile) throws IOException {
        short version;
        try (DataInputStream dis = new DataInputStream(Files.newInputStream(cacheFile.toPath()))) {
            version = dis.readShort();
        }
        if (version == INCOMPLETE) {
            return false;
        }
        // where it can't be replaced, it's better than none
        return version == CURRENT || !periodName.equals(Day.class.getSimpleName()) || !Files.isWritable(cacheFile.toPath());
    }
}
