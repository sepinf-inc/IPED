package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_frame_alloc;
import static iped.engine.task.video.FFmpegApi.av_frame_free;
import static iped.engine.task.video.FFmpegApi.av_frame_move_ref;
import static iped.engine.task.video.FFmpegApi.av_frame_unref;
import static iped.engine.task.video.FFmpegApi.avcodec_descriptor_get;
import static iped.engine.task.video.FFmpegApi.avcodec_flush_buffers;
import static iped.engine.task.video.FFmpegApi.avcodec_free_context;
import static iped.engine.task.video.FFmpegApi.avcodec_receive_frame;
import static iped.engine.task.video.FFmpegApi.avcodec_send_packet;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_DEFAULT;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_NONREF;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EAGAIN;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EOF;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_FLV1;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_H263;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_H263P;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MPEG4;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MSMPEG4V1;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MSMPEG4V2;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MSMPEG4V3;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_RV30;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_RV40;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_SVQ3;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_WMV1;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_WMV2;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_PROP_INTRA_ONLY;
import static iped.engine.task.video.FFmpegHeaders.AV_FRAME_FLAG_KEY;
import static iped.engine.task.video.FFmpegHeaders.AV_NOPTS_VALUE;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Set;

import iped.engine.task.video.FFmpegApi.AVCodecContext;
import iped.engine.task.video.FFmpegApi.AVCodecDescriptor;
import iped.engine.task.video.FFmpegApi.AVFrame;
import iped.engine.task.video.FFmpegApi.AVRational;
import iped.engine.task.video.FFmpegApi.AVStream;
import iped.engine.task.video.PlayerVideoFilter.View;

/**
 * Decodes the video of the media player in a thread, and in another one shows
 * each frame when the clock of the player reaches its time.
 */
final class PlayerVideo {

    /**
     * Frames decoded ahead: the time to decode them varies.
     */
    private static final int MAX_FRAMES = 4;

    /**
     * Shortest interval between the frames shown while playing, in nanoseconds:
     * more than those of usual screens would not be seen, e.g. when playing fast.
     */
    private static final long MIN_INTERVAL = 12000000;

    /**
     * Differences of time below it are ignored, in seconds.
     */
    private static final double EPSILON = 0.0005;

    /**
     * How long before the time seeked to, in seconds, the frames that no other one
     * refers to are skipped.
     */
    private static final double SKIP_NONREF = 1;

    /**
     * How late the decoder must be, in seconds at normal speed, to skip the frames
     * that no other one refers to, and to skip all up to a keyframe that should
     * already be shown. If it gets that much later still, as it can't keep up, all
     * is skipped up to the next one. The second one is not final, for tests.
     */
    private static final double LATE = 0.1;
    static double veryLate = 1.5;

    /**
     * Time without frames, in seconds, from which what comes after it is late just by
     * its own time, however long ago the last frame decoded was: more than what
     * decoders hold.
     */
    private static final double MAX_HELD = 1;

    /**
     * Codecs whose decoders make broken frames, grey or with parts of others, if they
     * start at a frame that is not a keyframe, and tell which ones are keyframes.
     * Those of most of the other ones give nothing until a keyframe.
     */
    private static final Set<Integer> KEYFRAME_CODECS = Set.of(AV_CODEC_ID_MPEG4, AV_CODEC_ID_H263, AV_CODEC_ID_H263P,
            AV_CODEC_ID_FLV1, AV_CODEC_ID_MSMPEG4V1, AV_CODEC_ID_MSMPEG4V2, AV_CODEC_ID_MSMPEG4V3, AV_CODEC_ID_WMV1,
            AV_CODEC_ID_WMV2, AV_CODEC_ID_RV30, AV_CODEC_ID_RV40, AV_CODEC_ID_SVQ3);

    /**
     * Packets after which a video of which no frame could be decoded is taken as
     * damaged, if not even from its start: more than in the longest usual interval
     * between keyframes. Not final, for tests.
     */
    static int maxWithoutFrames = 600;

    /**
     * Errors at the end of the video after which the decoder is taken as having no
     * other frames: more than the packets that its threads hold.
     */
    private static final int MAX_END_ERRORS = 100;

    /**
     * Longest duration of a frame that is believed, in seconds.
     */
    private static final double MAX_SECONDS = 60;

    /**
     * Time without frames, in seconds, that is skipped if there is no audio to hear
     * meanwhile, e.g. in recordings started by movement.
     */
    private static final double MAX_GAP = 30;

    /**
     * Difference between the time of a frame and the one being played, in seconds at
     * normal speed, from which they are not of the same timeline: e.g. its timestamp
     * is damaged, or the file has several recordings, each with its own times.
     */
    private static final double MAX_DIFFERENCE = 10;

    /**
     * Longest time, in nanoseconds, decoding frames that are not shown after
     * seeking. After it they are, even if before the time seeked to.
     */
    private static final long MAX_SKIPPING = 20000000000L;

    /**
     * A decoded frame, or the end of the video.
     */
    private static final class Frame {
        // Null at the end
        final AVFrame frame;
        final int serial;
        final double time;
        final double seconds;
        final int[] matrix;
        // First one after seeking or opening: shown at once
        boolean first;
        // If since the last seek the times went back, before it or with it
        boolean back;

        Frame(AVFrame frame, int serial, double time, double seconds, int[] matrix) {
            this.frame = frame;
            this.serial = serial;
            this.time = time;
            this.seconds = seconds;
            this.matrix = matrix;
        }

        void free() {
            if (frame != null) {
                av_frame_free(frame);
            }
        }
    }

    private final PlayerEngine engine;
    private final Object lock;
    final int index;
    private final double timeBase;
    private final double frameSeconds;
    private final boolean canSkipNonRef;
    private final boolean intraOnly;
    private final boolean damaged;
    private final PlayerVideoFilter filter;
    private AVCodecContext decoder;
    private Thread decoderThread;
    private Thread presenterThread;

    // Guarded by the lock of the engine
    final PlayerPackets packets = new PlayerPackets();
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    // If the first frame after the last seek was shown
    private boolean ready;
    // If all were shown
    private boolean finished;
    // If the next frame must be shown although the player is paused
    // Frames still to be shown while the player is paused
    private int steps;
    private double shownTime = Double.NaN;
    private boolean anyShown;
    // Time of the keyframe from which it goes on after skipping what comes before
    // it, until that is shown: infinite if it was not found yet. Else NaN
    private double jumpTime = Double.NaN;
    private boolean failed;
    // If the decoder was given any packet since the last seek
    private boolean given;
    // If it is closed while the engine goes on, e.g. replaced by another one
    private boolean stopped;
    private long shownCount;
    private long droppedCount;

    // Of the decoder thread
    private int serial = -1;
    private double skipTo = Double.NaN;
    private long skippingSince;
    // If all packets are decoded, as no keyframe was found near the time seeked to
    private boolean fromStart;
    // If the codec is one of KEYFRAME_CODECS, and if the frames are dropped until a
    // keyframe
    private boolean needsKeyframe;
    private boolean waitKeyframe;
    // If the packets are skipped up to a keyframe, and the least late that the
    // decoder was since it is very late, in seconds, or NaN
    private boolean jumping;
    private double leastLate = Double.NaN;
    // Latest time of the packets given to the decoder, and if it still has frames of
    // before it, which it gives after getting others
    private double givenTime = Double.NaN;
    private volatile boolean holding;
    private AVFrame held;
    private Frame heldFrame;
    // Last packet not decoded for being before the time seeked to, of a codec whose
    // packets do not need others: decoded if there are no more
    private PlayerPackets.Entry skipped;
    private boolean firstOfSerial;
    // Packets given to the decoder since the last seek without any frame
    private int withoutFrames;
    private double lastTime = Double.NaN;
    private double lastSeconds;
    // If since the last seek the times went back, to those of another timeline
    private boolean wentBack;
    private int[] lastMatrix;
    // Of the first frame of the file, if it was decoded
    private double startTime = Double.NaN;

    // Of the thread that shows the frames: the last ones skipped since one was shown
    private final ArrayDeque<Frame> unseen = new ArrayDeque<>();

    /**
     * @param decoder
     *            open, freed when this is closed.
     * @param frameRate
     *            0 if it is not known.
     * @param damaged
     *            if the decoder shows the damaged frames.
     */
    PlayerVideo(PlayerEngine engine, AVStream stream, int index, AVCodecContext decoder, double frameRate,
            int filterThreads, boolean damaged) {
        this.engine = engine;
        this.damaged = damaged;
        this.lock = engine.lock;
        this.index = index;
        this.decoder = decoder;
        AVRational base = stream.time_base();
        timeBase = base.num() / (double) base.den();
        // Some files have absurd frame rates
        frameSeconds = frameRate > 0.01 && frameRate < 1000 ? 1 / frameRate : 0.04;
        int codec = stream.codecpar().codec_id();
        canSkipNonRef = FFmpegVideo.NONREF_CODECS.contains(codec);
        AVCodecDescriptor descriptor = avcodec_descriptor_get(codec);
        intraOnly = descriptor != null && (descriptor.props() & AV_CODEC_PROP_INTRA_ONLY) != 0;
        needsKeyframe = KEYFRAME_CODECS.contains(codec);
        filter = new PlayerVideoFilter(FFmpegVideo.getCropFilter(stream.codecpar(), 0), base,
                stream.sample_aspect_ratio(), filterThreads);
    }

    void start() {
        decoderThread = new Thread(this::runDecoder, "PlayerVideoDecoder");
        decoderThread.setDaemon(true);
        decoderThread.start();
        presenterThread = new Thread(this::runPresenter, "PlayerVideoPresenter");
        presenterThread.setDaemon(true);
        presenterThread.setPriority(Thread.MAX_PRIORITY - 1);
        presenterThread.start();
    }

    /**
     * Stops the threads, waits for them to end and frees all.
     */
    void close() throws InterruptedException {
        synchronized (lock) {
            stopped = true;
            lock.notifyAll();
        }
        if (decoderThread != null) {
            decoderThread.join();
        }
        if (presenterThread != null) {
            presenterThread.join();
        }
        synchronized (lock) {
            packets.clear();
            clearFrames();
        }
        if (decoder != null) {
            avcodec_free_context(decoder);
            decoder = null;
        }
    }

    boolean showsDamaged() {
        return damaged;
    }

    // Called with the lock held

    boolean isReady() {
        return ready || finished || failed;
    }

    boolean isFinished() {
        return finished || failed;
    }

    /**
     * @return if no frame could be shown, up to the end.
     */
    boolean isEmpty() {
        return failed || (finished && !anyShown);
    }

    /**
     * @return if the decoder has all that was read of the video since the last seek,
     *         and there is nothing to show yet.
     */
    boolean isWaiting() {
        return given && packets.isEmpty() && !isReady();
    }

    /**
     * @return if the decoder has all that was read of the video, and will not give
     *         the last frames of it before getting others.
     */
    boolean needsMore() {
        return holding && packets.isEmpty() && !finished && !failed;
    }

    /**
     * @return if a part of the video is being skipped up to a keyframe: what is shown
     *         is of before it.
     */
    boolean isJumping() {
        return !Double.isNaN(jumpTime);
    }

    /**
     * @return if any frame was shown since the file was opened.
     */
    boolean isAnyShown() {
        return anyShown;
    }

    /**
     * @return the time of the frame shown, or NaN if there is none.
     */
    double getShownTime() {
        return shownTime;
    }

    long getShownCount() {
        return shownCount;
    }

    long getDroppedCount() {
        return droppedCount;
    }

    /**
     * Discards all because of a seek.
     */
    void reset() {
        packets.clear();
        clearFrames();
        ready = false;
        finished = false;
        steps = 0;
        jumpTime = Double.NaN;
        given = false;
    }

    private void clearFrames() {
        for (Frame frame : frames) {
            frame.free();
        }
        frames.clear();
    }

    /**
     * Shows the next frame while the player is paused.
     */
    void step() {
        steps++;
        lock.notifyAll();
    }

    /**
     * @param time
     *            of the frame shown, or that is going to be, in seconds.
     * @return the time of the one that will be shown after the steps asked, about.
     */
    double getSteppedTime(double time) {
        return time + steps * frameSeconds;
    }

    double getFrameSeconds() {
        return frameSeconds;
    }

    /**
     * @return if there is nothing to show while the player reads the video.
     */
    private boolean isStarving() {
        return frames.isEmpty() && packets.isEmpty() && !Double.isNaN(shownTime)
                && engine.clock.get() > shownTime + frameSeconds + LATE;
    }

    // The thread that decodes

    private void runDecoder() {
        AVFrame frame = av_frame_alloc();
        held = av_frame_alloc();
        try {
            if (frame == null || held == null) {
                throw new IOException("Out of memory");
            }
            while (true) {
                PlayerPackets.Entry entry = take();
                if (entry == null) {
                    return;
                }
                try {
                    decode(entry, frame);
                } finally {
                    if (entry != skipped) {
                        entry.free();
                    }
                }
            }
        } catch (InterruptedException e) {
            // closing
        } catch (IOException | RuntimeException e) {
            fail(e);
        } finally {
            setSkipped(null);
            av_frame_free(frame);
            av_frame_free(held);
        }
    }

    private void fail(Exception e) {
        FFmpegLibs.log("Video failed", e);
        synchronized (lock) {
            failed = true;
            packets.clear();
            engine.update();
        }
    }

    boolean isFailed() {
        return failed;
    }

    /**
     * @return the next packet, or null if the engine is closing.
     */
    private PlayerPackets.Entry take() throws IOException, InterruptedException {
        synchronized (lock) {
            while (true) {
                if (engine.isClosing() || failed || stopped) {
                    return null;
                }
                PlayerPackets.Entry entry = packets.poll();
                if (entry != null) {
                    given |= !entry.isEnd();
                    lock.notifyAll();
                    return entry;
                }
                if (heldFrame != null && engine.isNextFrameFar()) {
                    // The last one before the time seeked to is the one to show
                    skipTo = Double.NaN;
                    putHeld();
                } else {
                    lock.wait();
                }
            }
        }
    }

    private void decode(PlayerPackets.Entry entry, AVFrame frame) throws IOException, InterruptedException {
        if (entry.serial() != serial) {
            avcodec_flush_buffers(decoder);
            av_frame_unref(held);
            heldFrame = null;
            setSkipped(null);
            serial = entry.serial();
            skipTo = engine.getSkipTime(serial);
            skippingSince = System.nanoTime();
            fromStart = engine.isAtStart(serial);
            firstOfSerial = true;
            withoutFrames = 0;
            lastTime = Double.NaN;
            wentBack = false;
            // Seeking may go to any packet: in formats without an index, or whose index
            // tells that all are keyframes
            waitKeyframe = needsKeyframe && !fromStart && !damaged;
            jumping = false;
            leastLate = Double.NaN;
            givenTime = Double.NaN;
            holding = false;
        }
        if (!entry.isEnd()) {
            int discard = chooseDiscard(entry);
            if (discard == Integer.MAX_VALUE) {
                setSkipped(entry);
                return;
            }
            decoder.skip_frame(discard);
            if (!(entry.time() <= givenTime)) {
                givenTime = entry.time();
            }
        } else if (skipped != null && heldFrame == null && !Double.isNaN(skipTo)) {
            avcodec_send_packet(decoder, skipped.packet());
        }
        setSkipped(null);
        // Errors are like corrupt packets: skipped
        avcodec_send_packet(decoder, entry.packet());
        if (!entry.isEnd() && withoutFrames >= 0 && ++withoutFrames > maxWithoutFrames && !damaged) {
            if (!fromStart && engine.seekEarlier(serial)) {
                // Its keyframes are far apart
                return;
            }
            // Not even when the end of the file is far: e.g. there is audio
            synchronized (lock) {
                if (!engine.isStale(serial)) {
                    engine.videoUndecodable();
                }
            }
            return;
        }
        int errors = 0;
        while (true) {
            int ret = avcodec_receive_frame(decoder, frame);
            if (ret < 0) {
                if (entry.isEnd() && ret != AVERROR_EOF && ret != AVERROR_EAGAIN && ++errors < MAX_END_ERRORS) {
                    // With several threads, what was given last comes at the end: after a damaged
                    // packet there may be others
                    continue;
                }
                break;
            }
            try {
                if (!decoded(frame)) {
                    return;
                }
            } finally {
                av_frame_unref(frame);
            }
        }
        holding = lastTime < givenTime - EPSILON;
        if (entry.isEnd()) {
            holding = false;
            if (heldFrame != null) {
                // The last frame, if the time seeked to is after it
                putHeld();
            } else if ((firstOfSerial || !Double.isNaN(skipTo)) && engine.seekEarlier(serial)) {
                // There is nothing so near the end, e.g. in a truncated file, or no keyframe
                return;
            } else if (firstOfSerial && engine.reopenAtStart(serial)) {
                return;
            }
            put(new Frame(null, serial, Double.isNaN(lastTime) ? 0 : lastTime + lastSeconds, 0, null));
            // To decode again after a seek
            avcodec_flush_buffers(decoder);
        }
    }

    private void setSkipped(PlayerPackets.Entry entry) {
        if (skipped != null) {
            skipped.free();
        }
        skipped = entry;
    }

    /**
     * @return the frames that the decoder must skip, as a value of AVDiscard, or
     *         Integer.MAX_VALUE if the packet must not be decoded.
     */
    private int chooseDiscard(PlayerPackets.Entry entry) throws InterruptedException {
        double time = entry.time();
        if (!Double.isNaN(skipTo)) {
            // Frames long before the one wanted are decoded only if others need
            // them
            if (!Double.isNaN(time) && time < skipTo - SKIP_NONREF) {
                return intraOnly && !fromStart ? Integer.MAX_VALUE
                        : canSkipNonRef ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
            }
            return AVDISCARD_DEFAULT;
        }
        boolean running;
        double speed;
        synchronized (lock) {
            running = engine.isRunning();
            speed = Math.max(1, engine.getSpeed());
        }
        if (jumping) {
            return jump(entry);
        }
        if (!running || firstOfSerial || Double.isNaN(lastTime)) {
            return AVDISCARD_DEFAULT;
        }
        if (time < lastTime - MAX_DIFFERENCE) {
            wentBack = true;
        }
        double now = engine.clock.get();
        double late = now - (intraOnly || time - lastTime > MAX_HELD ? time : lastTime);
        if (time >= now || (wentBack && late > MAX_DIFFERENCE * speed)) {
            // Read ahead, however long ago the last frame was, e.g. in slides, or of
            // another timeline
            leastLate = Double.NaN;
            return AVDISCARD_DEFAULT;
        }
        if (intraOnly) {
            return late > LATE * speed ? Integer.MAX_VALUE : AVDISCARD_DEFAULT;
        }
        leastLate = !(late > veryLate * speed) ? Double.NaN
                : Double.isNaN(leastLate) ? late : Math.min(leastLate, late);
        if (!Double.isNaN(leastLate)) {
            // Without a keyframe to go on from, decoding all may be fast enough not to be
            // late anymore, e.g. if the computer was busy for a while
            boolean slow = late > leastLate + veryLate * speed;
            synchronized (lock) {
                jumping = (slow || packets.hasKeyframeBefore(now)) && !engine.isStale(serial);
                if (jumping) {
                    jumpTime = Double.POSITIVE_INFINITY;
                }
            }
            if (jumping) {
                holding = false;
                return jump(entry);
            }
        }
        return canSkipNonRef && late > LATE * speed ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
    }

    /**
     * Skips the packets up to a keyframe, the last one read of those that should
     * already be shown, or else the next one. What refers to the skipped ones would
     * be decoded with parts of other pictures.
     *
     * @return as {@link #chooseDiscard}.
     */
    private int jump(PlayerPackets.Entry entry) throws InterruptedException {
        boolean known = !Double.isNaN(entry.time());
        double time = known ? entry.time() : lastTime + lastSeconds;
        synchronized (lock) {
            double wait;
            while (!entry.isKeyframe() && !engine.isStale(serial) && !failed && !stopped
                    && (wait = time - engine.clock.get()) > 0 && !isPassed(time, wait)) {
                // Not before its time: a keyframe of long after would be reached at once
                lock.wait((long) Math.min(50, 1 + 1000 * wait / Math.max(1, engine.getSpeed())));
            }
            if (!entry.isKeyframe() || packets.hasKeyframeBefore(engine.clock.get()) || engine.isStale(serial)) {
                if (!known) {
                    lastTime = time;
                }
                return Integer.MAX_VALUE;
            }
            // If its time is wrong, any frame of after now
            jumpTime = Math.min(time, engine.clock.get());
        }
        jumping = false;
        leastLate = Double.NaN;
        // As after seeking to it
        avcodec_flush_buffers(decoder);
        waitKeyframe = needsKeyframe;
        if (known) {
            lastTime = time;
        }
        return AVDISCARD_DEFAULT;
    }

    /**
     * Called with the lock held, while packets are skipped, for one that is not a
     * keyframe.
     *
     * @param time
     *            of the packet, in seconds.
     * @param ahead
     *            how much it is after the one being played.
     * @return if that time is not waited for, because it is wrong or because there is
     *         nothing until then: in this case, the player goes on from it.
     */
    private boolean isPassed(double time, double ahead) {
        if (ahead > MAX_DIFFERENCE / 2 && packets.hasBefore(time - MAX_DIFFERENCE / 2)) {
            // What comes after it is of long before it
            return true;
        }
        if (ahead > MAX_GAP && !engine.isHeard() && engine.isRunning() && engine.isReadAhead()) {
            // As in getWait(). What comes after it is also after the gap, and is played
            // at its own pace. If nothing does, its time may be wrong
            if (packets.hasBefore(Double.POSITIVE_INFINITY) || !engine.isAfterEnd(time)) {
                engine.clock.set(time);
                lock.notifyAll();
            }
            return true;
        }
        return false;
    }

    /**
     * Takes a frame given by the decoder.
     *
     * @return false if it is not wanted anymore, after a seek.
     */
    private boolean decoded(AVFrame frame) throws IOException, InterruptedException {
        if (!FFmpegVideo.isWhole(frame)) {
            // As if it was not decoded
            return true;
        }
        boolean keyframe = (frame.flags() & AV_FRAME_FLAG_KEY) != 0;
        if (waitKeyframe && !keyframe) {
            // Decoded without those it refers to
            return !engine.isStaleNow(serial);
        }
        waitKeyframe = false;
        if (fromStart && Double.isNaN(lastTime) && !keyframe) {
            // Not told in this video, or cut before it
            needsKeyframe = false;
        }
        // Decodable
        withoutFrames = -1;
        long pts = frame.best_effort_timestamp();
        double time = pts == AV_NOPTS_VALUE ? Double.NaN : engine.getTime(pts * timeBase);
        if (Double.isNaN(time)) {
            // Follows the one before it, or is where it seeked to
            time = Double.isNaN(lastTime) ? engine.getSeekTime(serial) : lastTime + lastSeconds;
        }
        double seconds = frame.duration() > 0 ? frame.duration() * timeBase : frameSeconds;
        if (seconds > MAX_SECONDS || seconds * 8 < frameSeconds) {
            // Not reliable, e.g. 1 unit of the time base of a raw stream
            seconds = frameSeconds;
        }
        if (time < lastTime - MAX_DIFFERENCE) {
            wentBack = true;
        }
        lastTime = time;
        lastSeconds = seconds;
        if (Double.isNaN(startTime) && fromStart) {
            startTime = time;
        }
        int[] matrix = FFmpegVideo.prepareFrame(frame);
        if (matrix != null) {
            // When the matrix is gone, the last one goes on being used
            lastMatrix = matrix;
        }

        if (!Double.isNaN(skipTo)) {
            if (time > skipTo + MAX_DIFFERENCE && heldFrame != null && isFollowedBy(time - MAX_DIFFERENCE / 2)) {
                // A wrong time, not yet the one seeked to
                return !engine.isStaleNow(serial);
            }
            if (time <= skipTo + EPSILON && System.nanoTime() - skippingSince < MAX_SKIPPING) {
                // Shown if the next one is after the time seeked to
                av_frame_unref(held);
                av_frame_move_ref(held, frame);
                heldFrame = new Frame(held, serial, time, seconds, lastMatrix);
                return !engine.isStaleNow(serial);
            }
            boolean none = heldFrame == null;
            if (none && !(skipTo < startTime) && engine.seekEarlier(serial)) {
                // It found a keyframe after the time asked
                return false;
            }
            skipTo = Double.NaN;
            if (!none && !putHeld()) {
                return false;
            }
        }
        AVFrame copy = av_frame_alloc();
        if (copy == null) {
            throw new IOException("Out of memory");
        }
        av_frame_move_ref(copy, frame);
        return put(new Frame(copy, serial, time, seconds, lastMatrix));
    }

    private boolean putHeld() throws IOException, InterruptedException {
        AVFrame copy = av_frame_alloc();
        if (copy == null) {
            throw new IOException("Out of memory");
        }
        av_frame_move_ref(copy, held);
        Frame frame = new Frame(copy, serial, heldFrame.time, heldFrame.seconds, heldFrame.matrix);
        heldFrame = null;
        return put(frame);
    }

    /**
     * Gives a frame to the thread that shows them, waiting if it has enough.
     *
     * @return false if it is not wanted anymore, after a seek.
     */
    private boolean put(Frame frame) throws InterruptedException {
        frame.first = firstOfSerial;
        frame.back = wentBack;
        firstOfSerial = false;
        synchronized (lock) {
            while (!engine.isStale(serial) && !failed && !stopped && frames.size() >= MAX_FRAMES) {
                lock.wait();
            }
            if (engine.isStale(serial) || failed || stopped) {
                frame.free();
                return false;
            }
            frames.addLast(frame);
            lock.notifyAll();
            return true;
        }
    }

    // The thread that shows the frames

    private void runPresenter() {
        AVFrame picture = av_frame_alloc();
        Frame shown = null;
        View shownView = null;
        try {
            if (picture == null) {
                throw new IOException("Out of memory");
            }
            // Time that filtering and sending a frame takes, in seconds
            double cost = 0;
            long lastNanos = System.nanoTime() - MIN_INTERVAL;
            while (true) {
                Frame frame = null;
                View view;
                synchronized (lock) {
                    while (true) {
                        if (engine.isClosing() || failed || stopped) {
                            return;
                        }
                        view = engine.getView();
                        if (shown != null && !view.equals(shownView)) {
                            // The same one again, as it is now wanted
                            break;
                        }
                        checkUnseen();
                        frame = frames.peekFirst();
                        long wait = getWait(frame, cost, lastNanos);
                        if (wait == 0) {
                            frames.pollFirst();
                            lock.notifyAll();
                            break;
                        }
                        frame = null;
                        lock.wait(wait < 0 ? 0 : wait);
                    }
                }
                boolean again = frame == null;
                if (!again && frame.frame == null) {
                    finish(frame);
                    continue;
                }
                long begin = System.nanoTime();
                if (!again && isSkipped(frame, cost, begin - lastNanos)) {
                    unseen.addLast(frame);
                    trimUnseen();
                    continue;
                }
                lastNanos = begin;
                Frame next = again ? shown : frame;
                shownView = view;
                boolean ok = false;
                boolean stale = false;
                try {
                    if (filter.apply(next.frame, next.matrix, view, picture)) {
                        // Not if a seek was asked meanwhile
                        stale = !again && engine.isStaleNow(next.serial);
                        if (!stale) {
                            engine.show(picture, next.time);
                            ok = true;
                        }
                    }
                } catch (IOException e) {
                    // e.g. a frame whose format the filters do not take
                    FFmpegLibs.log("Frame not shown", e);
                } finally {
                    av_frame_unref(picture);
                }
                if (stale) {
                    frame.free();
                } else if (!again) {
                    cost += ((System.nanoTime() - begin) * 1e-9 - cost) / 10;
                    if (shown != null) {
                        shown.free();
                    }
                    clearUnseen();
                    shown = frame;
                    shown(frame, ok);
                }
            }
        } catch (InterruptedException e) {
            // closing
        } catch (IOException | RuntimeException e) {
            fail(e);
        } finally {
            if (shown != null) {
                shown.free();
            }
            clearUnseen();
            av_frame_free(picture);
            filter.close();
        }
    }

    /**
     * Called with the lock held.
     *
     * @param frame
     *            the next one, or null if there is none yet.
     * @param cost
     *            time that showing it takes, in seconds.
     * @param lastNanos
     *            when the last one was shown.
     * @return 0 if it must be taken now, else how long to wait, in milliseconds, or
     *         -1 to wait until something changes.
     */
    private long getWait(Frame frame, double cost, long lastNanos) {
        boolean running = engine.isRunning();
        if (frame == null) {
            if (running && finished && !engine.isHeard()) {
                engine.checkEnd();
            } else if (running && isStarving()) {
                engine.startBuffering();
            }
            return running ? 20 : -1;
        }
        if (frame.first || steps > 0) {
            return 0;
        }
        if (!running) {
            // If the decoder was late, up to the time at which it was paused
            return isBeforePause(frame) ? 0 : -1;
        }
        double speed = engine.clock.getSpeed();
        double difference = frame.time - engine.clock.get();
        double delay = difference / speed - cost;
        boolean behind = frame.back && difference < -MAX_DIFFERENCE * Math.max(1, speed);
        if (difference > MAX_DIFFERENCE * Math.max(1, speed) ? goesBack(frame) : behind && engine.isHeard()) {
            // Its time can't be compared to that being heard: after the one before it
            delay = frame.seconds / speed - (System.nanoTime() - lastNanos) * 1e-9 - cost;
        } else if ((behind || difference > MAX_GAP) && !engine.isHeard()) {
            engine.clock.set(frame.time);
            delay = 0;
        }
        return delay < 0.0005 ? 0 : Math.max(1, (long) (delay * 1000));
    }

    /**
     * Called with the lock held, while the player is paused.
     *
     * @param frame
     *            the next one, or null if there is none yet.
     * @return if it should be the one shown, or already have been.
     */
    private boolean isBeforePause(Frame frame) {
        return frame != null && frame.frame != null && !frame.back && frame.time > shownTime
                && frame.time <= engine.clock.get();
    }

    /**
     * Called with the lock held, from the thread that shows the frames. If the player
     * was paused before the time of the next frame, the last ones skipped are not
     * skipped anymore.
     */
    private void checkUnseen() {
        if (unseen.isEmpty()) {
            return;
        }
        boolean paused = !engine.isRunning();
        if (engine.isStale(unseen.peekLast().serial) || (paused && isBeforePause(frames.peekFirst()))) {
            clearUnseen();
        } else if (paused) {
            trimUnseen();
            Frame frame;
            while ((frame = unseen.pollLast()) != null) {
                if (frame.back || frame.time <= shownTime) {
                    frame.free();
                } else {
                    frames.addFirst(frame);
                }
            }
        }
    }

    /**
     * Frees the frames skipped that would not be shown if the player was paused now:
     * those before the last one whose time came.
     */
    private void trimUnseen() {
        double now = engine.clock.get();
        int count = Math.max(0, unseen.size() - MAX_FRAMES);
        int i = 0;
        for (Frame frame : unseen) {
            if (frame.time <= now) {
                count = Math.max(count, i);
            }
            i++;
        }
        for (; count > 0; count--) {
            unseen.pollFirst().free();
        }
    }

    private void clearUnseen() {
        Frame frame;
        while ((frame = unseen.pollFirst()) != null) {
            frame.free();
        }
    }

    /**
     * Called with the lock held.
     *
     * @return if a frame of before a time is still to be shown, in what was read.
     */
    boolean isAnyBefore(double time) {
        for (Frame other : frames) {
            if (other.frame != null && other.time < time) {
                return true;
            }
        }
        return packets.hasBefore(time);
    }

    /**
     * @return if there is something before a time in what was read.
     */
    private boolean isFollowedBy(double time) {
        synchronized (lock) {
            return packets.hasBefore(time);
        }
    }

    /**
     * @return if what comes after a frame is long before it, so that its time is
     *         wrong, instead of there being none for a long time before it.
     */
    private boolean goesBack(Frame frame) {
        return isAnyBefore(frame.time - MAX_DIFFERENCE / 2);
    }

    /**
     * @param interval
     *            since the last frame was shown, in nanoseconds.
     * @return if a frame must be skipped, because it is time to show the next one,
     *         or too soon after the last one, unless the next one is far.
     */
    private boolean isSkipped(Frame frame, double cost, long interval) {
        synchronized (lock) {
            if (frame.first || steps > 0) {
                return false;
            }
            Frame next = frames.peekFirst();
            if (!engine.isRunning()) {
                return isBeforePause(next);
            }
            double speed = engine.clock.getSpeed();
            if (interval < MIN_INTERVAL && next != null && next.frame != null
                    && next.time - frame.time < 2e-9 * MIN_INTERVAL * Math.max(1, speed)) {
                return true;
            }
            double late = next == null ? 0 : engine.clock.get() + cost * speed - next.time;
            if (next == null || next.frame == null || late < 0
                    || next.back && late > MAX_DIFFERENCE * Math.max(1, speed)) {
                return false;
            }
            droppedCount++;
            return true;
        }
    }

    private void shown(Frame frame, boolean ok) {
        synchronized (lock) {
            if (engine.isStale(frame.serial)) {
                return;
            }
            shownTime = frame.time;
            if (frame.time >= jumpTime - EPSILON) {
                jumpTime = Double.NaN;
            }
            anyShown |= ok;
            shownCount++;
            if (steps > 0 && !frame.first) {
                steps--;
                engine.stepped(frame.time);
            }
            if (!ready) {
                ready = true;
                engine.videoStarted(frame.time, frame.seconds);
            }
            engine.update();
        }
    }

    private void finish(Frame end) {
        synchronized (lock) {
            if (engine.isStale(end.serial)) {
                return;
            }
            steps = 0;
            finished = true;
            if (!ready) {
                engine.videoStarted(Double.NaN, 0);
            }
            engine.update();
        }
    }
}
