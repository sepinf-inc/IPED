package iped.app.timelinegraph;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.TimeZone;

import org.jfree.data.time.Day;
import org.jfree.data.time.FixedMillisecond;
import org.jfree.data.time.Hour;
import org.jfree.data.time.Millisecond;
import org.jfree.data.time.Month;
import org.jfree.data.time.Quarter;
import org.jfree.data.time.Second;
import org.jfree.data.time.TimePeriod;
import org.jfree.data.time.Week;
import org.jfree.data.time.Year;

import iped.app.ui.Messages;
import iped.jfextensions.model.Minute;

public class DateUtil {
    static public String getTimezoneOffsetInformation(TimeZone tz) {
        String timezoneofssetformat = String.format("%02d", (int) tz.getRawOffset() / (int) 3600000);
        timezoneofssetformat += ":";
        timezoneofssetformat += String.format("%02d", (tz.getRawOffset() % 3600000) / 60000);
        return timezoneofssetformat;
    }

    static public int getUpperCalendarField(int calendarField) {
        switch (calendarField) {
            case Calendar.DAY_OF_MONTH:
                return Calendar.MONTH;
            case Calendar.HOUR:
            case Calendar.HOUR_OF_DAY:
                return Calendar.DAY_OF_MONTH;
            case Calendar.MINUTE:
                return Calendar.HOUR;
            case Calendar.SECOND:
                return Calendar.MINUTE;
            case Calendar.MILLISECOND:
                return Calendar.SECOND;
            case Calendar.MONTH:
                return Calendar.YEAR;
            default:
                return calendarField;
        }
    }

    private static final ThreadLocal<SimpleDateFormat> localDateFormat = new ThreadLocal<SimpleDateFormat>() {
        @Override
        protected SimpleDateFormat initialValue() {
            return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssX");
        }
    };

    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    /**
     * Same as the deprecated {@code newLocalDate(year, month, day, hours, minutes,
     * seconds)}: year relative to 1900, local time zone and lenient, out of range
     * values roll over (e.g. day 32 is the first day of the next month).
     */
    public static Date newLocalDate(int yearSince1900, int month, int day, int hours, int minutes, int seconds) {
        return new GregorianCalendar(yearSince1900 + 1900, month, day, hours, minutes, seconds).getTime();
    }

    /** Same as the deprecated {@code newLocalDate(year, month, day)}, see above. */
    public static Date newLocalDate(int yearSince1900, int month, int day) {
        return newLocalDate(yearSince1900, month, day, 0, 0, 0);
    }

    /**
     * Local time zone calendar of the date, to replace the deprecated Date getters
     * (getMonth(), getDate(), getHours()...). Use {@link #localYear(Calendar)}
     * instead of Calendar.YEAR.
     */
    public static Calendar toLocalCalendar(Date date) {
        Calendar c = new GregorianCalendar();
        c.setTime(date);
        return c;
    }

    /**
     * Same as the deprecated Date.getYear() + 1900, which is Calendar.YEAR (for BC
     * dates both return the positive year of the era).
     */
    public static int localYear(Calendar c) {
        return c.get(Calendar.YEAR);
    }

    /**
     * Instant of a date stored in the index, which is in UTC (yyyy-MM-ddTHH:mm:ssZ).
     */
    private static long parseUtcMillis(byte[] b) {
        int year = (b[0] - 48) * 1000 + (b[1] - 48) * 100 + (b[2] - 48) * 10 + (b[3] - 48);
        int month = (b[5] - 48) * 10 + (b[6] - 48);
        int day = (b[8] - 48) * 10 + (b[9] - 48);
        int hour = (b[11] - 48) * 10 + (b[12] - 48);
        int minute = (b[14] - 48) * 10 + (b[15] - 48);
        int second = (b[17] - 48) * 10 + (b[18] - 48);
        Calendar c = new GregorianCalendar(UTC, Locale.ROOT);
        c.clear();
        c.set(year, month - 1, day, hour, minute, second);
        return c.getTimeInMillis();
    }

    public static Date ISO8601DateParse(String timeStr) {
        byte b[] = timeStr.getBytes(StandardCharsets.US_ASCII);
        if (b.length < 19)
            return null;
        return new Date(parseUtcMillis(b));
    }

    /**
     * Formats the date as it is stored in the index, in UTC (yyyy-MM-ddTHH:mm:ssZ).
     */
    public static String ISO8601DateFormatUTC(Date date) {
        Calendar c = new GregorianCalendar(UTC, Locale.ROOT);
        c.setTime(date);
        return String.format(Locale.ROOT, "%04d-%02d-%02dT%02d:%02d:%02dZ", c.get(Calendar.YEAR),
                c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY),
                c.get(Calendar.MINUTE), c.get(Calendar.SECOND));
    }

    static public String getTimePeriodName(Class<? extends TimePeriod> tpclass) {
        return Messages.getString("TimeLineGraph." + tpclass.getSimpleName());
    }

    /**
     * Start of the time period, in the given time zone, that contains a date stored
     * in the index.
     *
     * @param b
     *            the date in UTC, as it is stored (yyyy-MM-ddTHH:mm:ssZ)
     * @param timeZone
     *            time zone whose days, hours, etc. are used
     * @return the start of the period, or null if the date is invalid
     */
    public static Date ISO8601DateParse(Class<? extends TimePeriod> timePeriodClass, byte[] b, TimeZone timeZone) {
        if (b.length < 19)
            return null;
        return getPeriodStart(timePeriodClass, parseUtcMillis(b), timeZone);
    }

    /**
     * Start of the time period, in the given time zone, that contains the instant.
     */
    public static Date getPeriodStart(Class<? extends TimePeriod> timePeriodClass, long time, TimeZone timeZone) {
        if (timePeriodClass == Millisecond.class || timePeriodClass == FixedMillisecond.class) {
            return new Date(time);
        } else if (timePeriodClass == Second.class) {
            return truncate(time, 1000L, timeZone);
        } else if (timePeriodClass == Minute.class) {
            return truncate(time, 60 * 1000L, timeZone);
        } else if (timePeriodClass == Hour.class) {
            return truncate(time, 60 * 60 * 1000L, timeZone);
        }

        Calendar c = newPeriodCalendar(timeZone);
        c.setTimeInMillis(time);

        // First moves to the starting date, then to its midnight: if daylight saving
        // starts at the midnight of the current date, it would become 01:00 and this
        // hour would be kept in the starting date.
        if (timePeriodClass == Week.class) {
            int daysFromWeekStart = (c.get(Calendar.DAY_OF_WEEK) - c.getFirstDayOfWeek() + 7) % 7;
            c.set(Calendar.HOUR_OF_DAY, 12); // exists in all days
            c.add(Calendar.DAY_OF_MONTH, -daysFromWeekStart);
        } else if (timePeriodClass == Month.class) {
            c.set(Calendar.DAY_OF_MONTH, 1);
        } else if (timePeriodClass == Quarter.class) {
            int firstMonth = c.get(Calendar.MONTH) / 3 * 3;
            c.set(Calendar.DAY_OF_MONTH, 1);
            c.set(Calendar.MONTH, firstMonth);
        } else if (timePeriodClass == Year.class) {
            c.set(Calendar.DAY_OF_YEAR, 1);
        } else if (timePeriodClass != Day.class) {
            throw new RuntimeException(timePeriodClass.getName() + " not handled!");
        }
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTime();
    }

    /**
     * Calendar to get the limits of the periods of the chart. When clocks are put
     * back, some local times happen twice, and the usual calendar takes the last
     * one. In this one, the start of an hour is the first one, so that a period that
     * starts at it (a day, if it is midnight) has all its dates. The end of a period
     * is still the last one.
     */
    public static Calendar newPeriodCalendar(TimeZone timeZone) {
        return new GregorianCalendar(timeZone) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void computeTime() {
                super.computeTime();
                time = getFirstHourStart(time, getTimeZone());
            }
        };
    }

    /**
     * @return if the instant is the start of an hour in the local time, the first
     *         instant with the same local time. Otherwise, the given instant
     */
    private static long getFirstHourStart(long time, TimeZone timeZone) {
        int offset = timeZone.getOffset(time);
        if (Math.floorMod(time + offset, 60 * 60 * 1000L) != 0) {
            return time;
        }
        int previousOffset = timeZone.getOffset(time - 24 * 60 * 60 * 1000L);
        long first = time + offset - previousOffset;
        return previousOffset > offset && timeZone.getOffset(first) == previousOffset ? first : time;
    }

    /**
     * If the periods of the dates start at the same instants in both time zones.
     * Hours do when the offsets differ by whole hours and don't change in the middle
     * of an hour, minutes and seconds almost always. Offsets change along the years
     * (e.g. they had seconds in the start of the 20th century), so they are compared
     * only where there are dates.
     *
     * @param days
     *            starts of the days, or of shorter intervals, that have the dates
     */
    public static boolean hasSamePeriods(Class<? extends TimePeriod> timePeriodClass, TimeZone a, TimeZone b,
            Iterable<Long> days) {
        if (a.hasSameRules(b)) {
            return true;
        }
        long unitMillis;
        if (timePeriodClass == Second.class) {
            unitMillis = 1000L;
        } else if (timePeriodClass == Minute.class) {
            unitMillis = 60 * 1000L;
        } else if (timePeriodClass == Hour.class) {
            unitMillis = 60 * 60 * 1000L;
        } else {
            return false; // days and longer periods start at the midnight of each time zone
        }
        final long longestDay = 25 * 60 * 60 * 1000L; // when daylight saving ends
        for (long day : days) {
            if ((a.getOffset(day) - b.getOffset(day)) % unitMillis != 0
                    || (a.getOffset(day + longestDay) - b.getOffset(day + longestDay)) % unitMillis != 0
                    || changesInsideUnit(a, day, day + longestDay, unitMillis)
                    || changesInsideUnit(b, day, day + longestDay, unitMillis)) {
                return false;
            }
        }
        return true;
    }

    /**
     * If the offset changes between the instants, but not at the start of an hour,
     * minute, etc. of the local time.
     */
    private static boolean changesInsideUnit(TimeZone timeZone, long from, long to, long unitMillis) {
        int offset = timeZone.getOffset(to);
        return timeZone.getOffset(from) != offset
                && Math.floorMod(findOffsetChange(timeZone, from, to) + offset, unitMillis) != 0;
    }

    /**
     * Cuts the time to a multiple of the unit in the local time. It uses the offset
     * of that instant, as a local time happens twice when daylight saving ends.
     */
    private static Date truncate(long time, long unitMillis, TimeZone timeZone) {
        int offset = timeZone.getOffset(time);
        long unit = Math.floorDiv(time + offset, unitMillis);
        long start = unit * unitMillis - offset;
        int startOffset = timeZone.getOffset(start);
        if (startOffset != offset && Math.floorDiv(start + startOffset, unitMillis) != unit) {
            // The offset changed after this instant, which is in another hour (e.g. clocks
            // advanced from 02:00 to 02:30): the unit starts at the change.
            start = findOffsetChange(timeZone, start, time);
        }
        return new Date(start);
    }

    /**
     * @return the first instant with the offset of the end of the interval, which
     *         must have a single change of offset
     */
    private static long findOffsetChange(TimeZone timeZone, long from, long to) {
        int offset = timeZone.getOffset(to);
        while (to - from > 1) {
            long middle = from + (to - from) / 2;
            if (timeZone.getOffset(middle) == offset) {
                to = middle;
            } else {
                from = middle;
            }
        }
        return to;
    }

    public static Date ISO8601DateParse(Class<? extends TimePeriod> timePeriodClass, String timeStr, TimeZone timeZone) {
        return ISO8601DateParse(timePeriodClass, timeStr.getBytes(StandardCharsets.US_ASCII), timeZone);
    }

}
