package org.apache.tika.parser.microsoft;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;

/**
 * The extractor of MS Access databases of Tika, with the time of the Date/Time
 * values, which Tika leaves out: it formats them as dates only.
 * <p>
 * This class is in a package of Tika because {@link JackcessExtractor} and the
 * method that formats the dates are only visible there.
 */
public class JackcessDateTimeExtractor extends JackcessExtractor {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

    public JackcessDateTimeExtractor(Metadata metadata, ParseContext context) {
        super(metadata, context, Locale.ROOT);
    }

    @Override
    String formatShortDateTime(Date date) {
        if (date == null) {
            return null;
        }
        // Jackcess builds the date with the offset that java.util.TimeZone gives to the
        // default time zone. The same offset is used to get the stored value back:
        // java.time has other offsets for old dates (local mean time), and the
        // time only values are stored with the date 1899-12-30.
        long time = date.getTime();
        long localTime = time + TimeZone.getDefault().getOffset(time);
        LocalDateTime dateTime = LocalDateTime.ofEpochSecond(Math.floorDiv(localTime, 1000), 0, ZoneOffset.UTC);
        // most of the values are plain dates
        if (dateTime.toLocalTime().equals(LocalTime.MIDNIGHT)) {
            return DATE.format(dateTime);
        }
        return DATE_TIME.format(dateTime);
    }

}
