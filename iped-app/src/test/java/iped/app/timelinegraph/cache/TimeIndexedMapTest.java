package iped.app.timelinegraph.cache;

import static org.junit.Assert.assertEquals;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.app.timelinegraph.cache.persistance.CachePersistance;

public class TimeIndexedMapTest {

    private static final String PERIOD = "Minute";
    private static final int ENTRIES = 100;
    private static final int ENTRIES_PER_INDEX_ENTRY = 10;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private TimeIndexedMap map;

    /** Creates a cache whose dates are 1000, 2000, 3000, etc. */
    @Before
    public void createCache() throws IOException {
        map = new TimeIndexedMap(new TimelineCache()) {
            private static final long serialVersionUID = 1L;

            @Override
            CacheTimePeriodEntry loadEntry(DataInputStream dis) throws IOException {
                CacheTimePeriodEntry entry = new CacheTimePeriodEntry();
                entry.date = dis.readLong();
                assertEquals(-1, dis.readInt()); // without events
                return entry;
            }
        };
        TreeMap<Long, Long> index = new TreeMap<>();
        File file = new File(tmp.newFolder(PERIOD), "0");
        try (DataOutputStream dos = new DataOutputStream(new FileOutputStream(file))) {
            dos.writeShort(CachePersistance.COMMITTED);
            dos.writeUTF("UTC");
            dos.writeInt(ENTRIES);
            for (int i = 0; i < ENTRIES; i++) {
                if (i % ENTRIES_PER_INDEX_ENTRY == 0) {
                    index.put(date(i), (long) dos.size());
                    map.getTimelineCache().getCachesIndexes(PERIOD).put((long) dos.size(), i);
                }
                dos.writeLong(date(i));
                dos.writeInt(-1);
            }
        }
        map.setIndexFile(PERIOD, tmp.getRoot());
        map.getMonthIndex().put(PERIOD, index);
    }

    private static long date(int entry) {
        return (entry + 1) * 1000L;
    }

    private void checkRange(int first, int end) throws IOException {
        List<Long> expected = new ArrayList<>();
        for (int i = first; i < end; i++) {
            expected.add(date(i));
        }
        List<Long> dates = new ArrayList<>();
        try (RandomAccessBufferedFileInputStream file = map.getTmpCacheSfis(PERIOD)) {
            Iterator<CacheTimePeriodEntry> it = map.iterator(PERIOD, file, new Date(date(first)), new Date(date(end)));
            while (it.hasNext()) {
                long date = it.next().date;
                if (date >= date(first)) { // it starts at the previous entry of the index
                    dates.add(date);
                }
            }
        }
        assertEquals(expected, dates);
    }

    @Test
    public void rangesAfterTheOnesAlreadyReadHaveAllTheirEntries() throws IOException {
        for (int first = 0; first + 7 < ENTRIES; first += 7) {
            checkRange(first, first + 7);
        }
    }

    @Test
    public void rangesBeforeTheOnesAlreadyReadHaveAllTheirEntries() throws IOException {
        for (int first = ENTRIES - 8; first >= 0; first -= 7) {
            checkRange(first, first + 7);
        }
    }

    @Test
    public void rangeWithOthersAlreadyReadInsideHasAllItsEntries() throws IOException {
        checkRange(12, 25);
        checkRange(41, 44);
        checkRange(18, 33);
        checkRange(60, 75);
        checkRange(0, ENTRIES - 1);
    }
}
