package iped.app.timelinegraph;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;

import java.time.Instant;
import java.time.zone.ZoneOffsetTransition;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jfree.data.time.Day;
import org.jfree.data.time.Hour;
import org.jfree.data.time.Month;
import org.jfree.data.time.Second;
import org.jfree.data.time.TimePeriod;
import org.jfree.data.time.Week;
import org.junit.Test;

import iped.jfextensions.model.Minute;

public class IpedDateAxisTest {

    private final IpedDateAxis axis = new IpedDateAxis("Date", null);

    private void check(String expectedStart, String expectedEnd, Class<? extends TimePeriod> periodClass,
            String date) {
        TimePeriod period = axis.getDateOnConfiguredTimePeriod(periodClass, Date.from(Instant.parse(date)));
        assertEquals(periodClass.getSimpleName(), Instant.parse(expectedStart), period.getStart().toInstant());
        assertEquals(periodClass.getSimpleName(), Instant.parse(expectedEnd).minusMillis(1),
                period.getEnd().toInstant());
    }

    @Test
    public void periodsUseTheTimeZoneOfTheAxis() {
        axis.setTimeZone(TimeZone.getTimeZone("UTC"));
        check("2020-06-15T00:00:00Z", "2020-06-16T00:00:00Z", Day.class, "2020-06-15T03:00:00Z");
        axis.setTimeZone(TimeZone.getTimeZone("Asia/Tokyo"));
        check("2020-06-14T15:00:00Z", "2020-06-15T15:00:00Z", Day.class, "2020-06-15T03:00:00Z");
    }

    @Test
    public void newTimeZoneIsUsedIfItChangesWhileAPeriodIsCreated() {
        TimeZone tokyo = TimeZone.getTimeZone("Asia/Tokyo");
        AtomicBoolean changeNow = new AtomicBoolean();
        IpedDateAxis axis = new IpedDateAxis("Date", null) {
            @Override
            public TimeZone getTimeZone() {
                TimeZone current = super.getTimeZone();
                if (changeNow != null && changeNow.getAndSet(false)) {
                    setTimeZone(tokyo); // as the user would do while a dataset is created in another thread
                }
                return current;
            }
        };
        axis.setTimeZone(TimeZone.getTimeZone("UTC"));
        Date date = Date.from(Instant.parse("2020-06-15T03:00:00Z"));

        changeNow.set(true);
        axis.getDateOnConfiguredTimePeriod(Day.class, date);
        if (changeNow.getAndSet(false)) { // the time zone was not read
            axis.setTimeZone(tokyo);
        }

        assertEquals(Instant.parse("2020-06-14T15:00:00Z"),
                axis.getDateOnConfiguredTimePeriod(Day.class, date).getStart().toInstant());
    }

    @Test
    public void midnightThatHappensTwice() {
        // from 01:00 to 00:00 in Havana, in a Sunday that is the first day of the month
        Locale defaultLocale = Locale.getDefault();
        Locale.setDefault(Locale.US);
        try {
            axis.setTimeZone(TimeZone.getTimeZone("America/Havana"));
            for (String date : new String[] { "2020-11-01T04:30:00Z", "2020-11-01T05:30:00Z" }) {
                check("2020-11-01T04:00:00Z", "2020-11-02T05:00:00Z", Day.class, date);
                check("2020-11-01T04:00:00Z", "2020-11-08T05:00:00Z", Week.class, date);
                check("2020-11-01T04:00:00Z", "2020-12-01T05:00:00Z", Month.class, date);
            }
            check("2020-11-01T04:00:00Z", "2020-11-01T05:00:00Z", Hour.class, "2020-11-01T04:30:00Z");
            check("2020-11-01T05:00:00Z", "2020-11-01T06:00:00Z", Hour.class, "2020-11-01T05:30:00Z");
            check("2020-10-31T04:00:00Z", "2020-11-01T04:00:00Z", Day.class, "2020-11-01T03:30:00Z");
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    public void hoursThatHappenTwiceAreSeparatePeriods() {
        axis.setTimeZone(TimeZone.getTimeZone("Europe/Berlin"));
        for (String hour : new String[] { "2020-10-24T23:", "2020-10-25T00:", "2020-10-25T01:", "2020-10-25T02:" }) {
            Instant start = Instant.parse(hour + "00:00Z");
            check(start.toString(), start.plusSeconds(3600).toString(), Hour.class, hour + "00:00Z");
            check(start.toString(), start.plusSeconds(3600).toString(), Hour.class, hour + "30:00Z");
        }
        assertNotEquals(period(Hour.class, "2020-10-25T00:30:00Z"), period(Hour.class, "2020-10-25T01:30:00Z"));
        assertEquals(period(Hour.class, "2020-10-25T00:10:00Z"), period(Hour.class, "2020-10-25T00:30:00Z"));
    }

    @Test
    public void hoursAreCutWhenTheClocksChangeInTheMiddleOfThem() {
        // from 02:00 to 01:30
        axis.setTimeZone(TimeZone.getTimeZone("Australia/Lord_Howe"));
        check("2020-04-04T14:00:00Z", "2020-04-04T15:00:00Z", Hour.class, "2020-04-04T14:45:00Z");
        check("2020-04-04T15:00:00Z", "2020-04-04T15:30:00Z", Hour.class, "2020-04-04T15:10:00Z");
        check("2020-04-04T15:30:00Z", "2020-04-04T16:30:00Z", Hour.class, "2020-04-04T15:45:00Z");
        // from 00:01 to 01:01
        axis.setTimeZone(TimeZone.getTimeZone("America/Goose_Bay"));
        check("2010-03-14T04:00:00Z", "2010-03-14T04:01:00Z", Hour.class, "2010-03-14T04:00:30Z");
        check("2010-03-14T04:01:00Z", "2010-03-14T05:00:00Z", Hour.class, "2010-03-14T04:30:00Z");
    }

    @Test
    public void minutesAndSecondsThatHappenTwiceAreSeparatePeriods() {
        // from 00:00 to 23:00 of the previous day
        axis.setTimeZone(TimeZone.getTimeZone("America/Sao_Paulo"));
        for (String hour : new String[] { "2018-02-18T00:", "2018-02-18T01:", "2018-02-18T02:", "2018-02-18T03:" }) {
            for (String minute : new String[] { "00", "20", "59" }) {
                Instant start = Instant.parse(hour + minute + ":00Z");
                String date = hour + minute + ":10Z";
                check(start.toString(), start.plusSeconds(60).toString(), Minute.class, date);
                check(date, start.plusSeconds(11).toString(), Second.class, date);
                check(start.toString(), start.plusSeconds(1).toString(), Second.class, start.toString());
            }
        }
        for (Class<? extends TimePeriod> periodClass : List.of(Minute.class, Second.class)) {
            TimePeriod first = period(periodClass, "2018-02-18T01:20:10.100Z");
            TimePeriod second = period(periodClass, "2018-02-18T02:20:10.100Z");
            assertNotEquals(first, second);
            // the dataset adds the events of equal periods
            assertEquals(first, period(periodClass, "2018-02-18T01:20:10.900Z"));
            assertEquals(second, period(periodClass, "2018-02-18T02:20:10.900Z"));
        }
    }

    private TimePeriod period(Class<? extends TimePeriod> periodClass, String date) {
        return axis.getDateOnConfiguredTimePeriod(periodClass, Date.from(Instant.parse(date)));
    }

    /**
     * The filters use the limits of the periods, so they must have all the dates
     * that are counted in them.
     */
    @Test
    public void periodsHaveAllTheirDates() {
        for (String id : TimeZone.getAvailableIDs()) {
            TimeZone zone = TimeZone.getTimeZone(id);
            axis.setTimeZone(zone);
            for (ZoneOffsetTransition t : zone.toZoneId().getRules().getTransitions()) {
                if (t.getInstant().isBefore(Instant.parse("1970-01-01T00:00:00Z"))) {
                    continue;
                }
                for (int minute = -26 * 60; minute <= 26 * 60; minute += 30) {
                    Date date = Date.from(t.getInstant().plusSeconds(minute * 60 + 13));
                    for (Class<? extends TimePeriod> periodClass : List.of(Day.class, Week.class, Month.class)) {
                        TimePeriod period = checkHasDate(id, periodClass, date);
                        assertEquals(period.getStart(), DateUtil.getPeriodStart(periodClass, date.getTime(), zone));
                    }
                    for (Class<? extends TimePeriod> periodClass : List.of(Minute.class, Second.class)) {
                        TimePeriod period = checkHasDate(id, periodClass, date);
                        assertEquals(period.getStart(), DateUtil.getPeriodStart(periodClass, date.getTime(), zone));
                        long length = period.getEnd().getTime() - period.getStart().getTime() + 1;
                        if (periodClass == Second.class) {
                            assertEquals(id + " " + date.toInstant(), 1000, length);
                        } else if (t.getDuration().getSeconds() % 60 == 0) { // otherwise, a minute is cut
                            assertEquals(id + " " + date.toInstant(), 60000, length);
                        }
                    }
                    TimePeriod hour = checkHasDate(id, Hour.class, date);
                    String msg = id + " " + date.toInstant();
                    assertEquals(msg, hour.getStart(), DateUtil.getPeriodStart(Hour.class, date.getTime(), zone));
                    // neighbor periods don't overlap
                    Date previous = new Date(hour.getStart().getTime() - 1);
                    assertEquals(msg, previous, axis.getDateOnConfiguredTimePeriod(Hour.class, previous).getEnd());
                }
            }
        }
    }

    private TimePeriod checkHasDate(String id, Class<? extends TimePeriod> periodClass, Date date) {
        TimePeriod period = axis.getDateOnConfiguredTimePeriod(periodClass, date);
        String msg = id + " " + date.toInstant() + " " + period;
        assertFalse(msg, period.getStart().after(date));
        assertFalse(msg, period.getEnd().before(date));
        return period;
    }
}
