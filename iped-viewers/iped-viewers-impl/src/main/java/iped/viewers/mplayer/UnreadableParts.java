package iped.viewers.mplayer;

import java.util.Map;
import java.util.TreeMap;

/**
 * The parts of an item that can't be read, and how much is taken as unreadable
 * after a read that failed.
 * <p>
 * Only what failed is, while the time lost is short. But a failed read may take
 * seconds, as of a damaged disk, or a large part may be unreadable: as time is
 * lost, more and more is skipped after each failure, so that the player gets
 * something to play. What is read makes up for the time lost.
 */
final class UnreadableParts {

    /**
     * Size of the smallest parts, in bytes: that of the sectors of most disks.
     */
    static final int UNIT = 4096;

    /**
     * Time lost, in nanoseconds, after which twice as much is skipped after each
     * failure in a row, and after which nothing is read in small parts anymore.
     */
    private static final long GROW_TIME = 500_000_000L;
    private static final long SLOW_TIME = 3_000_000_000L;

    /**
     * Least bytes skipped each time after so much time was lost, more if it goes
     * on, up to the second value: what is between bad sectors here and there is
     * worth the time.
     */
    private static final int SLOW_SKIP = 1 << 16;
    private static final int MAX_SLOW_SKIP = 1 << 18;

    /**
     * Most bytes skipped after a failure. If more can't be read, a part of what
     * already failed in a row: a hole of 1 GB would need a thousand failures.
     */
    private static final int MAX_SKIP = 1 << 20;
    private static final int SKIP_PART = 4;

    /**
     * Bytes read that make up for a second lost: about those of a second of video.
     */
    private static final long BYTES_PER_SECOND = 1 << 20;

    /**
     * Most parts known. The first ones are forgotten, and are read again if they
     * are needed again.
     */
    private static final int MAX_PARTS = 10000;

    // The end of each one, by its start
    private final TreeMap<Long, Long> parts = new TreeMap<>();
    // All that was taken as unreadable and was not read later, to be told, and the
    // bytes of those not known anymore
    private final TreeMap<Long, Long> told = new TreeMap<>();
    private long forgotten;
    private long lost;
    // The failures without anything read between them
    private int failures;
    private long runStart;
    private long runEnd;
    private long skipped;

    /**
     * @return the end of the unreadable part that has a position, or the position
     *         if it may be read.
     */
    long getEnd(long position) {
        Map.Entry<Long, Long> part = parts.floorEntry(position);
        return part != null && part.getValue() > position ? part.getValue() : position;
    }

    /**
     * @return where the first unreadable part from a position on starts: the
     *         position itself, if it is in one.
     */
    long getNext(long position) {
        if (getEnd(position) > position) {
            return position;
        }
        Long start = parts.higherKey(position);
        return start == null ? Long.MAX_VALUE : start;
    }

    /**
     * All may be read again. The time lost still counts: where failures took long,
     * they may again. What could not be read is told until it is.
     */
    void clear() {
        parts.clear();
        failures = 0;
    }

    /**
     * Something was read.
     */
    void read(long position, long bytes) {
        if (bytes > 0) {
            failures = 0;
            lost = Math.max(0, lost - bytes * 1_000_000_000L / BYTES_PER_SECOND);
            remove(told, position, position + bytes);
        }
    }

    /**
     * Time was lost in a failed read, still to be tried again in smaller parts.
     */
    void lost(long nanos) {
        lost += nanos;
    }

    /**
     * Some bytes could not be read, and are not to be read again.
     *
     * @param nanos
     *            time that it took.
     * @return the end of what is taken as unreadable.
     */
    long failed(long position, int length, long nanos) {
        lost += nanos;
        if (failures == 0 || position != runEnd) {
            failures = 0;
            runStart = position;
            skipped = 0;
        }
        failures++;
        long skip = length;
        if (isSlow()) {
            skip = Math.max(skip, Math.min(MAX_SLOW_SKIP, SLOW_SKIP * (lost / SLOW_TIME)));
        }
        if (lost >= GROW_TIME) {
            long most = Math.max(MAX_SKIP, (position - runStart) / SKIP_PART);
            skip = Math.max(skip, Math.min(most, skipped * 2));
        }
        skipped = skip;
        runEnd = position + skip;
        add(parts, position, runEnd);
        if (parts.size() > MAX_PARTS) {
            parts.pollFirstEntry();
        }
        add(told, position, runEnd);
        if (told.size() > MAX_PARTS) {
            Map.Entry<Long, Long> first = told.pollFirstEntry();
            forgotten += first.getValue() - first.getKey();
        }
        return runEnd;
    }

    private static void add(TreeMap<Long, Long> parts, long start, long end) {
        Map.Entry<Long, Long> previous = parts.floorEntry(start);
        if (previous != null && previous.getValue() >= start) {
            start = previous.getKey();
            end = Math.max(end, previous.getValue());
        }
        Map.Entry<Long, Long> next = parts.higherEntry(start);
        while (next != null && next.getKey() <= end) {
            end = Math.max(end, next.getValue());
            parts.remove(next.getKey());
            next = parts.higherEntry(start);
        }
        parts.put(start, end);
    }

    private static void remove(TreeMap<Long, Long> parts, long start, long end) {
        Map.Entry<Long, Long> part;
        while ((part = parts.lowerEntry(end)) != null && part.getValue() > start) {
            parts.remove(part.getKey());
            if (part.getValue() > end) {
                parts.put(end, part.getValue());
            }
            if (part.getKey() < start) {
                parts.put(part.getKey(), start);
            }
        }
    }

    /**
     * @return if so much time was lost that nothing is worth to be read in small
     *         parts.
     */
    boolean isSlow() {
        return lost >= SLOW_TIME;
    }

    /**
     * @return the failures without anything read between them, 0 if something was
     *         read after the last one.
     */
    int getFailures() {
        return failures;
    }

    /**
     * @return where the first one of these failures was.
     */
    long getRunStart() {
        return runStart;
    }

    /**
     * @return where what they made unreadable ends.
     */
    long getRunEnd() {
        return runEnd;
    }

    /**
     * @param size
     *            of the item.
     * @return the number of bytes that could not be read, and were not read later.
     */
    long getTotal(long size) {
        long total = forgotten;
        for (Map.Entry<Long, Long> part : told.entrySet()) {
            total += Math.max(0, Math.min(size, part.getValue()) - part.getKey());
        }
        return total;
    }
}
