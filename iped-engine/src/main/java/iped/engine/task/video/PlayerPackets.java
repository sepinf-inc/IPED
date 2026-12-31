package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_packet_free;
import static iped.engine.task.video.FFmpegHeaders.AV_PKT_FLAG_KEY;

import java.util.ArrayDeque;

import iped.engine.task.video.FFmpegApi.AVPacket;

/**
 * Packets of a stream read and not decoded yet. Guarded by the lock of the
 * {@link PlayerEngine}.
 */
final class PlayerPackets {

    /**
     * Packets and seconds of a stream from which it has enough, if the others have
     * too, as in FFplay.
     */
    private static final int ENOUGH_PACKETS = 25;
    private static final double ENOUGH_SECONDS = 1;

    /**
     * What a packet takes besides its data, about.
     */
    private static final int OVERHEAD = 1024;

    /**
     * A packet, or the end of the stream.
     *
     * @param packet
     *            null at the end of the stream.
     * @param serial
     *            of the seek after which it was read.
     * @param time
     *            in seconds, or NaN if it is not known.
     * @param seconds
     *            how long it lasts, 0 if it is not known.
     */
    record Entry(AVPacket packet, int serial, double time, double seconds) {

        boolean isEnd() {
            return packet == null;
        }

        boolean isKeyframe() {
            return packet != null && (packet.flags() & AV_PKT_FLAG_KEY) != 0;
        }

        void free() {
            if (packet != null) {
                av_packet_free(packet);
            }
        }

        private int size() {
            return packet == null ? 0 : packet.size();
        }
    }

    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    // Those of them that are keyframes
    private final ArrayDeque<Entry> keyframes = new ArrayDeque<>();
    private long bytes;
    private double seconds;

    void add(Entry entry) {
        entries.addLast(entry);
        if (entry.isKeyframe()) {
            keyframes.addLast(entry);
        }
        bytes += entry.size();
        seconds += entry.seconds();
    }

    /**
     * @return the first one, removed, or null if there is none.
     */
    Entry poll() {
        Entry entry = entries.pollFirst();
        if (entry != null) {
            if (entry == keyframes.peekFirst()) {
                keyframes.pollFirst();
            }
            bytes -= entry.size();
            seconds = entries.isEmpty() ? 0 : seconds - entry.seconds();
        }
        return entry;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * @param time
     *            in seconds.
     * @param tolerance
     *            in seconds.
     * @return if one of the next packets is where it would be if the first of them was
     *         at that time.
     */
    boolean goOnFrom(double time, double tolerance) {
        double expected = time;
        int count = 0;
        for (Entry entry : entries) {
            if (Math.abs(entry.time() - expected) < tolerance) {
                return true;
            }
            if (!(entry.seconds() > 0)) {
                // How long it lasts is not known, as in ASF files, nor where the next
                // ones would be: one of them may be there by chance
                return false;
            }
            expected += entry.seconds();
            if (++count == 8) {
                break;
            }
        }
        return false;
    }

    /**
     * @return if there is any packet of before a time, in seconds.
     */
    boolean hasBefore(double time) {
        for (Entry entry : entries) {
            if (entry.time() < time) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return if there is any keyframe of before a time, in seconds.
     */
    boolean hasKeyframeBefore(double time) {
        for (Entry entry : keyframes) {
            if (entry.time() < time) {
                return true;
            }
        }
        return false;
    }

    long getBytes() {
        return bytes;
    }

    /**
     * @return the memory that they take, about: files may have millions of tiny ones.
     */
    long getMemory() {
        return bytes + (long) entries.size() * OVERHEAD;
    }

    /**
     * @return how long they last, 0 if it is not known.
     */
    double getSeconds() {
        return Math.max(0, seconds);
    }

    /**
     * @param speed
     *            at which they are played.
     */
    boolean isEnough(double speed) {
        double factor = Math.max(1, speed);
        return entries.size() > ENOUGH_PACKETS * factor && (seconds <= 0 || seconds > ENOUGH_SECONDS * factor);
    }

    void clear() {
        Entry entry;
        while ((entry = poll()) != null) {
            entry.free();
        }
    }
}
