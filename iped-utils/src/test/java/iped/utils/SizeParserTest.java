package iped.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SizeParserTest {

    @Test
    public void testPlainValues() {
        assertEquals(0, SizeParser.parseLong("0"));
        assertEquals(1024, SizeParser.parseLong("1024"));
        assertEquals(-1, SizeParser.parseLong("-1"));
        assertEquals(250, SizeParser.parseInt(" 250 "));
    }

    @Test
    public void testSuffixesArePowersOf1024() {
        assertEquals(1L << 10, SizeParser.parseLong("1K"));
        assertEquals(100L << 20, SizeParser.parseLong("100M"));
        assertEquals(10L << 30, SizeParser.parseLong("10G"));
        assertEquals(8L << 40, SizeParser.parseLong("8T"));
        assertEquals(1 << 30, SizeParser.parseInt("1G"));
    }

    @Test
    public void testSuffixIsCaseInsensitiveAndMayBeSpaced() {
        assertEquals(1024, SizeParser.parseLong("1k"));
        assertEquals(1024 * 1024, SizeParser.parseLong("1m"));
        assertEquals(2048, SizeParser.parseLong(" 2 K "));
        assertEquals(-1024, SizeParser.parseLong("-1K"));
    }

    @Test
    public void testNotAnIntegerShowsTheAcceptedSuffixes() {
        for (String value : new String[] { "10MB", "1KiB", "1.5G", "K", "abc", "0x10" }) {
            NumberFormatException e = assertThrows(value, NumberFormatException.class, () -> SizeParser.parseLong(value));
            assertTrue(e.getMessage(), e.getMessage().contains("\"" + value + "\""));
            assertTrue(e.getMessage(), e.getMessage().contains(SizeParser.SUFFIXES_HINT));
        }
    }

    @Test
    public void testEmptyValue() {
        assertThrows(NumberFormatException.class, () -> SizeParser.parseLong(null));
        assertThrows(NumberFormatException.class, () -> SizeParser.parseLong("  "));
    }

    @Test
    public void testOutOfRange() {
        // one byte above Integer.MAX_VALUE
        ArithmeticException e = assertThrows(ArithmeticException.class, () -> SizeParser.parseInt("2G"));
        assertTrue(e.getMessage(), e.getMessage().contains("\"2G\""));
        assertEquals(2L << 30, SizeParser.parseLong("2G"));
        assertEquals(Integer.MAX_VALUE, SizeParser.parseInt("2147483647"));
        assertThrows(ArithmeticException.class, () -> SizeParser.parseLong("9000000T"));
    }
}
