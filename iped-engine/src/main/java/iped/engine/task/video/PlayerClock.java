package iped.engine.task.video;

/**
 * The time of the media being played, in seconds, which the video frames are
 * shown by. It advances with the clock of the system, at the speed of the
 * playback, and follows the audio being heard, if there is any: the clocks of
 * sound cards differ from that of the system, and tell their position in steps.
 */
final class PlayerClock {

    /**
     * Difference to the time of the audio, in seconds, from which it is set at once
     * instead of being approached.
     */
    private static final double MAX_DIFFERENCE = 0.08;

    /**
     * Part of the difference to the time of the audio that is corrected each time.
     */
    private static final double CORRECTION = 0.1;

    private double time;
    private long nanos = System.nanoTime();
    private double speed = 1;
    private boolean running;

    synchronized double get() {
        return running ? time + (System.nanoTime() - nanos) * 1e-9 * speed : time;
    }

    synchronized void set(double time) {
        this.time = time;
        nanos = System.nanoTime();
    }

    synchronized void setRunning(boolean running) {
        set(get());
        this.running = running;
    }

    synchronized boolean isRunning() {
        return running;
    }

    synchronized void setSpeed(double speed) {
        set(get());
        this.speed = speed;
    }

    synchronized double getSpeed() {
        return speed;
    }

    /**
     * @param audioTime
     *            time of the audio being heard.
     * @param audioSpeed
     *            speed it is being played at.
     */
    synchronized void follow(double audioTime, double audioSpeed) {
        if (!running) {
            return;
        }
        double now = get();
        double difference = audioTime - now;
        set(Math.abs(difference) > MAX_DIFFERENCE ? audioTime : now + difference * CORRECTION);
        speed = audioSpeed;
    }
}
