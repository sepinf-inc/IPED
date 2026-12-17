package iped.utils;

import java.text.DateFormat;
import java.text.DateFormatSymbols;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

import javax.xml.datatype.DatatypeConfigurationException;
import javax.xml.datatype.DatatypeFactory;

import org.apache.tika.utils.DateUtils;

public class DateUtil {

    public static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    public static final TimeZone MIDDAY = TimeZone.getTimeZone("GMT-12:00");

    private static final DatatypeFactory datatypeFactory;

    static {
        try {
            datatypeFactory = DatatypeFactory.newInstance();
        } catch (DatatypeConfigurationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final Pattern datePattern = Pattern.compile("\\d{4}([-:]\\d{2}){2}[T ](\\d{2}:){2}\\d{2}");

    private static final DateUtil INSTANCE = new DateUtil();

    private static DateFormat createDateFormat(String format, TimeZone timezone) {
        final SimpleDateFormat sdf = new SimpleDateFormat(format, new DateFormatSymbols(Locale.US));
        if (timezone != null) {
            sdf.setTimeZone(timezone);
        }
        return sdf;
    }

    /**
     * So we can return Date objects for these, this is the list (in preference
     * order) of the various ISO-8601 variants that we try when processing a date
     * based property.
     */
    private final List<DateFormat> iso8601InputFormats = loadDateFormats();

    private List<DateFormat> loadDateFormats() {
        List<DateFormat> dateFormats = new ArrayList<>();
        // yyyy-mm-ddThh...
        dateFormats.add(createDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", UTC)); // UTC/Zulu
        dateFormats.add(createDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", null)); // With timezone
        dateFormats.add(createDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSX", null));// With timezone
        dateFormats.add(createDateFormat("yyyy-MM-dd'T'HH:mm:ss", null)); // Without timezone
        // yyyy-mm-dd hh...
        dateFormats.add(createDateFormat("yyyy-MM-dd' 'HH:mm:ss'Z'", UTC)); // UTC/Zulu
        dateFormats.add(createDateFormat("yyyy-MM-dd' 'HH:mm:ssZ", null)); // With timezone
        dateFormats.add(createDateFormat("yyyy-MM-dd' 'HH:mm:ss", null)); // Without timezone
        dateFormats.add(createDateFormat("yyyy:MM:dd' 'HH:mm:ss", null)); // Without timezone
        // Date without time, set to Midday UTC
        dateFormats.add(createDateFormat("yyyy-MM-dd", MIDDAY)); // Normal date format
        dateFormats.add(createDateFormat("yyyy:MM:dd", MIDDAY)); // Image (IPTC/EXIF) format

        return dateFormats;
    }

    /**
     * Tries to parse the date string; returns null if no parse was possible.
     *
     * This is not thread safe! Wrap in synchronized or create new {@link DateUtils}
     * for each class.
     *
     * @param dateString
     * @return
     */
    public Date tryToParse(String dateString) {
        // Java doesn't like timezones in the form ss+hh:mm
        // It only likes the hhmm form, without the colon
        int n = dateString.length();
        if (dateString.charAt(n - 3) == ':' && (dateString.charAt(n - 6) == '+' || dateString.charAt(n - 6) == '-')) {
            dateString = dateString.substring(0, n - 3) + dateString.substring(n - 2);
        }

        for (DateFormat df : iso8601InputFormats) {
            try {
                return df.parse(dateString);
            } catch (java.text.ParseException e) {

            }
        }
        return null;
    }

    /**
     * Thread-safe method internally synchronized
     * 
     * @param val
     * @return
     */
    /**
     * Parses a xsd:dateTime (e.g. 2023-05-01T10:20:30.123-03:00) like the former
     * javax.xml.bind.DatatypeConverter.parseDateTime(): without time zone, the
     * default one is used.
     */
    public static Date parseXsdDateTime(String dateTime) {
        return datatypeFactory.newXMLGregorianCalendar(dateTime.trim()).toGregorianCalendar().getTime();
    }

    public static Date tryToParseDate(String val) {
        if (datePattern.matcher(val).find()) {
            synchronized (INSTANCE) {
                return INSTANCE.tryToParse(val);
            }
        } else
            return null;
    }

    // Thread local variable
    private static final ThreadLocal<DateFormat> threadLocal = new ThreadLocal<DateFormat>() {
        @Override
        protected DateFormat initialValue() {
            SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'"); //$NON-NLS-1$
            df.setTimeZone(UTC);
            return df;
        }
    };

    public static String dateToString(Date date) {
        return threadLocal.get().format(date);
    }

    public static Date stringToDate(String date) throws ParseException {
        return threadLocal.get().parse(date);
    }

    static Pattern pattern = null;

    public static Pattern getDateStrPattern(){
        if(pattern==null) {
            String patternStr = "(\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[1-2][0-9]|3[0-1])(\\s|T)([0-1][0-9]|2[0-3])\\:([0-5][0-9])\\:([0-5][0-9])Z?)"
                    + "|((Mon|Tue|Wed|Thu|Fri|Sat|Sun)\\s(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\s(0[1-9]|[1-2][0-9]|3[0-1])\\s([0-1][0-9]|2[0-3])\\:([0-5][0-9])\\:(([0-5][0-9])Z?)\\s\\d{4})";
            pattern = Pattern.compile(patternStr);
            //pattern = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})[T\\s](\\d{2})\\:(\\d{2})\\:(\\d{2})[Z(\\+(\\d{2})\\:(\\d{2}))]");
        }
        return pattern;
    }

}
