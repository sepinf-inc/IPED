package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TailClockTest {

    private final TailClock clock = new TailClock();
    private long now = 5000;

    /**
     * MPlayer tells the same time for a while, asked each 100 ms.
     */
    private void tell(double time, boolean playing, double speed, long millis) {
        for (long end = now + millis; now < end;) {
            now += 100;
            clock.told(time, playing, speed, now);
        }
    }

    /**
     * Plays the pictures of a usual video until a time.
     */
    private void play(double from, double to) {
        clock.start(from);
        for (double time = from; time < to - 0.001; time += 0.1) {
            tell(time, true, 1, 100);
        }
        tell(to, true, 1, 100);
    }

    /**
     * While there are pictures, the time is just theirs.
     */
    @Test
    public void testPictures() {
        clock.setAlone();
        clock.start(0);
        for (double time = 0.08; time < 4; time += 0.1) {
            tell(time, true, 1, 100);
            assertEquals(time, clock.getTime(), 0);
        }
        // The decoder is slow for a moment
        tell(4, true, 1, 400);
        assertEquals(4, clock.getTime(), 0);
        assertEquals(4, clock.getPicture(), 0);
    }

    /**
     * After a damaged part MPlayer may stand still: there are pictures, but they
     * can't be decoded.
     */
    @Test
    public void testDamage() {
        play(0, 3);
        tell(3, true, 1, 5000);
        assertEquals(3, clock.getTime(), 0);
    }

    /**
     * After the last picture just the sound goes on: the time too.
     */
    @Test
    public void testSoundGoesOn() {
        clock.setAlone();
        play(0, 3);
        tell(3, true, 1, 2000);
        assertEquals(4.9, clock.getTime(), 0.11);
        // Two answers at once
        clock.told(3, true, 1, now);
        tell(3, true, 1, 10000);
        assertEquals(14.9, clock.getTime(), 0.11);
        assertEquals(3, clock.getPicture(), 0);
        // Another picture, after a seek
        tell(1.5, true, 1, 100);
        assertEquals(1.5, clock.getTime(), 0);
    }

    @Test
    public void testPauseAndSpeed() {
        clock.setAlone();
        play(0, 3);
        tell(3, true, 1, 5000);
        double paused = clock.getTime();
        assertEquals(7.9, paused, 0.11);
        tell(3, false, 1, 60000);
        assertEquals(paused, clock.getTime(), 0);
        // The time paused is not counted when it goes on either
        tell(3, true, 1, 1000);
        assertEquals(paused + 0.9, clock.getTime(), 0.001);
        tell(3, true, 2, 3000);
        assertEquals(paused + 6.9, clock.getTime(), 0.001);
    }

    /**
     * Pausing shows one more picture: it is not waited for.
     */
    @Test
    public void testPictureWhilePaused() {
        clock.setAlone();
        play(0, 3);
        tell(5, false, 1, 100);
        assertEquals(5, clock.getTime(), 0);
        tell(5, true, 1, 2000);
        assertEquals(6.9, clock.getTime(), 0.001);
    }

    /**
     * In slides, MPlayer tells the time of the next one while the one before is
     * shown.
     */
    @Test
    public void testLaterPicture() {
        clock.setAlone();
        clock.start(0);
        tell(0.04, true, 1, 100);
        for (double time = 4; time < 20; time += 4) {
            tell(time, true, 1, 4000);
            assertEquals(time, clock.getTime(), 0);
        }
        // The last one was shown
        tell(16, true, 1, 3000);
        assertEquals(18.9, clock.getTime(), 0.11);
    }

    /**
     * The video begins after the sound: its first picture is waited for.
     */
    @Test
    public void testLateVideo() {
        clock.setAlone();
        clock.start(0);
        tell(7, true, 1, 7000);
        assertEquals(7, clock.getTime(), 0);
        // Where it was started is not known: it is there already
        clock.start(Double.NaN);
        tell(7, true, 1, 3000);
        assertEquals(9.9, clock.getTime(), 0.001);
    }

    /**
     * If MPlayer does not answer, e.g. as it waits for the evidence, the sound may
     * have stopped.
     */
    @Test
    public void testNoAnswers() {
        clock.setAlone();
        play(0, 3);
        now += 30000;
        tell(3, true, 1, 100);
        assertEquals(3, clock.getTime(), 0);
        // Or it played, but was too busy to answer: no picture is waited for
        play(0, 3);
        now += 5000;
        tell(8.1, true, 1, 100);
        assertEquals(8.1, clock.getTime(), 0);
        tell(8.1, true, 1, 2000);
        assertEquals(10.1, clock.getTime(), 0.11);
    }

    @Test
    public void testEnd() {
        play(0, 20);
        tell(20, true, 1, 9600);
        assertTrue(clock.isPlayedTo(30, 1));
        // The file is longer than that
        assertFalse(clock.isPlayedTo(32, 1));
        assertFalse(clock.isPlayedTo(60, 1));
        // MPlayer could not read what comes after a damaged part
        play(0, 20);
        tell(20, true, 1, 500);
        assertFalse(clock.isPlayedTo(30, 1));
        assertFalse(clock.isPlayedTo(21.8, 1));
        // The end is told before the last sound is heard, more so at a higher speed
        play(0, 20);
        tell(20, true, 4, 2000);
        assertTrue(clock.isPlayedTo(30, 4));
        assertFalse(clock.isPlayedTo(30, 1));
    }
}
