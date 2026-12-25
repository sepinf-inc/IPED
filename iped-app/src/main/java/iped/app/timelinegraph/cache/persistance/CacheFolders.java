package iped.app.timelinegraph.cache.persistance;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;

import org.jfree.data.time.TimePeriod;

/**
 * Organizes the timeline cache files of a case. Each time zone has its own
 * folder, with a subfolder for each period.
 */
public class CacheFolders {

    static final String CACHE_FILE = "0";
    static final String UPPER_PERIOD_INDEX_FILE = "1";

    private final File baseDir;
    private final Map<File, Object> locks = new ConcurrentHashMap<>();

    public CacheFolders(File baseDir) {
        this.baseDir = baseDir;
    }

    /**
     * Folder of the caches created for the time zone.
     */
    public File getFolder(TimeZone timeZone) {
        // IDs can have characters not allowed in file names, like / and :
        return new File(baseDir, URLEncoder.encode(timeZone.getID(), StandardCharsets.UTF_8));
    }

    /**
     * Must be held while the cache is searched and created, so that two threads
     * don't write the same files: the second one finds the cache of the first.
     */
    public Object getLock(Class<? extends TimePeriod> period, TimeZone timeZone) {
        return locks.computeIfAbsent(new File(getFolder(timeZone), period.getSimpleName()), k -> new Object());
    }

    /**
     * @return the time zone folder with a complete cache of the period, that can be
     *         used in the time zone, or null if it must be created
     */
    public File findCache(Class<? extends TimePeriod> period, TimeZone timeZone) {
        return hasCache(period, timeZone) ? getFolder(timeZone) : null;
    }

    private boolean hasCache(Class<? extends TimePeriod> period, TimeZone timeZone) {
        File cacheFile = new File(new File(getFolder(timeZone), period.getSimpleName()), CACHE_FILE);
        if (!cacheFile.isFile()) {
            return false;
        }
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(cacheFile)))) {
            return dis.readShort() == CachePersistance.COMMITTED && dis.readUTF().equals(timeZone.getID());
        } catch (IOException e) {
            return false; // incomplete or corrupted, so it must be created again
        }
    }

    public static void loadUpperPeriodIndex(File upperPeriodFile, Map<Long, Long> datesPos,
            Map<Long, Integer> positionsIndexes) throws IOException {
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(upperPeriodFile)))) {
            while (true) {
                long d = dis.readLong();
                long pos = dis.readLong();
                int index = dis.readInt();
                datesPos.put(d, pos);
                positionsIndexes.put(pos, index);
            }
        } catch (EOFException e) {
            // end of the index
        }
    }
}
