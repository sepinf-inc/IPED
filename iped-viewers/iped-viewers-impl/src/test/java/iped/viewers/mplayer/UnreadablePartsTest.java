package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Tests how much is given up after the reads that fail.
 */
public class UnreadablePartsTest {

    private static final int UNIT = UnreadableParts.UNIT;
    private static final long MS = 1_000_000L;

    /**
     * Reads all of an item whose bytes from one position to another can't be read.
     *
     * @return the failures.
     */
    private static int readAll(UnreadableParts parts, long size, long from, long to, long failureTime) {
        int failures = 0;
        long position = 0;
        while (position < size) {
            long end = parts.getEnd(position);
            if (end > position) {
                position = end;
                continue;
            }
            int length = (int) Math.min(parts.isSlow() ? 1 << 16 : UNIT, size - position);
            if (position < to && position + length > from) {
                position = parts.failed(position, length, failureTime);
                failures++;
            } else {
                parts.read(position, length);
                position += length;
            }
        }
        return failures;
    }

    @Test
    public void testJustWhatFails() {
        UnreadableParts parts = new UnreadableParts();
        // Fast failures, as those of a damaged image file
        long from = 10 * UNIT;
        assertEquals(64, readAll(parts, 1 << 24, from, from + 64 * UNIT, MS / 10));
        assertEquals(from, parts.getNext(0));
        assertEquals(from + 64 * UNIT, parts.getEnd(from));
        assertEquals(64 * UNIT, parts.getTotal(1 << 24));
        assertEquals(from - 1, parts.getEnd(from - 1));
        assertEquals(from + 5, parts.getNext(from + 5));
        assertEquals(Long.MAX_VALUE, parts.getNext(from + 64 * UNIT));
    }

    /**
     * Each failure takes long, or there are too many: few are waited for, whatever
     * the size of the damage is, and what is given up besides it is not more than 1
     * MB and a quarter of it.
     */
    @Test
    public void testTimeLostIsBounded() {
        long size = 1L << 33;
        for (long damage : new long[] { UNIT, 1 << 18, 10 << 20, 1L << 30 }) {
            for (long time : new long[] { 1, 20, 200, 1000, 5000 }) {
                UnreadableParts parts = new UnreadableParts();
                int failures = readAll(parts, size, 1 << 28, (1 << 28) + damage, time * MS);
                String text = damage + " bytes, " + time + " ms each: " + failures + " failures, "
                        + parts.getTotal(size) + " given up";
                // Half a second trying each part, or a few failures
                assertTrue(text, failures * time <= 1500 + (damage > 10 << 20 ? 36 : 14) * time);
                assertTrue(text, parts.getTotal(size) >= damage);
                assertTrue(text, parts.getTotal(size) - damage <= (1 << 20) + damage / 4);
            }
        }
    }

    /**
     * After reading for a while, the next damage is tried in small parts again.
     */
    @Test
    public void testWhatIsReadMakesUpForTheTimeLost() {
        UnreadableParts parts = new UnreadableParts();
        parts.failed(0, UNIT, 4000 * MS);
        assertTrue(parts.isSlow());
        assertEquals(1, parts.getFailures());
        parts.read(UNIT, 2 << 20);
        assertFalse(parts.isSlow());
        assertEquals(0, parts.getFailures());
        parts.read(3 << 20, 100 << 20);
        long at = 50 << 20;
        assertEquals(at + UNIT, parts.failed(at, UNIT, 10 * MS));
    }

    /**
     * Bad sectors here and there that take long: a bit more is given up around each
     * one as time is lost, but what is between them is still read.
     */
    @Test
    public void testManySeparateFailures() {
        UnreadableParts parts = new UnreadableParts();
        long size = 1 << 26;
        int every = 700001;
        int failures = 0;
        long position = 0;
        while (position < size) {
            long end = parts.getEnd(position);
            if (end > position) {
                position = end;
            } else if (position % every < UNIT) {
                position = parts.failed(position, UNIT, 2000 * MS);
                failures++;
            } else {
                parts.read(position, UNIT);
                position += UNIT;
            }
        }
        long first = 0;
        for (long at = 0; at < 5L * every; at += 512) {
            first += parts.getEnd(at) > at ? 512 : 0;
        }
        String text = failures + " failures, " + parts.getTotal(size) + " bytes given up, " + first + " at the start";
        assertTrue(text, failures <= size / every + 1);
        assertTrue(text, parts.getTotal(size) < size / 2);
        assertTrue(text, first < 5L * every / 5);
    }

    /**
     * All may be read again, but not in small parts at once if failures took long.
     * What was lost is told until it is really read.
     */
    @Test
    public void testClear() {
        UnreadableParts parts = new UnreadableParts();
        parts.failed(10 * UNIT, 8 * UNIT, 0);
        parts.failed(10 << 20, UNIT, 4000 * MS);
        long total = parts.getTotal(1 << 30);
        assertTrue(total + " bytes", total >= 9 * UNIT);
        parts.clear();
        assertEquals(Long.MAX_VALUE, parts.getNext(0));
        assertEquals(0, parts.getFailures());
        assertTrue(parts.isSlow());
        assertEquals(total, parts.getTotal(1 << 30));

        // Not what is before, nor after it
        parts.read(0, 10 * UNIT);
        parts.read(18 * UNIT, 100 * UNIT);
        assertEquals(total, parts.getTotal(1 << 30));
        // Its middle, its start, its end, and what was already read
        parts.read(12 * UNIT, 2 * UNIT);
        assertEquals(total - 2 * UNIT, parts.getTotal(1 << 30));
        parts.read(9 * UNIT, 2 * UNIT);
        assertEquals(total - 3 * UNIT, parts.getTotal(1 << 30));
        parts.read(17 * UNIT, 5 * UNIT);
        assertEquals(total - 4 * UNIT, parts.getTotal(1 << 30));
        parts.read(12 * UNIT, 2 * UNIT);
        assertEquals(total - 4 * UNIT, parts.getTotal(1 << 30));
        // It fails again
        parts.failed(12 * UNIT, UNIT, 0);
        assertTrue(parts.getTotal(1 << 30) > total - 4 * UNIT);
        parts.read(0, 20 << 20);
        assertEquals(0, parts.getTotal(1 << 30));
    }

    @Test
    public void testPartsAreJoined() {
        UnreadableParts parts = new UnreadableParts();
        parts.failed(3 * UNIT, UNIT, 0);
        parts.read(0, 1);
        parts.failed(UNIT, UNIT, 0);
        parts.read(0, 1);
        assertEquals(2 * UNIT, parts.getEnd(UNIT));
        parts.failed(2 * UNIT, UNIT, 0);
        assertEquals(4 * UNIT, parts.getEnd(UNIT));
        assertEquals(3 * UNIT, parts.getTotal(1 << 20));
        // Not after the end of the item
        assertEquals(UNIT + 100, parts.getTotal(2 * UNIT + 100));
    }

    /**
     * What is known has a limit.
     */
    @Test
    public void testManyParts() {
        UnreadableParts parts = new UnreadableParts();
        for (int i = 0; i < 20000; i++) {
            long at = 2L * i * UNIT;
            assertEquals(at + UNIT, parts.failed(at, UNIT, 0));
            parts.read(at + UNIT, UNIT);
        }
        // The first ones are forgotten, but still told
        assertEquals(0, parts.getEnd(0));
        assertEquals(39999L * UNIT, parts.getEnd(39998L * UNIT));
        assertEquals(20000L * UNIT, parts.getTotal(1L << 40));
    }
}
