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
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_NONKEY;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_NONREF;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_PROP_INTRA_ONLY;
import static iped.engine.task.video.FFmpegHeaders.AV_NOPTS_VALUE;

import java.io.IOException;
import java.util.ArrayDeque;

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
     * that no other one refers to, and to skip all but the keyframes.
     */
    private static final double LATE = 0.1;
    private static final double VERY_LATE = 1.5;

    /**
     * Packets after which a video of which no frame could be decoded is taken as
     * damaged: more than in the longest usual interval between keyframes.
     */
    private static final int MAX_WITHOUT_FRAMES = 600;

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
    private boolean step;
    private double shownTime = Double.NaN;
    private boolean anyShown;
    private boolean failed;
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
    private int[] lastMatrix;
    // Of the first frame of the file, if it was decoded
    private double startTime = Double.NaN;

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
        step = false;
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
        step = true;
        lock.notifyAll();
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
    private PlayerPackets.Entry take() throws InterruptedException {
        synchronized (lock) {
            while (true) {
                if (engine.isClosing() || failed || stopped) {
                    return null;
                }
                PlayerPackets.Entry entry = packets.poll();
                if (entry != null) {
                    lock.notifyAll();
                    return entry;
                }
                lock.wait();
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
        }
        if (!entry.isEnd()) {
            int discard = chooseDiscard(entry);
            if (discard == Integer.MAX_VALUE) {
                setSkipped(entry);
                return;
            }
            decoder.skip_frame(discard);
        } else if (skipped != null && heldFrame == null && !Double.isNaN(skipTo)) {
            avcodec_send_packet(decoder, skipped.packet());
        }
        setSkipped(null);
        // Errors are like corrupt packets: skipped
        avcodec_send_packet(decoder, entry.packet());
        if (!entry.isEnd() && withoutFrames >= 0 && ++withoutFrames > MAX_WITHOUT_FRAMES && !damaged) {
            // Not even when the end of the file is far: e.g. there is audio
            synchronized (lock) {
                if (!engine.isStale(serial)) {
                    engine.videoUndecodable();
                }
            }
            return;
        }
        while (avcodec_receive_frame(decoder, frame) >= 0) {
            try {
                if (!decoded(frame)) {
                    return;
                }
            } finally {
                av_frame_unref(frame);
            }
        }
        if (entry.isEnd()) {
            if (heldFrame != null) {
                // The last frame, if the time seeked to is after it
                putHeld();
            } else if (!Double.isNaN(skipTo) && engine.seekEarlier(serial)) {
                // There is nothing so near the end, e.g. in a truncated file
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
    private int chooseDiscard(PlayerPackets.Entry entry) {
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
        if (!running || firstOfSerial || Double.isNaN(lastTime)) {
            return AVDISCARD_DEFAULT;
        }
        double now = engine.clock.get();
        if (intraOnly) {
            return !Double.isNaN(time) && now - time > LATE * speed ? Integer.MAX_VALUE : AVDISCARD_DEFAULT;
        }
        double late = now - lastTime;
        if (late > VERY_LATE * speed) {
            return AVDISCARD_NONKEY;
        }
        return canSkipNonRef && late > LATE * speed ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
    }

    /**
     * Takes a frame given by the decoder.
     *
     * @return false if it is not wanted anymore, after a seek.
     */
    private boolean decoded(AVFrame frame) throws IOException, InterruptedException {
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
                        frame = frames.peekFirst();
                        long wait = getWait(frame, cost);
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
                    frame.free();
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
     * @return 0 if it must be taken now, else how long to wait, in milliseconds, or
     *         -1 to wait until something changes.
     */
    private long getWait(Frame frame, double cost) {
        boolean running = engine.isRunning();
        if (frame == null) {
            if (running && isStarving()) {
                engine.startBuffering();
            }
            return running ? 20 : -1;
        }
        if (frame.first || step) {
            return 0;
        }
        if (!running) {
            return -1;
        }
        if (frame.time - engine.clock.get() > MAX_GAP && !engine.isHeard()) {
            engine.clock.set(frame.time);
        }
        double delay = (frame.time - engine.clock.get()) / engine.clock.getSpeed() - cost;
        return delay < 0.0005 ? 0 : Math.max(1, (long) (delay * 1000));
    }

    /**
     * @param interval
     *            since the last frame was shown, in nanoseconds.
     * @return if a frame must be skipped, because it is time to show the next one,
     *         or too soon after the last one.
     */
    private boolean isSkipped(Frame frame, double cost, long interval) {
        synchronized (lock) {
            if (frame.first || step || !engine.isRunning()) {
                return false;
            }
            Frame next = frames.peekFirst();
            if (interval < MIN_INTERVAL && next != null && next.frame != null) {
                return true;
            }
            if (next == null || next.frame == null || next.time > engine.clock.get() + cost * engine.clock.getSpeed()) {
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
            anyShown |= ok;
            shownCount++;
            if (step && !frame.first) {
                step = false;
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
            step = false;
            finished = true;
            if (!ready) {
                engine.videoStarted(Double.NaN, 0);
            }
            engine.update();
        }
    }
}
