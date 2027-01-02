package iped.app.timelinegraph.cache.persistance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class UpperPeriodIndexWriterTest {

    private static final TimeZone TOKYO = TimeZone.getTimeZone("Asia/Tokyo");
    private static final long HOUR = 60 * 60 * 1000L;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private TimeZone defaultZone;

    @Before
    public void changeDefaultZone() {
        defaultZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @After
    public void restoreDefaultZone() {
        TimeZone.setDefault(defaultZone);
    }

    private static long millis(String instant) {
        return Instant.parse(instant).toEpochMilli();
    }

    /**
     * Index of entries separated by the same interval. The position of an entry is
     * its number.
     */
    private TreeMap<Long, Long> createIndex(String period, long start, long interval, int entries, int events)
            throws IOException {
        File file = tmp.newFile();
        try (UpperPeriodIndexWriter writer = new UpperPeriodIndexWriter(new FileOutputStream(file), period, TOKYO)) {
            for (int i = 0; i < entries; i++) {
                writer.add(start + i * interval, events, i, i);
            }
        }
        TreeMap<Long, Long> index = new TreeMap<>();
        Map<Long, Integer> entryIndexes = new HashMap<>();
        CacheFolders.loadUpperPeriodIndex(file, index, entryIndexes);
        for (long position : index.values()) {
            assertEquals(position, entryIndexes.get(position).longValue());
        }
        return index;
    }

    @Test
    public void rangeStartingInTheMiddleOfADayHasThisDay() throws IOException {
        TreeMap<Long, Long> index = createIndex("Day", millis("2020-06-13T15:00:00Z"), 24 * HOUR, 5, 1);
        // the day 15 in Tokyo started at 2020-06-14T15:00Z
        assertEquals(1, index.floorEntry(millis("2020-06-15T03:00:00Z")).getValue().longValue());
    }

    @Test
    public void thereIsOneEntryForEachDayOfTheTimeZone() throws IOException {
        TreeMap<Long, Long> index = createIndex("Hour", millis("2020-06-14T15:00:00Z"), HOUR, 72, 1);
        assertEquals(Map.of(millis("2020-06-14T15:00:00Z"), 0L, millis("2020-06-15T15:00:00Z"), 24L,
                millis("2020-06-16T15:00:00Z"), 48L), index);
    }

    @Test
    public void noEntryIsSkippedInAnHourWithManyEvents() throws IOException {
        long start = millis("2020-06-15T00:00:00Z");
        int events = 10;
        TreeMap<Long, Long> index = createIndex("Second", start, 1000, 3600, events);
        assertTrue(index.size() > 1);
        for (int second = 0; second < 3600; second++) {
            long position = index.floorEntry(start + second * 1000 + 500).getValue();
            assertTrue("starts at " + position + " for " + second, position <= second);
            assertTrue((second - position) * events <= UpperPeriodIndexWriter.MAX_EVENTS);
        }
    }
}
