package iped.engine.task.video;

import static iped.engine.task.video.FFmpegHeaders.AV_NOPTS_VALUE;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Result of a scan of the packets of a video stream, used to get its real time
 * range and where its keyframes are. Besides the keyframes and the durations
 * stored in the file, only the first and the last packets with a timestamp are
 * kept, and in a scan of the whole video the times of all the packets, to find
 * the gaps between them, and the numbers and positions of the key packets.
 */
class PacketScan {

    /**
     * Packets at each end of the video among which the earliest start and the
     * latest end are taken: in decoding order, frames shown earlier (B-frames) come
     * after the keyframe they refer to.
     */
    private static final int END_PACKETS = 16;

    /**
     * Most packets whose times are kept to find gaps: about 12 MB.
     */
    private static final int MAX_TIMES = 1 << 20;

    /**
     * Most key packets whose numbers and positions are kept: 1 MB. When there are
     * more, every other one is dropped.
     */
    private static final int MAX_KEYS = 1 << 16;

    private final boolean tailOnly;
    private boolean timeout;
    private long packets;
    // Packets that are shown, i.e. not discarded
    private long shownPackets;
    private long timedPackets;
    // Of them, the packets with a presentation timestamp
    private long ptsPackets;
    private boolean firstHasTime;
    private double start = Double.POSITIVE_INFINITY;
    private int startPackets;
    // Ends of the last packets read, in a ring
    private final double[] lastEnds = new double[END_PACKETS];
    private double streamDuration = Double.NaN;
    private double formatDuration = Double.NaN;
    private double[] keyframes = new double[16];
    private int numKeyframes;
    // Every keyframeStride-th one is kept, if they are more than MAX_TIMES
    private int keyframeStride = 1;
    private long keyframeCount;
    // Earliest time of the first keyframe and the packets after it, which may be
    // shown before it (B-frames)
    private double keyStart = Double.NaN;
    private int keyStartPackets;
    // Times out of order: decoding times that go back, or times far before
    // others when there are no decoding times
    private long backward;
    private long lastDts = AV_NOPTS_VALUE;
    private double maxTime = Double.NEGATIVE_INFINITY;
    // End of the last packet in the file, -1 if unknown
    private long endPosition = -1;
    // Start and duration of each packet, for the gaps, and the packets sorted by
    // time, made at the first search
    private double[] times;
    private float[] durations;
    private int numTimes;
    private long[] sorted;
    // Numbers, counted from 0 in the order the packets are read, and positions
    // in the file of the key packets, in a scan of the whole video: every
    // keyStride-th one. Null if their positions are not known or not in order.
    private long[] keyNumbers;
    private long[] keyPositions;
    private int numKeys;
    private long keyPackets;
    private int keyStride = 1;
    private long lastKeyPosition = -1;

    /**
     * @param tailOnly
     *            true if just the first packet and the ones from the last keyframe
     *            to the end are read, instead of the whole file.
     */
    PacketScan(boolean tailOnly) {
        this.tailOnly = tailOnly;
        if (!tailOnly) {
            times = new double[1024];
            durations = new float[1024];
            keyNumbers = new long[64];
            keyPositions = new long[64];
        }
    }

    /**
     * Adds a packet, in the order they are read.
     *
     * @param pts
     *            presentation timestamp, AV_NOPTS_VALUE if it has none.
     * @param dts
     *            decoding timestamp, AV_NOPTS_VALUE if it has none: the time of the
     *            packet when it has no presentation timestamp, as in raw streams
     *            (MPEG video, VC-1) and AVI with B-frames.
     * @param duration
     *            0 if unknown.
     * @param timeBase
     *            unit of the timestamps, in seconds.
     * @param keyframe
     *            if the packet has a keyframe.
     * @param discard
     *            if the packet is decoded but not shown, e.g. before the start of
     *            the edit list of a MOV or MP4 file.
     */
    void addPacket(long pts, long dts, long duration, double timeBase, boolean keyframe, boolean discard) {
        long ts = pts != AV_NOPTS_VALUE ? pts : dts;
        boolean hasTime = ts != AV_NOPTS_VALUE;
        packets++;
        if (!discard && shownPackets++ == 0) {
            firstHasTime = hasTime;
        }
        if (!hasTime) {
            return;
        }
        double time = FFmpegVideo.seconds(ts, timeBase);
        if (keyframe) {
            addKeyframe(time);
        }
        if (Double.isNaN(time)) {
            return;
        }
        if (numKeyframes > 0 && !discard && keyStartPackets++ < END_PACKETS) {
            keyStart = Double.isNaN(keyStart) ? time : Math.min(keyStart, time);
        }
        if (discard) {
            return;
        }
        double length = duration > 0 ? FFmpegVideo.seconds(duration, timeBase) : 0;
        if (dts != AV_NOPTS_VALUE && lastDts != AV_NOPTS_VALUE) {
            if (dts < lastDts) {
                backward++;
            }
        } else if (pts != AV_NOPTS_VALUE && time < maxTime - 1) {
            backward++;
        }
        if (dts != AV_NOPTS_VALUE) {
            lastDts = dts;
        }
        maxTime = Math.max(maxTime, time);
        // A tail scan reads only one packet at the start
        if (startPackets++ < (tailOnly ? 1 : END_PACKETS)) {
            start = Math.min(start, time);
        }
        if (pts != AV_NOPTS_VALUE) {
            ptsPackets++;
        }
        lastEnds[(int) (timedPackets++ % END_PACKETS)] = time + length;
        if (times != null) {
            if (numTimes == times.length) {
                if (numTimes >= MAX_TIMES) {
                    times = null;
                    durations = null;
                    return;
                }
                times = Arrays.copyOf(times, numTimes * 2);
                durations = Arrays.copyOf(durations, numTimes * 2);
            }
            times[numTimes] = time;
            durations[numTimes++] = (float) length;
        }
    }

    private void addKeyframe(double time) {
        if (keyframeCount++ % keyframeStride != 0) {
            return;
        }
        if (numKeyframes == keyframes.length) {
            if (numKeyframes < MAX_TIMES) {
                keyframes = Arrays.copyOf(keyframes, numKeyframes * 2);
            } else {
                // Every other one, still at regular intervals
                for (int i = 0; i < numKeyframes / 2; i++) {
                    keyframes[i] = keyframes[2 * i];
                }
                numKeyframes /= 2;
                keyframeStride *= 2;
                if ((keyframeCount - 1) % keyframeStride != 0) {
                    return;
                }
            }
        }
        keyframes[numKeyframes++] = time;
    }

    /**
     * Adds where a packet is in the file, after {@link #addPacket} for the same
     * packet.
     *
     * @param position
     *            of the packet, -1 if unknown.
     * @param keyframe
     *            if the packet has a keyframe.
     */
    void addPosition(long position, int size, boolean keyframe) {
        if (position >= 0) {
            endPosition = Math.max(endPosition, position + size);
        }
        if (keyframe && keyNumbers != null) {
            addKey(packets - 1, position);
        }
    }

    private void addKey(long number, long position) {
        if (position <= lastKeyPosition) {
            // The key packets cannot be found by their positions
            keyNumbers = null;
            keyPositions = null;
            return;
        }
        lastKeyPosition = position;
        if (keyPackets++ % keyStride != 0) {
            return;
        }
        if (numKeys == keyNumbers.length) {
            if (numKeys < MAX_KEYS) {
                keyNumbers = Arrays.copyOf(keyNumbers, numKeys * 2);
                keyPositions = Arrays.copyOf(keyPositions, numKeys * 2);
            } else {
                // Every other one, still at regular intervals
                for (int i = 0; i < numKeys / 2; i++) {
                    keyNumbers[i] = keyNumbers[2 * i];
                    keyPositions[i] = keyPositions[2 * i];
                }
                numKeys /= 2;
                keyStride *= 2;
                if ((keyPackets - 1) % keyStride != 0) {
                    return;
                }
            }
        }
        keyNumbers[numKeys] = number;
        keyPositions[numKeys++] = position;
    }

    /**
     * @return where the last packet read ends in the file, -1 if unknown.
     */
    long getEndPosition() {
        return endPosition;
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
     * @return the packets read that have a timestamp and are shown.
     */
    long getTimedPackets() {
        return timedPackets;
    }

    /**
     * @return true if all the packets read that are shown have a presentation
     *         timestamp: the frames have theirs then, also from decoders with frame
     *         threads, which give a frame the decoding time of a later packet.
     */
    boolean hasPresentationTimes() {
        return timedPackets > 0 && ptsPackets == timedPackets;
    }

    /**
     * @return the packets read that have a timestamp and are flagged as keyframes.
     */
    long getKeyframeCount() {
        return keyframeCount;
    }

    /**
     * @return the earliest time of the first packets of the video that have one, in
     *         seconds, or NaN if unknown.
     */
    double getStart() {
        // In a tail scan only the first packet read is from the start of the video
        if (timedPackets == 0 || (tailOnly && !firstHasTime)) {
            return Double.NaN;
        }
        return start;
    }

    /**
     * @return the middle one of the times of the packets read, in seconds, in order, or
     *         NaN if none has one: a few of them may be wrong.
     */
    double getMiddleTime() {
        if (times == null || numTimes == 0) {
            return Double.NaN;
        }
        double[] ordered = Arrays.copyOf(times, numTimes);
        Arrays.sort(ordered);
        return ordered[(numTimes - 1) / 2];
    }

    /**
     * @return the latest end of the last packets read that have a time, in seconds,
     *         or NaN if there is none.
     */
    double getEnd() {
        if (timedPackets == 0) {
            return Double.NaN;
        }
        double end = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < Math.min(timedPackets, END_PACKETS); i++) {
            end = Math.max(end, lastEnds[i]);
        }
        return end;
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
     * @return true if many timestamps go back, so that they do not tell where the
     *         frames are: broken timestamps, as in some raw MPEG-4 streams, or
     *         fuzzed files.
     */
    boolean isDisordered() {
        return backward > Math.max(2, timedPackets / 20);
    }

    long getBackward() {
        return backward;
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

    /**
     * @return the numbers of key packets, counted from 0 in the order the packets
     *         are read, in order, or null if the whole video was not read or the
     *         positions of its packets are not known. Not all of them if there are
     *         many, but some at regular intervals.
     */
    long[] getKeyNumbers() {
        if (tailOnly || timeout || keyNumbers == null) {
            return null;
        }
        return Arrays.copyOf(keyNumbers, numKeys);
    }

    /**
     * @return the positions in the file of the key packets of
     *         {@link #getKeyNumbers()}, or null if they are not known.
     */
    long[] getKeyPositions() {
        if (tailOnly || timeout || keyPositions == null) {
            return null;
        }
        return Arrays.copyOf(keyPositions, numKeys);
    }

    /**
     * @return the earliest time of the first keyframe read and of the packets after
     *         it, NaN if unknown. Decoding starts at a keyframe, so nothing before
     *         it is shown, except the frames decoded after it that are shown before
     *         it.
     */
    double getKeyStart() {
        return keyStart;
    }

    /**
     * @return if the times of all the packets were kept, to find the gaps.
     */
    boolean hasTimes() {
        return times != null && !timeout;
    }

    /**
     * Finds the gaps of a video: times without frames, e.g. between the parts of a
     * recording or around a damaged part of a file.
     *
     * @param start
     *            of the time range, in seconds.
     * @param end
     *            of the time range, in seconds.
     * @param minDuration
     *            the frames last at least this, in seconds, when their duration is
     *            not known.
     * @param minGap
     *            shortest gap returned, in seconds. Not shorter than 10 frames: the
     *            decoder may give times between those of the packets.
     * @return the gaps inside the time range, in order, each as its start and end,
     *         or an empty list if the times of all the packets were not kept.
     */
    List<double[]> getGaps(double start, double end, double minDuration, double minGap) {
        List<double[]> gaps = new ArrayList<>();
        if (times == null || timeout || numTimes < 2) {
            return gaps;
        }
        if (sorted == null) {
            // Each key holds the time, in a unit that fits, and the index of the
            // packet
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < numTimes; i++) {
                min = Math.min(min, times[i]);
                max = Math.max(max, times[i]);
            }
            double unit = 1e-6;
            while ((max - min) / unit >= 0x1p42) {
                unit *= 10;
            }
            sorted = new long[numTimes];
            for (int i = 0; i < numTimes; i++) {
                sorted[i] = ((long) ((times[i] - min) / unit) << 21) | i;
            }
            Arrays.sort(sorted);
        }
        minGap = Math.max(minGap, 10 * minDuration);
        double shownUntil = Double.NEGATIVE_INFINITY;
        for (long key : sorted) {
            int i = (int) (key & ((1 << 21) - 1));
            double time = times[i];
            if (shownUntil > Double.NEGATIVE_INFINITY && time - shownUntil >= minGap) {
                double from = Math.max(start, shownUntil);
                double to = Math.min(end, time);
                if (to - from >= minGap) {
                    gaps.add(new double[] { from, to });
                }
            }
            shownUntil = Math.max(shownUntil, time + Math.max(durations[i], minDuration));
        }
        return gaps;
    }
}
