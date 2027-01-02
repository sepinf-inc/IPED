package iped.app.timelinegraph.popups;

import static org.junit.Assert.assertEquals;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import org.jfree.data.time.Day;
import org.jfree.data.time.Hour;
import org.jfree.data.time.Minute;
import org.jfree.data.time.Month;
import org.jfree.data.time.Quarter;
import org.jfree.data.time.RegularTimePeriod;
import org.jfree.data.time.Second;
import org.jfree.data.time.TimeTableXYDataset;
import org.jfree.data.time.Week;
import org.jfree.data.time.Year;
import org.junit.Test;

public class DataItemPopupMenuTest {

    private static final int BARS = 5;

    @Test
    public void periodOfABarHasOnlyThatBar() {
        for (String zone : Arrays.asList("UTC", "America/Sao_Paulo", "Asia/Kolkata")) {
            for (Class<? extends RegularTimePeriod> unit : Arrays.asList(Second.class, Minute.class, Hour.class, Day.class, Week.class, Month.class, Quarter.class, Year.class)) {
                assertOnlyTheBar(unit, "2026-01-30T22:58:58Z", TimeZone.getTimeZone(zone));
            }
        }
    }

    @Test
    public void daysWithoutTwentyFourHours() {
        TimeZone zone = TimeZone.getTimeZone("America/New_York");
        // the days of 23 and of 25 hours are in the middle of the bars
        assertOnlyTheBar(Day.class, "2026-03-06T12:00:00Z", zone);
        assertOnlyTheBar(Day.class, "2026-10-30T12:00:00Z", zone);
    }

    private static void assertOnlyTheBar(Class<? extends RegularTimePeriod> unit, String first, TimeZone zone) {
        TimeTableXYDataset dataset = new TimeTableXYDataset(zone);
        RegularTimePeriod period = RegularTimePeriod.createInstance(unit, Date.from(Instant.parse(first)), zone, Locale.ENGLISH);
        for (int i = 0; i < BARS; i++) {
            period.peg(Calendar.getInstance(zone));
            dataset.add(period, 1, "event");
            period = period.next();
        }

        for (int bar = 0; bar < BARS; bar++) {
            Date[] interval = DataItemPopupMenu.getBarPeriod(dataset, 0, bar);
            // same comparison of HighlightWorker
            List<Integer> inside = new ArrayList<>();
            for (int i = 0; i < BARS; i++) {
                long start = dataset.getStartX(0, i).longValue();
                if (start >= interval[0].getTime() && start <= interval[1].getTime()) {
                    inside.add(i);
                }
            }
            assertEquals(unit.getSimpleName() + " " + zone.getID(), Arrays.asList(bar), inside);
        }
    }
}
