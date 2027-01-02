package iped.app.timelinegraph.cache.persistance;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Date;
import java.util.TimeZone;

import org.jfree.data.time.Day;
import org.jfree.data.time.Hour;
import org.jfree.data.time.TimePeriod;

import iped.app.timelinegraph.DateUtil;

/**
 * Writes the index used to find the first entry of a date range in a cache file
 * without reading the previous ones. It has the first entry of each day, or of
 * each hour for minutes and seconds, in the time zone of the cache. Days or
 * hours with many events have other entries too.
 */
class UpperPeriodIndexWriter implements Closeable {

    static final int MAX_EVENTS = 4000;

    private final DataOutputStream out;
    private final Class<? extends TimePeriod> upperPeriodClass;
    private final TimeZone timeZone;

    private Date lastUpperPeriod;
    private int eventCount;

    UpperPeriodIndexWriter(OutputStream out, String periodName, TimeZone timeZone) {
        this.out = new DataOutputStream(new BufferedOutputStream(out));
        this.upperPeriodClass = periodName.contains("Minute") || periodName.contains("Second") ? Hour.class : Day.class;
        this.timeZone = timeZone;
    }

    /**
     * Must be called for all the entries of the cache, in the order of their dates.
     *
     * @param date
     *            start of the period of the entry
     * @param events
     *            number of event types of the entry
     * @param position
     *            position of the entry in the cache file
     * @param entryIndex
     *            number of entries before it
     */
    void add(long date, int events, long position, int entryIndex) throws IOException {
        eventCount += events;
        Date upperPeriod = DateUtil.getPeriodStart(upperPeriodClass, date, timeZone);
        if (!upperPeriod.equals(lastUpperPeriod) || eventCount > MAX_EVENTS) {
            lastUpperPeriod = upperPeriod;
            eventCount = 0;

            // The date of the entry itself: the start of its day or hour would be the same
            // for all the index entries of it, and only the last one would be used.
            out.writeLong(date);
            out.writeLong(position);
            out.writeInt(entryIndex);
        }
    }

    @Override
    public void close() throws IOException {
        out.close();
    }
}
