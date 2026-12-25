package iped.app.timelinegraph;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

import java.time.Instant;
import java.util.Date;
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
    public void changingTheZoneChangesTheDay() {
        String stored = "2020-06-15T02:30:00Z";
        assertNotEquals(DateUtil.ISO8601DateParse(Day.class, stored, TimeZone.getTimeZone("UTC")),
                DateUtil.ISO8601DateParse(Day.class, stored, TimeZone.getTimeZone("America/Sao_Paulo")));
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
