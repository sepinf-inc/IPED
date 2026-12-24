package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_packet_free;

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
    private long bytes;
    private double seconds;

    void add(Entry entry) {
        entries.addLast(entry);
        bytes += entry.size();
        seconds += entry.seconds();
    }

    /**
     * @return the first one, removed, or null if there is none.
     */
    Entry poll() {
        Entry entry = entries.pollFirst();
        if (entry != null) {
            bytes -= entry.size();
            seconds = entries.isEmpty() ? 0 : seconds - entry.seconds();
        }
        return entry;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    long getBytes() {
        return bytes;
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
