package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BitReaderTest {

    private static BitReader reader(boolean escaped, int... bytes) {
        byte[] b = new byte[bytes.length + 2];
        for (int i = 0; i < bytes.length; i++) {
            b[i + 1] = (byte) bytes[i];
        }
        // What is around must not be read
        b[0] = b[b.length - 1] = -1;
        return new BitReader(b, 1, b.length - 1, escaped);
    }

    private static void checkEnd(BitReader bits) {
        assertThrows(IndexOutOfBoundsException.class, () -> bits.read(1));
    }

    @Test
    public void testNumbers() {
        BitReader bits = reader(false, 0xA5, 0x0F, 0xFF, 0xFF, 0xFF, 0xFE, 0x12);
        assertTrue(bits.readFlag());
        assertFalse(bits.readFlag());
        assertEquals(0b1001, bits.read(4));
        assertEquals(0, bits.read(0));
        bits.skip(6);
        assertEquals(0xFFFFFFFFL, bits.readLong());
        assertEquals(14, bits.read(4));
        assertEquals(0x12, bits.read(8));
        checkEnd(bits);
    }

    @Test
    public void testNumbersOfVariableLength() {
        byte[] b = RawVideoWriter.bits().golomb(0, 1, 2, 3, 4, 255, 256, 0, 5, 6, 65535, 1000).toBytes();
        BitReader bits = new BitReader(b, 0, b.length, false);
        assertEquals(0, bits.readNumber(0));
        assertEquals(1, bits.readNumber(1));
        assertEquals(-1, bits.readSigned());
        assertEquals(2, bits.readSigned());
        assertEquals(-2, bits.readSigned());
        assertEquals(255, bits.readNumber(255));
        assertThrows(IndexOutOfBoundsException.class, () -> bits.readNumber(255));
        bits.skipNumbers(1);
        assertEquals(3, bits.readSigned());
        assertEquals(-3, bits.readSigned());
        assertEquals(65535, bits.readNumber(Integer.MAX_VALUE));
        assertEquals(1000, bits.readNumber(Integer.MAX_VALUE));
    }

    /**
     * Codes with 31 zeros: their numbers do not fit in an int, and with more zeros
     * it is damaged.
     */
    @Test
    public void testLargeNumbers() {
        // 2^31 - 1, and the largest one
        int[] least = { 0, 0, 0, 1, 0, 0, 0, 0 };
        int[] most = { 0, 0, 0, 1, 255, 255, 255, 254 };
        assertEquals(Integer.MAX_VALUE, reader(false, least).readNumber(Integer.MAX_VALUE));
        assertEquals(1 << 30, reader(false, least).readSigned());
        assertThrows(IndexOutOfBoundsException.class, () -> reader(false, most).readNumber(Integer.MAX_VALUE));
        assertEquals(-Integer.MAX_VALUE, reader(false, most).readSigned());
        reader(false, most).skipNumbers(1);
        assertThrows(IndexOutOfBoundsException.class,
                () -> reader(false, 0, 0, 0, 0, 255, 255, 255, 255, 255).skipNumbers(1));
        assertThrows(IndexOutOfBoundsException.class, () -> reader(false, 0, 0).skipNumbers(1));
    }

    /**
     * A byte 3 after two zeros is there so that nothing looks like a start code.
     */
    @Test
    public void testEscaped() {
        int[] bytes = { 0, 0, 3, 1, 3, 0, 3, 0, 0, 3, 0, 3, 0, 0, 3 };
        BitReader bits = reader(true, bytes);
        for (int expected : new int[] { 0, 0, 1, 3, 0, 3, 0, 0, 0, 3, 0, 0 }) {
            assertEquals(expected, bits.read(8));
        }
        checkEnd(bits);
        BitReader others = reader(false, bytes);
        for (int expected : bytes) {
            assertEquals(expected, others.read(8));
        }
        checkEnd(others);
    }
}
