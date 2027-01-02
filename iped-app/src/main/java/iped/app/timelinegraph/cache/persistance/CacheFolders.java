package iped.app.timelinegraph.cache.persistance;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jfree.data.time.Hour;
import org.jfree.data.time.Second;
import org.jfree.data.time.TimePeriod;

import iped.app.timelinegraph.DateUtil;
import iped.jfextensions.model.Minute;

/**
 * Organizes the timeline cache files of a case. Each time zone has its own
 * folder, with a subfolder for each period. A file has the ID of the reference
 * time zone, the first one with the caches of hours, minutes and seconds: the
 * other time zones use them when theirs would be the same.
 */
public class CacheFolders {

    static final String CACHE_FILE = "0";
    static final String UPPER_PERIOD_INDEX_FILE = "1";
    static final String REFERENCE_FILE = "referenceTimeZone";

    private static final List<Class<? extends TimePeriod>> REUSABLE_PERIODS = List.of(Hour.class, Minute.class,
            Second.class);

    private static final Logger logger = LogManager.getLogger(CacheFolders.class);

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
        if (hasCache(period, timeZone)) {
            return getFolder(timeZone);
        }
        TimeZone reference = getReferenceTimeZone();
        if (reference == null || reference.getID().equals(timeZone.getID())
                || !DateUtil.hasSamePeriods(period, reference, timeZone, Collections.emptyList())) {
            return null; // it can't be used, whatever the dates are
        }
        if (hasCache(period, reference) && hasSamePeriods(period, reference, timeZone)) {
            logger.info("Using time cache of [{}] created for {} in {}", period.getSimpleName(), reference.getID(),
                    timeZone.getID());
            return getFolder(reference);
        }
        return null;
    }

    private boolean hasSamePeriods(Class<? extends TimePeriod> period, TimeZone reference, TimeZone timeZone) {
        File index = new File(new File(getFolder(reference), period.getSimpleName()), UPPER_PERIOD_INDEX_FILE);
        Map<Long, Long> days = new HashMap<>();
        try {
            loadUpperPeriodIndex(index, days, new HashMap<>());
        } catch (IOException e) {
            return false;
        }
        return DateUtil.hasSamePeriods(period, reference, timeZone, days.keySet());
    }

    /**
     * @return the first time zone with all the reusable caches, or null if there is
     *         none
     */
    synchronized TimeZone getReferenceTimeZone() {
        try {
            String id = Files.readString(new File(baseDir, REFERENCE_FILE).toPath(), StandardCharsets.UTF_8).trim();
            TimeZone timeZone = TimeZone.getTimeZone(id);
            // unknown IDs become GMT
            return timeZone.getID().equals(id) && hasReusableCaches(timeZone) ? timeZone : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Must be called after a cache is saved. Only the first time zone with all the
     * reusable caches is kept, as their creation can be interrupted.
     */
    synchronized void setReferenceTimeZoneIfAbsent(TimeZone timeZone) throws IOException {
        if (hasReusableCaches(timeZone) && getReferenceTimeZone() == null) {
            Files.writeString(new File(baseDir, REFERENCE_FILE).toPath(), timeZone.getID(), StandardCharsets.UTF_8);
        }
    }

    private boolean hasReusableCaches(TimeZone timeZone) {
        return REUSABLE_PERIODS.stream().allMatch(period -> hasCache(period, timeZone));
    }

    private boolean hasCache(Class<? extends TimePeriod> period, TimeZone timeZone) {
        File folder = new File(getFolder(timeZone), period.getSimpleName());
        File cacheFile = new File(folder, CACHE_FILE);
        // without the index, each refresh would read all the entries before the visible ones
        if (!cacheFile.isFile() || !new File(folder, UPPER_PERIOD_INDEX_FILE).isFile()) {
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
