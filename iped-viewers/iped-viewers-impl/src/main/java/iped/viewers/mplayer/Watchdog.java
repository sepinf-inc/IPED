package iped.viewers.mplayer;

import java.util.function.LongSupplier;

/**
 * Tells an MPlayer that will not answer anymore from one that is just slow, so
 * that the first one is ended: the user would see "Loading..." for ever. In a
 * damaged file it may wait for something that never comes, or work on a part of
 * it from which it doesn't get out.
 * <p>
 * It counts the time without an answer. That in which MPlayer waits for the item
 * is left out: a disk or a network may be slow. Without using the processor it
 * is taken as stuck soon. If it uses it, it may be looking for something to
 * play, e.g. in a part of other data, reading the file from its beginning to
 * find a position, or decoding big pictures: it has much more time.
 * <p>
 * Not synchronized: used by the thread of the player.
 */
final class Watchdog {

    /**
     * Time without an answer nor work after which it is stuck, in milliseconds.
     */
    static final long IDLE_LIMIT = 10_000;

    /**
     * The same while it starts: the first time, an antivirus may read the whole
     * program before it runs.
     */
    static final long START_IDLE_LIMIT = 30_000;

    /**
     * Time without an answer after which it is stuck even if it works, in
     * milliseconds.
     */
    static final long WORK_LIMIT = 60_000;

    /**
     * Most time counted between two checks, in milliseconds: after a longer one the
     * computer had slept, or the thread of the player was busy with something else.
     */
    private static final long MAX_STEP = 1000;

    private final LongSupplier waitedTime;
    private final LongSupplier workTime;
    private final long idleLimit;
    private final long workLimit;

    // If an answer was missing in the last check, when it was and what was told
    // then
    private boolean silent;
    private long checkedAt;
    private long waited;
    private long worked;
    // Time without an answer, and without work until now
    private long silentTime;
    private long idleTime;

    /**
     * @param waitedTime
     *            tells for how long MPlayer waited for the item until now, in
     *            milliseconds.
     * @param workTime
     *            tells the processor time that MPlayer used until now, in
     *            milliseconds.
     */
    Watchdog(LongSupplier waitedTime, LongSupplier workTime, long idleLimit, long workLimit) {
        this.waitedTime = waitedTime;
        this.workTime = workTime;
        this.idleLimit = idleLimit;
        this.workLimit = workLimit;
    }

    /**
     * MPlayer answered.
     */
    void answered() {
        silent = false;
    }

    /**
     * To be called several times per second while an answer is missing.
     *
     * @param now
     *            in milliseconds.
     * @return if MPlayer is stuck.
     */
    boolean isStuck(long now) {
        long waitedNow = waitedTime.getAsLong();
        long workedNow = workTime.getAsLong();
        if (!silent) {
            silent = true;
            silentTime = 0;
            idleTime = 0;
        } else {
            // Not less than 0, also if the clock was put back
            long passed = Math.max(0, Math.min(MAX_STEP, now - checkedAt) - Math.max(0, waitedNow - waited));
            silentTime += passed;
            idleTime = workedNow > worked ? 0 : idleTime + passed;
        }
        checkedAt = now;
        waited = waitedNow;
        worked = workedNow;
        return idleTime >= idleLimit || silentTime >= workLimit;
    }
}
