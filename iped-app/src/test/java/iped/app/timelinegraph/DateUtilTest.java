package iped.app.timelinegraph;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import org.jfree.data.time.Day;
import org.jfree.data.time.Hour;
import org.jfree.data.time.Month;
import org.jfree.data.time.Quarter;
import org.jfree.data.time.Second;
import org.jfree.data.time.TimePeriod;
import org.jfree.data.time.Week;
import org.jfree.data.time.Year;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.jfextensions.model.Minute;

public class DateUtilTest {

    private TimeZone defaultZone;

    @Before
    public void changeDefaultZone() {
        // no result depends on the time zone of the computer
        defaultZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));
    }

    @After
    public void restoreDefaultZone() {
        TimeZone.setDefault(defaultZone);
    }

    private static void check(String expectedUtc, Class<? extends TimePeriod> period, String storedUtc, String zone) {
        Date date = DateUtil.ISO8601DateParse(period, storedUtc, TimeZone.getTimeZone(zone));
        assertEquals(period.getSimpleName() + " " + zone, Instant.parse(expectedUtc), date.toInstant());
    }

    @Test
    public void daysAreTheOnesOfTheGivenZone() {
        check("2020-06-14T03:00:00Z", Day.class, "2020-06-15T02:30:00Z", "America/Sao_Paulo");
        check("2020-06-15T00:00:00Z", Day.class, "2020-06-15T02:30:00Z", "UTC");
        check("2020-06-15T15:00:00Z", Day.class, "2020-06-15T23:30:00Z", "Asia/Tokyo");
    }

    @Test
    public void hoursAfterMidnightEastOfUtc() {
        // 08:30 in Tokyo and 01:30 in Berlin, of the next day
        check("2020-06-15T23:00:00Z", Hour.class, "2020-06-15T23:30:00Z", "Asia/Tokyo");
        check("2020-06-15T23:00:00Z", Hour.class, "2020-06-15T23:30:00Z", "Europe/Berlin");
    }

    @Test
    public void zonesWithMinutesInTheOffset() {
        // 05:45 in Kolkata
        check("2020-06-14T23:30:00Z", Hour.class, "2020-06-15T00:15:00Z", "Asia/Kolkata");
        check("2020-06-15T00:15:00Z", Minute.class, "2020-06-15T00:15:42Z", "Asia/Kolkata");
        check("2020-06-15T00:15:42Z", Second.class, "2020-06-15T00:15:42Z", "Asia/Kolkata");
    }

    @Test
    public void daylightSavingIsUsed() {
        check("2020-06-14T22:00:00Z", Day.class, "2020-06-14T22:30:00Z", "Europe/Berlin");
        check("2020-01-13T23:00:00Z", Day.class, "2020-01-14T22:30:00Z", "Europe/Berlin");
    }

    @Test
    public void hourThatHappensTwiceKeepsBothInstants() {
        check("2020-10-25T00:00:00Z", Hour.class, "2020-10-25T00:30:00Z", "Europe/Berlin");
        check("2020-10-25T01:00:00Z", Hour.class, "2020-10-25T01:30:00Z", "Europe/Berlin");
    }

    @Test
    public void longerPeriods() {
        // still 2019 in Sao Paulo
        check("2019-12-01T03:00:00Z", Month.class, "2020-01-01T02:00:00Z", "America/Sao_Paulo");
        check("2019-10-01T03:00:00Z", Quarter.class, "2020-01-01T02:00:00Z", "America/Sao_Paulo");
        check("2020-01-01T00:00:00Z", Year.class, "2020-12-31T23:59:59Z", "UTC");
        check("2019-07-01T00:00:00Z", Quarter.class, "2019-08-31T10:00:00Z", "UTC");
    }

    @Test
    public void weekIsTheOneOfTheChart() {
        TimeZone zone = TimeZone.getTimeZone("America/Sao_Paulo");
        for (String stored : new String[] { "2018-12-31T12:00:00Z", "2021-01-02T12:00:00Z", "2020-06-15T02:30:00Z" }) {
            java.util.Calendar calendar = java.util.Calendar.getInstance(zone);
            Week week = new Week(Date.from(Instant.parse(stored)), calendar);
            assertEquals(stored, week.getFirstMillisecond(), DateUtil.ISO8601DateParse(Week.class, stored, zone).getTime());
        }
    }

    @Test
    public void weekWithDayStartingAfterMidnight() {
        // daylight saving started at the midnight of 2018-11-04, the last day of this week
        Locale defaultLocale = Locale.getDefault();
        Locale.setDefault(Locale.UK);
        try {
            check("2018-10-29T03:00:00Z", Week.class, "2018-10-30T12:00:00Z", "America/Sao_Paulo");
            check("2018-10-29T03:00:00Z", Week.class, "2018-11-04T12:00:00Z", "America/Sao_Paulo");
            check("2018-11-05T02:00:00Z", Week.class, "2018-11-05T12:00:00Z", "America/Sao_Paulo");
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    public void changingTheZoneChangesTheDay() {
        String stored = "2020-06-15T02:30:00Z";
        assertNotEquals(DateUtil.ISO8601DateParse(Day.class, stored, TimeZone.getTimeZone("UTC")),
                DateUtil.ISO8601DateParse(Day.class, stored, TimeZone.getTimeZone("America/Sao_Paulo")));
    }

    private static boolean same(Class<? extends TimePeriod> period, String zoneA, String zoneB, String... days) {
        List<Long> starts = new ArrayList<>();
        for (String day : days) {
            starts.add(Instant.parse(day + "T00:00:00Z").toEpochMilli());
        }
        return DateUtil.hasSamePeriods(period, TimeZone.getTimeZone(zoneA), TimeZone.getTimeZone(zoneB), starts);
    }

    @Test
    public void hoursAreTheSameIfOffsetsDifferByWholeHours() {
        assertTrue(same(Hour.class, "America/Sao_Paulo", "Asia/Tokyo", "2015-03-22", "2020-06-15"));
        assertTrue(same(Hour.class, "Europe/Berlin", "UTC", "2020-03-29", "2020-10-25"));
        assertFalse(same(Hour.class, "UTC", "Asia/Kolkata", "2020-06-15"));
        assertFalse(same(Hour.class, "Asia/Kolkata", "Asia/Kathmandu", "2020-06-15"));
        assertTrue(same(Minute.class, "UTC", "Asia/Kathmandu", "2020-06-15"));
    }

    @Test
    public void oldOffsetsWithSeconds() {
        // -03:06:28 in Sao Paulo until 1914
        assertFalse(same(Hour.class, "America/Sao_Paulo", "UTC", "2020-06-15", "1904-01-01"));
        assertFalse(same(Minute.class, "America/Sao_Paulo", "UTC", "2020-06-15", "1904-01-01"));
        assertTrue(same(Second.class, "America/Sao_Paulo", "UTC", "2020-06-15", "1904-01-01"));
    }

    @Test
    public void daysAreTheSameOnlyWithTheSameRules() {
        assertFalse(same(Day.class, "America/Sao_Paulo", "UTC", "2020-06-15"));
        assertTrue(same(Day.class, "Japan", "Asia/Tokyo", "2020-06-15"));
    }

    @Test
    public void samePeriodsHaveTheSameStarts() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        String[] days = { "1904-01-01", "1942-02-10", "1970-01-01", "2018-11-04", "2020-04-05", "2020-10-25" };
        int equal = 0;
        for (String id : TimeZone.getAvailableIDs()) {
            TimeZone zone = TimeZone.getTimeZone(id);
            for (String day : days) {
                for (Class<? extends TimePeriod> period : List.of(Hour.class, Minute.class, Second.class)) {
                    if (same(period, "UTC", id, day)) {
                        equal++;
                        for (int minute = 0; minute < 24 * 60; minute += 7) {
                            String stored = String.format("%sT%02d:%02d:13Z", day, minute / 60, minute % 60);
                            assertEquals(id + " " + stored, DateUtil.ISO8601DateParse(period, stored, utc),
                                    DateUtil.ISO8601DateParse(period, stored, zone));
                        }
                    }
                }
            }
        }
        assertTrue(equal > 0);
    }

    @Test
    public void storedTextIsReadAndWrittenInUtc() {
        for (String stored : new String[] { "2020-01-15T12:34:56Z", "2020-07-15T12:34:56Z", "1970-01-01T00:00:00Z" }) {
            Date date = DateUtil.ISO8601DateParse(stored);
            assertEquals(Instant.parse(stored), date.toInstant());
            assertEquals(stored, DateUtil.ISO8601DateFormatUTC(date));
        }
        assertNull(DateUtil.ISO8601DateParse(""));
    }
}
