package iped.engine.task.video;

import static iped.engine.task.video.FFmpegHeaders.AV_NOPTS_VALUE;

import java.util.Arrays;

/**
 * Result of a scan of the packets of a video stream, used to get its real time
 * range and where its keyframes are. Only the first and the last packets with a
 * timestamp are kept, besides the keyframes and the durations stored in the
 * file.
 */
class PacketScan {

    private final boolean tailOnly;
    private boolean timeout;
    private long packets;
    private long timedPackets;
    private boolean firstHasTime;
    private long firstPts;
    private double firstTimeBase;
    private long lastPts;
    private long lastDuration;
    private double lastTimeBase;
    private double streamDuration = Double.NaN;
    private double formatDuration = Double.NaN;
    private double[] keyframes = new double[16];
    private int numKeyframes;

    /**
     * @param tailOnly
     *            true if just the first packet and the ones from the last keyframe
     *            to the end are read, instead of the whole file.
     */
    PacketScan(boolean tailOnly) {
        this.tailOnly = tailOnly;
    }

    /**
     * Adds a packet, in the order they are read.
     *
     * @param pts
     *            presentation timestamp, AV_NOPTS_VALUE if it has none.
     * @param duration
     *            0 if unknown.
     * @param timeBase
     *            unit of both, in seconds.
     * @param keyframe
     *            if the packet has a keyframe.
     */
    void addPacket(long pts, long duration, double timeBase, boolean keyframe) {
        boolean hasTime = pts != AV_NOPTS_VALUE;
        if (packets++ == 0) {
            firstHasTime = hasTime;
        }
        if (hasTime) {
            if (timedPackets++ == 0) {
                firstPts = pts;
                firstTimeBase = timeBase;
            }
            lastPts = pts;
            lastDuration = duration;
            lastTimeBase = timeBase;
            if (keyframe) {
                if (numKeyframes == keyframes.length) {
                    keyframes = Arrays.copyOf(keyframes, numKeyframes * 2);
                }
                keyframes[numKeyframes++] = FFmpegVideo.seconds(pts, timeBase);
            }
        }
    }

    /**
     * @param streamDuration
     *            duration of the video stream stored in the file, in seconds, NaN
     *            if unknown.
     * @param formatDuration
     *            duration of the whole file stored in it, in seconds, NaN if
     *            unknown.
     */
    void setStoredDurations(double streamDuration, double formatDuration) {
        this.streamDuration = streamDuration;
        this.formatDuration = formatDuration;
    }

    void setTimeout(boolean timeout) {
        this.timeout = timeout;
    }

    boolean isTimeout() {
        return timeout;
    }

    boolean isTailOnly() {
        return tailOnly;
    }

    long getPackets() {
        return packets;
    }

    /**
     * @return the timestamp of the first packet of the video that has one, in
     *         seconds, or NaN if unknown.
     */
    double getStart() {
        // In a tail scan only the first packet read is from the start of the video
        if (timedPackets == 0 || (tailOnly && !firstHasTime)) {
            return Double.NaN;
        }
        return FFmpegVideo.seconds(firstPts, firstTimeBase);
    }

    /**
     * @return the end of the last packet read that has a timestamp, in seconds, or
     *         NaN if there is none.
     */
    double getEnd() {
        if (timedPackets == 0) {
            return Double.NaN;
        }
        double end = FFmpegVideo.seconds(lastPts, lastTimeBase);
        return lastDuration == 0 ? end : end + FFmpegVideo.seconds(lastDuration, lastTimeBase);
    }

    /**
     * @return true if the last packet read is the last one of the video.
     */
    boolean isComplete() {
        if (timeout) {
            return false;
        }
        if (!tailOnly) {
            return true;
        }
        // A tail scan is trusted only if what was read agrees with the duration
        // stored in the file, which is not the case of truncated videos, for
        // example
        if (!firstHasTime || timedPackets < 2) {
            return false;
        }
        double stored = Double.isNaN(streamDuration) ? formatDuration : streamDuration;
        return stored > 0 && Math.abs(getEnd() - getStart() - stored) <= Math.max(1, stored * 0.005);
    }

    /**
     * @return true if packets were read but none of them has a timestamp.
     */
    boolean hasNoTimestamps() {
        return !timeout && packets > 0 && timedPackets == 0;
    }

    /**
     * @return the times of all the keyframes of the video, in seconds and in order,
     *         or null if the whole video was not read.
     */
    double[] getKeyframes() {
        if (tailOnly || timeout) {
            return null;
        }
        double[] times = Arrays.copyOf(keyframes, numKeyframes);
        Arrays.sort(times);
        return times;
    }
}
