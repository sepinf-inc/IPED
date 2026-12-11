package iped.parsers.database;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.dbf.DBFParser;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;

public class DBFCodePageParserTest {

    private static final Charset CP850 = Charset.forName("IBM850");
    private static final Charset CP1252 = Charset.forName("windows-1252");

    /**
     * Builds a dBase III table of character columns.
     *
     * @param languageDriver
     *            code page id of the header, 0 for none
     * @param lengths
     *            length of each column
     * @param marker
     *            first byte of the records
     */
    private static byte[] dbf(int languageDriver, int[] lengths, int marker, Charset charset, String[]... rows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int headerLength = 32 + 32 * lengths.length + 1;
        int recordLength = 1 + Arrays.stream(lengths).sum();
        byte[] header = new byte[32];
        header[0] = 3;
        header[1] = 120;
        header[2] = 5;
        header[3] = 17;
        header[4] = (byte) rows.length;
        header[8] = (byte) headerLength;
        header[9] = (byte) (headerLength >> 8);
        header[10] = (byte) recordLength;
        header[11] = (byte) (recordLength >> 8);
        header[29] = (byte) languageDriver;
        out.writeBytes(header);
        for (int i = 0; i < lengths.length; i++) {
            byte[] column = new byte[32];
            byte[] name = ("COL" + i).getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(name, 0, column, 0, name.length);
            column[11] = 'C';
            column[16] = (byte) lengths[i];
            // the high byte of the length of a character column
            column[17] = (byte) (lengths[i] >> 8);
            out.writeBytes(column);
        }
        out.write(0x0D);
        for (String[] row : rows) {
            out.write(marker);
            for (int i = 0; i < lengths.length; i++) {
                byte[] cell = new byte[lengths[i]];
                Arrays.fill(cell, (byte) ' ');
                byte[] value = row[i].getBytes(charset);
                System.arraycopy(value, 0, cell, 0, value.length);
                out.writeBytes(cell);
            }
        }
        out.write(0x1A);
        return out.toByteArray();
    }

    private static String parse(byte[] dbf, ParseContext context) throws Exception {
        BodyContentHandler handler = new BodyContentHandler(-1);
        try (TikaInputStream stream = TikaInputStream.get(dbf)) {
            new DBFCodePageParser().parse(stream, handler, new Metadata(), context);
        }
        return handler.toString();
    }

    private static String parse(byte[] dbf) throws Exception {
        return parse(dbf, new ParseContext());
    }

    private static String[][] accentedRows() {
        // enough text for the charset detection of Tika, which needs more than 20 bytes
        return new String[][] { { "informação", "plain text of the first row" }, { "coração", "plain text of the second row" } };
    }

    @Test
    public void testCodePageOfTheHeader() throws Exception {
        String text = parse(dbf(0x02, new int[] { 20, 40 }, ' ', CP850, accentedRows()));
        assertTrue(text, text.contains("informação"));
        assertTrue(text, text.contains("coração"));

        text = parse(dbf(0x03, new int[] { 20, 40 }, ' ', CP1252, accentedRows()));
        assertTrue(text, text.contains("informação"));
    }

    @Test
    public void testOtherCodePages() throws Exception {
        String[][] rows = { { "Привет", "plain text of the first row" }, { "мир", "plain text of the second row" } };
        String text = parse(dbf(0x65, new int[] { 20, 40 }, ' ', Charset.forName("IBM866"), rows));
        assertTrue(text, text.contains("Привет"));
        text = parse(dbf(0xC9, new int[] { 20, 40 }, ' ', Charset.forName("windows-1251"), rows));
        assertTrue(text, text.contains("Привет"));
        text = parse(dbf(0x01, new int[] { 20, 40 }, ' ', Charset.forName("IBM437"), accentedRows()[1], accentedRows()[1]));
        assertTrue(text, text.contains("coraç"));
    }

    @Test
    public void testDetectorOfTheContextIsRestored() throws Exception {
        ParseContext context = new ParseContext();
        EncodingDetector detector = (tis, metadata, parseContext) -> Collections.emptyList();
        context.set(EncodingDetector.class, detector);
        String text = parse(dbf(0x02, new int[] { 20, 40 }, ' ', CP850, accentedRows()), context);
        assertTrue(text, text.contains("informação"));
        assertSame(detector, context.get(EncodingDetector.class));
    }

    @Test
    public void testFile() throws Exception {
        BodyContentHandler handler = new BodyContentHandler(-1);
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = TikaInputStream
                .get(Thread.currentThread().getContextClassLoader().getResourceAsStream("test-files/test_dbf.dbf"))) {
            new DBFCodePageParser().parse(stream, handler, metadata, new ParseContext());
        }
        String text = handler.toString();
        for (String value : new String[] { "Kauai Dive", "4-976", "Sugarloaf", "Kapaa", "94766", "U.S.A.", "808-555-0269",
                "Underwater", "SCUBA Company" }) {
            assertTrue(value, text.contains(value));
        }
        assertTrue(text.contains("Archimède et Lius à Châteauneu"));
    }

    @Test
    public void testRecordStartingWithZero() throws Exception {
        // a zero inside a record is not changed
        String[][] rows = { { "a\0b", "plain text of the first row" }, { "coração", "plain text of the second row" } };
        byte[] dbf = dbf(0x03, new int[] { 20, 40 }, 0, CP1252, rows);
        try (TikaInputStream stream = TikaInputStream.get(dbf)) {
            new DBFParser().parse(stream, new BodyContentHandler(-1), new Metadata(), new ParseContext());
            fail("the parser of Tika now reads these records: the replacement may be removed");
        } catch (TikaException _) {
            // expected
        }
        String text = parse(dbf);
        assertFalse(text, text.contains("a b"));
        assertTrue(text, text.contains("coração"));
        assertTrue(text, text.contains("plain text of the second row"));
    }

    @Test
    public void testTruncatedHeader() throws Exception {
        byte[] dbf = Arrays.copyOf(dbf(0x03, new int[] { 20, 40 }, ' ', CP1252, accentedRows()), 50);
        try {
            parse(dbf);
            fail("exception expected");
        } catch (IOException | TikaException _) {
            // the error of the Tika parser is reported
        }
    }

}
