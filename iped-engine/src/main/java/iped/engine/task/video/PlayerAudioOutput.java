package iped.engine.task.video;

import java.io.Closeable;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Writes the audio of the media player to the device, and tells the time, in
 * the media, of the audio being heard. A thread writes while others start, stop
 * and flush it.
 */
final class PlayerAudioOutput implements Closeable {

    /**
     * Audio kept in the device, in milliseconds: enough not to run out of it, not
     * so much that changing the volume or the speed takes long to be heard.
     */
    static final int BUFFER = 200;

    /**
     * Time without playing anything, while it has audio to play, after which the
     * device is taken as broken, e.g. unplugged. Not final, for tests.
     */
    static long stallNanos = 3000000000L;

    /**
     * Where a piece of audio written is.
     *
     * @param position
     *            of its first sample in what was written to the device.
     * @param time
     *            of its first sample, in seconds.
     * @param speed
     *            at which it is played.
     */
    private record Mark(long position, double time, double speed) {
    }

    private final PlayerAudioDevice device;

    // Held while writing. A flush stops the device before taking it, so that a
    // write waiting for space ends
    private final Object writing = new Object();
    private byte[] scaled = new byte[0];

    // Guarded by this
    private final ArrayDeque<Mark> marks = new ArrayDeque<>();
    private long written;
    private int generation;
    private long lastPosition = -1;
    private long lastMove;

    PlayerAudioOutput(PlayerAudioDevice device) {
        this.device = device;
    }

    /**
     * @return a number that changes when what was written is discarded.
     */
    synchronized int getGeneration() {
        return generation;
    }

    /**
     * Writes samples, waiting while there is no space if it is started.
     *
     * @param time
     *            of the first sample, in seconds.
     * @param speed
     *            at which they are played.
     * @param volume
     *            from 0 to 1, or more to amplify them.
     * @param generation
     *            from {@link #getGeneration()} when they were wanted: they are not
     *            written if it changed.
     * @return the number of bytes written, less than length if it is stopped or if
     *         the generation changed.
     */
    int write(byte[] data, int offset, int length, double time, double speed, double volume, int generation) {
        synchronized (writing) {
            byte[] samples = data;
            int from = offset;
            if (volume != 1) {
                if (scaled.length < length) {
                    scaled = new byte[length];
                }
                scale(data, offset, length, volume, scaled);
                samples = scaled;
                from = 0;
            }
            synchronized (this) {
                if (generation != this.generation) {
                    return 0;
                }
                marks.addLast(new Mark(written, time, speed));
            }
            int n = device.write(samples, from, length);
            synchronized (this) {
                written += n / PlayerAudioDevice.FRAME_SIZE;
            }
            return n;
        }
    }

    private static void scale(byte[] data, int offset, int length, double volume, byte[] scaled) {
        int factor = (int) Math.round(volume * 4096);
        for (int i = 0; i + 1 < length; i += 2) {
            int sample = (data[offset + i] & 0xff) | (data[offset + i + 1] << 8);
            sample = (int) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, ((long) sample * factor) >> 12));
            scaled[i] = (byte) sample;
            scaled[i + 1] = (byte) (sample >> 8);
        }
    }

    /**
     * @return true if nothing else fits.
     */
    boolean isFull() {
        return device.available() < PlayerAudioDevice.FRAME_SIZE;
    }

    /**
     * @return true if all that was written was played.
     */
    synchronized boolean isDrained() {
        return device.getPosition() >= written;
    }

    /**
     * Makes the clock follow the audio being heard, if there is any.
     *
     * @return false if the device seems broken: it has audio to play but does not
     *         play it.
     */
    synchronized boolean updateClock(PlayerClock clock) {
        long position = device.getPosition();
        long now = System.nanoTime();
        if (position != lastPosition || position >= written || !clock.isRunning()) {
            lastPosition = position;
            lastMove = now;
        } else if (now - lastMove > stallNanos) {
            return false;
        }
        while (marks.size() > 1) {
            Iterator<Mark> i = marks.iterator();
            i.next();
            if (i.next().position() > position) {
                break;
            }
            marks.removeFirst();
        }
        Mark mark = marks.peekFirst();
        if (mark != null && position >= mark.position() && position < written) {
            double played = (position - mark.position()) / (double) PlayerAudioDevice.RATE;
            clock.follow(mark.time() + played * mark.speed(), mark.speed());
        }
        return true;
    }

    void start() {
        synchronized (this) {
            // It did not move while it was stopped
            lastMove = System.nanoTime();
        }
        device.start();
    }

    void stop() {
        device.stop();
    }

    /**
     * Stops, and discards what was written and not played.
     */
    void flush() {
        device.stop();
        synchronized (writing) {
            device.flush();
            synchronized (this) {
                generation++;
                marks.clear();
                written = device.getPosition();
                lastPosition = -1;
            }
        }
    }

    @Override
    public void close() {
        flush();
        device.close();
    }
}
