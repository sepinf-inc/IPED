package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_dict_free;
import static iped.engine.task.video.FFmpegApi.av_dict_set;
import static iped.engine.task.video.FFmpegApi.av_find_best_stream;
import static iped.engine.task.video.FFmpegApi.av_guess_frame_rate;
import static iped.engine.task.video.FFmpegApi.av_packet_alloc;
import static iped.engine.task.video.FFmpegApi.av_packet_free;
import static iped.engine.task.video.FFmpegApi.av_packet_move_ref;
import static iped.engine.task.video.FFmpegApi.av_packet_unref;
import static iped.engine.task.video.FFmpegApi.av_read_frame;
import static iped.engine.task.video.FFmpegApi.avcodec_alloc_context3;
import static iped.engine.task.video.FFmpegApi.avcodec_descriptor_get;
import static iped.engine.task.video.FFmpegApi.avcodec_find_decoder;
import static iped.engine.task.video.FFmpegApi.avcodec_free_context;
import static iped.engine.task.video.FFmpegApi.avcodec_open2;
import static iped.engine.task.video.FFmpegApi.avcodec_parameters_to_context;
import static iped.engine.task.video.FFmpegApi.avformat_find_stream_info;
import static iped.engine.task.video.FFmpegApi.avformat_seek_file;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_ALL;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_DEFAULT;
import static iped.engine.task.video.FFmpegHeaders.AVFMT_DURATION_FROM_BITRATE;
import static iped.engine.task.video.FFmpegHeaders.AVFMT_NO_BYTE_SEEK;
import static iped.engine.task.video.FFmpegHeaders.AVMEDIA_TYPE_AUDIO;
import static iped.engine.task.video.FFmpegHeaders.AVSEEK_FLAG_BYTE;
import static iped.engine.task.video.FFmpegHeaders.AV_NOPTS_VALUE;
import static iped.engine.task.video.FFmpegHeaders.AV_PKT_FLAG_KEY;
import static iped.engine.task.video.FFmpegHeaders.AV_TIME_BASE;
import static java.lang.foreign.ValueLayout.ADDRESS;

import java.io.Closeable;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import iped.engine.task.video.FFmpegApi.AVCodec;
import iped.engine.task.video.FFmpegApi.AVCodecContext;
import iped.engine.task.video.FFmpegApi.AVCodecDescriptor;
import iped.engine.task.video.FFmpegApi.AVCodecParameters;
import iped.engine.task.video.FFmpegApi.AVDictionary;
import iped.engine.task.video.FFmpegApi.AVFormatContext;
import iped.engine.task.video.FFmpegApi.AVFrame;
import iped.engine.task.video.FFmpegApi.AVPacket;
import iped.engine.task.video.FFmpegApi.AVRational;
import iped.engine.task.video.FFmpegApi.AVStream;
import iped.engine.task.video.FFmpegApi.Plane;
import iped.engine.task.video.PlayerVideoFilter.View;
import iped.viewers.api.MediaPlayer.AudioTrack;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;

/**
 * Plays an audio or video file with the FFmpeg libraries, read through a
 * {@link FFmpegLibs.Reader}, so that it needs no temporary file.
 * <p>
 * A thread reads its packets, {@link PlayerVideo} and {@link PlayerAudio}
 * decode them in others, and each frame is given to the {@link Output} when it
 * must be shown, by the {@link PlayerClock}, which follows the audio being
 * heard.
 * <p>
 * After each seek, the packets and frames read before it are discarded: they
 * are known by the serial number of the seek. Nothing is played until the first
 * frame is shown and there is audio to start with. The methods do not block,
 * but {@link #close()}.
 */
final class PlayerEngine implements Closeable {

    /**
     * Where what is played goes to.
     */
    interface Output {

        /**
         * A frame must be shown. Called without the lock.
         *
         * @param time
         *            of the frame, in seconds.
         * @param pixels
         *            packed BGR and a byte of padding, only valid during the call.
         */
        void frame(double time, int width, int height, Plane pixels);

        /**
         * What {@link PlayerEngine#getStatus()} gives changed. Called with the lock, so
         * it must not block.
         */
        void changed();
    }

    /**
     * @param info
     *            about the file, null until it is opened.
     * @param failure
     *            why it can't be played, or null.
     * @param time
     *            being played, in seconds.
     * @param waiting
     *            if it is not paused, but waits for something to play.
     * @param seekId
     *            the last seek whose first frame was shown, or that can be heard.
     */
    record Status(Info info, String failure, State state, double time, boolean waiting, int seekId) {
    }

    /**
     * A change of the position.
     */
    private static final class Seek {
        // Number given by who asked for it
        final int id;
        final int serial;
        // Where to play from
        final double time;
        // If it must be exactly there, not at the keyframe before it
        final boolean exact;
        // Where to look for a keyframe from, before time if other attempts found
        // one after it
        double readTime;
        int attempt;
        // Time of what was found, for files without timestamps
        double foundTime;
        // If what is wanted is the frame found, not to play from the time
        boolean toFrame;
        // When it can be done, as System.nanoTime(), or 0: to repeat a file that
        // ends at once
        long notBefore;

        Seek(int id, int serial, double time, boolean exact) {
            this.id = id;
            this.serial = serial;
            this.time = time;
            this.exact = exact;
            this.readTime = time;
            this.foundTime = time;
        }
    }

    private static final int OPEN_TIMEOUT = 60000;

    /**
     * Errors in a row reading packets after which a file is taken as ended: after
     * one, some formats go on with the next packet.
     */
    private static final int MAX_READ_ERRORS = 100;

    /**
     * Most bytes of the packets read ahead.
     */
    private static final long MAX_BYTES = 48L << 20;

    /**
     * Most memory that they take, which is much more than their bytes if they are
     * tiny.
     */
    private static final long MAX_MEMORY = 4 * MAX_BYTES;

    /**
     * Most seconds read ahead, for files with a stream of few packets, which never
     * has enough. The second one is not final, for tests.
     */
    private static final double MAX_AHEAD = 10;
    static double maxAhead = MAX_AHEAD;

    /**
     * Seconds read ahead from which a stream that has nothing to play is not waited
     * for: what it lacks is not still to be read, e.g. its video ended before its
     * audio.
     */
    private static final double MAX_WAITED_AHEAD = MAX_AHEAD / 2;

    /**
     * Size up to which all the packets of a file are read, when it is opened, to
     * know its duration, if it does not tell it. The duration of bigger ones is
     * estimated from the start.
     */
    private static final long MAX_SCAN_SIZE = 256L << 20;
    private static final long MAX_SCAN_NANOS = 2000000000L;

    private static final int MAX_SEEK_ATTEMPTS = 8;

    /**
     * Least time between the starts of a file that is repeated, in nanoseconds: a
     * damaged one may have nothing to play but a frame.
     */
    private static final long MIN_LOOP_NANOS = 100000000;

    /**
     * Seconds played after the duration that the file tells from which it is taken
     * as wrong. Less is usual: the audio and the video seldom end together.
     */
    private static final double MAX_AFTER_END = 0.5;

    /**
     * Seconds before the start of the file from which a time can't be right: it is
     * damaged, or that of the start is.
     */
    private static final double MAX_BEFORE_START = 30;

    /**
     * Most keyframes whose positions are kept, of a file without timestamps.
     */
    private static final int MAX_KEYS = 1 << 20;

    private static final int CPUS = Runtime.getRuntime().availableProcessors();

    /**
     * Threads of the decoders: enough for 4K videos in usual computers. Each one
     * holds a frame.
     */
    private static final int DECODER_THREADS = Math.max(1, Math.min(8, CPUS));

    /**
     * Threads that reduce the frames and convert their colors, which takes longest
     * for 4K videos in the full screen.
     */
    private static final int FILTER_THREADS = Math.max(1, Math.min(8, CPUS / 2));

    private static final Map<String, String> OPTIONS = Map.of(
            // To find all the streams of MPEG transport streams
            "scan_all_pmts", "1",
            // Incomplete packets, e.g. at the end of truncated videos, would
            // only give broken frames
            "fflags", "+discardcorrupt");

    /**
     * Options for a damaged video, nothing of which could be shown: nothing is
     * discarded, not even the frames that the edit list of a MOV or MP4 file hides,
     * as in the last try of the video thumbs.
     */
    private static final Map<String, String> DAMAGED_OPTIONS = Map.of("scan_all_pmts", "1", "ignore_editlist", "1");

    final Object lock = new Object();
    final PlayerClock clock = new PlayerClock();

    private final FFmpegLibs.Reader reader;
    private final String name;
    private final Output output;
    private final Thread thread;
    private PlayerAudioDevice.Opener audioOpener = PlayerAudioDevice::open;

    // Guarded by the lock
    private boolean opened;
    private boolean closing;
    private boolean playing;
    private boolean running;
    private boolean buffering;
    private boolean ended;
    private boolean loop;
    // When it can be repeated again
    private long nextLoop = System.nanoTime();
    // If the frame shown is not where the audio is, after stepping
    private boolean outOfSync;
    private double speed = 1;
    private double volume = 1;
    private View view = new View(1920, 1080, 0, false, false);
    private Seek seek;
    private Seek pendingSeek;
    private int doneSeekId;
    // Where to play from after the last seek, NaN if not known yet
    private double start = Double.NaN;
    private boolean endOfFile;
    // If so much was read after the last seek that the streams that have nothing
    // to play yet are not waited for
    private boolean readEnough;
    private double readTime = Double.NaN;
    private int wantedAudio = -1;
    private double duration = Double.NaN;
    private boolean durationEstimated;
    private Info info;
    private String failure;
    private PlayerVideo video;
    private PlayerAudio audio;
    // If the video is decoded showing the frames with errors, or without the
    // keyframes before them, as a last try when nothing else could be shown
    private boolean showDamaged;
    // If the video must be decoded without frame threads, as its pictures did not come,
    // and if its decoder is already open like that
    private boolean withoutFrameThreads;
    private boolean openWithoutFrameThreads;

    // Of the thread that reads, the first ones only set when opening
    private AVFormatContext input;
    private AVPacket packet;
    private double origin;
    private final List<Integer> audioStreams = new ArrayList<>();
    private int readSerial;
    private int readErrors;
    // Times and positions of the keyframes of a file without timestamps, as raw
    // video streams, if they were read
    private double[] keyTimes;
    private long[] keyPositions;
    // If only the start of the file was read to find its duration
    private boolean durationEstimatedFromPart;
    // Lowest decoding timestamp of the main stream read to find the duration
    private long firstTimestamp = AV_NOPTS_VALUE;

    /**
     * @param name
     *            of the file, which helps detecting its format.
     * @param time
     *            where to start, in seconds.
     */
    PlayerEngine(FFmpegLibs.Reader reader, String name, double time, boolean play, int seekId, Output output) {
        this.reader = reader;
        this.name = name;
        this.output = output;
        playing = play;
        seek = new Seek(seekId, 1, time > 0 ? time : 0, true);
        thread = new Thread(this::run, "PlayerReader");
        thread.setDaemon(true);
    }

    /**
     * Sets what opens the audio device, before starting, for tests.
     */
    void setAudioOpener(PlayerAudioDevice.Opener opener) {
        audioOpener = opener;
    }

    PlayerAudioDevice.Opener getAudioOpener() {
        return audioOpener;
    }

    void start() {
        thread.start();
    }

    /**
     * Stops all, and waits for it. Must not be called with the lock.
     */
    @Override
    public void close() {
        abort();
        boolean interrupted = false;
        while (true) {
            try {
                thread.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Makes all stop as soon as possible, without waiting for it.
     */
    void abort() {
        synchronized (lock) {
            closing = true;
            updateRunning();
            lock.notifyAll();
        }
        // Ends what it is reading
        thread.interrupt();
    }

    // What is asked

    void play() {
        synchronized (lock) {
            if (playing && !ended) {
                return;
            }
            playing = true;
            if (ended) {
                startSeek(seek.id, 0, true);
            } else if (outOfSync) {
                startSeek(seek.id, clock.get(), true);
            }
            update();
        }
    }

    void pause() {
        synchronized (lock) {
            playing = false;
            if (!ended && video != null && video.isJumping()) {
                // The picture shown is of long before the time told
                startSeek(seek.id, clock.get(), true);
            }
            update();
        }
    }

    /**
     * @param id
     *            number to know when it is done, see {@link Status#seekId()}.
     * @param exact
     *            if the frame shown at that time is wanted, else the keyframe
     *            before it, which is faster to show.
     */
    void seek(int id, double time, boolean exact) {
        synchronized (lock) {
            double end = Double.isNaN(duration) ? Double.MAX_VALUE : duration;
            startSeek(id, time > 0 ? Math.max(0, Math.min(end, time)) : 0, exact);
        }
    }

    /**
     * Shows the next or the previous frame, and pauses.
     */
    void step(boolean forward) {
        synchronized (lock) {
            playing = false;
            if (!opened || video == null
                    || (Double.isNaN(video.getShownTime()) && (forward || video.isReady()))) {
                update();
                return;
            }
            update();
            if (forward) {
                if (video.isJumping() && !ended) {
                    // The one of the time told, as when it is paused
                    startSeek(seek.id, clock.get(), true);
                } else if (!ended && !video.isFinished()) {
                    outOfSync = true;
                    video.step();
                }
            } else {
                // The last frame before the one shown, or before the one that will be, if a seek
                // or other steps were asked and not done yet
                double time;
                if (video.isJumping()) {
                    // The one shown is of long before the time told
                    time = clock.get() - video.getFrameSeconds();
                } else if (video.isReady()) {
                    time = video.getSteppedTime(video.getShownTime()) - 0.001;
                } else {
                    time = video.getSteppedTime(seek.time) - video.getFrameSeconds();
                }
                Seek back = new Seek(seek.id, seek.serial + 1, Math.max(0, time), true);
                back.toFrame = true;
                startSeek(back);
            }
        }
    }

    void setSpeed(double speed) {
        synchronized (lock) {
            if (!(speed > 0)) {
                return;
            }
            boolean wasHeard = audio != null && audio.isActive();
            boolean jumping = speed < this.speed && video != null && video.isJumping();
            double time = clock.get();
            // Without video it would be played without being heard
            this.speed = opened && video == null ? Math.min(PlayerAudio.MAX_SPEED, speed) : speed;
            boolean heard = audio != null && audio.isActive();
            setClockSpeed();
            if (opened && !ended && (heard != wasHeard || jumping)) {
                // The audio is decoded again, or discarded. Or the picture shown is of long
                // before the time told, and slower the next keyframe takes longer to come
                startSeek(seek.id, time, true);
            }
            lock.notifyAll();
        }
    }

    void setVolume(double volume) {
        synchronized (lock) {
            this.volume = Math.max(0, volume);
        }
    }

    void setLoop(boolean loop) {
        synchronized (lock) {
            this.loop = loop;
        }
    }

    void setView(View view) {
        synchronized (lock) {
            this.view = view;
            lock.notifyAll();
        }
    }

    /**
     * @param track
     *            index in {@link Info#audioTracks()}.
     */
    void setAudioTrack(int track) {
        synchronized (lock) {
            if (opened && track >= 0 && track < audioStreams.size()) {
                wantedAudio = audioStreams.get(track);
                startSeek(seek.id, ended ? 0 : clock.get(), true);
            }
        }
    }

    Status getStatus() {
        synchronized (lock) {
            State state = ended ? State.ENDED : playing ? State.PLAYING : State.PAUSED;
            double time = clock.get();
            if (time > duration) {
                double after = time - duration;
                // Not if it jumped there, e.g. because of a damaged timestamp, nor if only the
                // clock goes on, e.g. while the last frames of a heavy video are decoded
                if (running && (durationEstimated || (after > MAX_AFTER_END
                        && after < MAX_AFTER_END + 2 * Math.max(1, speed) && isPlayingAfter(duration)))) {
                    durationEstimated = true;
                    setDuration(time);
                } else {
                    time = duration;
                }
            }
            return new Status(info, failure, state, time, playing && !running && !ended, doneSeekId);
        }
    }

    /**
     * Called with the lock held.
     *
     * @return if what is heard or shown is of after a time, in seconds.
     */
    private boolean isPlayingAfter(double time) {
        return isHeard() || (video != null && video.getShownTime() > time);
    }

    /**
     * Called with the lock held.
     *
     * @return if a time, in seconds, is after the end that the file tells, so that it is
     *         wrong.
     */
    boolean isAfterEnd(double time) {
        return !durationEstimated && time > duration;
    }

    /**
     * @return if a part of the video is being skipped, for tests.
     */
    boolean isSkipping() {
        synchronized (lock) {
            return video != null && video.isJumping();
        }
    }

    /**
     * @return counts of the frames shown and skipped for being late, for tests.
     */
    long[] getFrameCounts() {
        synchronized (lock) {
            return video == null ? new long[2] : new long[] { video.getShownCount(), video.getDroppedCount() };
        }
    }

    // Used by the audio and the video. These need the lock

    boolean isClosing() {
        return closing;
    }

    /**
     * @return if it is not paused, nor waiting for something.
     */
    boolean isRunning() {
        return running;
    }

    /**
     * @return if what was read after a seek is not wanted anymore.
     */
    boolean isStale(int serial) {
        return closing || serial != seek.serial;
    }

    double getSpeed() {
        return speed;
    }

    double getVolume() {
        return volume;
    }

    View getView() {
        return view;
    }

    /**
     * @return if there is audio being heard, whose time the clock follows.
     */
    boolean isHeard() {
        return audio != null && !audio.isFinished();
    }

    /**
     * @return if the video has something to show of before a time, in seconds, or
     *         may have it in what is still to be read.
     */
    boolean isVideoExpected(double time) {
        return video != null && !video.isFinished()
                && (video.isAnyBefore(time) || (!endOfFile && pendingSeek == null && !isFull()));
    }

    /**
     * @return if nothing else is read for now: what was, tells what comes next.
     */
    boolean isReadAhead() {
        return endOfFile || isFull();
    }

    /**
     * Waits for the file to be read, if there is nothing to play and it is not at
     * its end.
     */
    void startBuffering() {
        if (!buffering && !endOfFile && !isFull()
                && !(getAhead() > MAX_WAITED_AHEAD * Math.max(1, speed))) {
            buffering = true;
            updateRunning();
            lock.notifyAll();
        }
    }

    /**
     * The first frame after a seek was shown.
     *
     * @param time
     *            of the frame, NaN if there is none.
     * @param seconds
     *            its duration.
     */
    void videoStarted(double time, double seconds) {
        if (Double.isNaN(start)) {
            // At the keyframe found
            start = Double.isNaN(time) ? seek.time : time;
            clock.set(start);
        } else if (seek.toFrame && !Double.isNaN(time)) {
            stepped(time);
        } else if (!playing && seek.time > time && seek.time - time < 2 * seconds) {
            // The time told while paused is that of the frame shown
            clock.set(time);
        }
        doneSeekId = seek.id;
    }

    /**
     * Nothing of the video could be shown: it is decoded again from where it was
     * asked, showing the frames with errors, and those without the keyframes before
     * them, as the video thumbs do, which is better than nothing for a damaged
     * file.
     */
    void videoUndecodable() {
        if (!showDamaged && !closing) {
            showDamaged = true;
            startSeek(new Seek(seek.id, seek.serial + 1, seek.time, true));
        }
    }

    /**
     * Another frame was shown while paused, or it was the previous one and is played
     * from it since it was asked: then the audio was read from there too.
     */
    void stepped(double time) {
        clock.set(time);
        outOfSync = !playing;
    }

    /**
     * Starts, stops or ends playing, after something changed.
     */
    void update() {
        if (opened && !closing && failure == null && pendingSeek == null) {
            if (video != null && video.isFailed() && Double.isNaN(start)) {
                // The frame that would tell it will never come: only the audio goes on
                start = seek.time;
            }
            if (video != null && video.isEmpty() && !showDamaged) {
                videoUndecodable();
            } else if ((video == null || video.isEmpty()) && (audio == null || audio.isEmpty())
                    && !isAudioFromEnd()) {
                fail(audio == null || audio.getFailure() == null ? "Nothing could be decoded" : audio.getFailure());
            } else if (!ended && (video == null || video.isFinished()) && (audio == null || audio.isFinished())
                    && !isUnheardLeft()) {
                if (loop && playing) {
                    Seek again = new Seek(seek.id, seek.serial + 1, 0, true);
                    long now = System.nanoTime();
                    if (nextLoop - now > 0) {
                        again.notBefore = nextLoop;
                    }
                    nextLoop = Math.max(0, nextLoop - now) + now + MIN_LOOP_NANOS;
                    startSeek(again);
                } else {
                    ended = true;
                    playing = false;
                    double time = clock.get();
                    if (durationEstimated || (time < duration - 1 && time > seek.time + 0.5)) {
                        // It ended before, e.g. it is truncated. Never before where it was
                        // played from, if its times go back
                        setDuration(Math.max(time, seek.time));
                    }
                }
            }
            if ((video == null || video.isFailed()) && isReady()) {
                doneSeekId = seek.id;
            }
            if (audio != null && audio.getFailure() != null && info.audioTrack() >= 0) {
                // The video goes on without sound, e.g. there is no audio device: that must
                // be known, or the file seems to have none
                info = new Info(info.duration(), info.width(), info.height(), info.frameRate(), info.format(),
                        info.videoCodec(), info.audioTracks(), -1);
            }
        }
        updateRunning();
        output.changed();
        lock.notifyAll();
    }

    /**
     * @return if there is still audio, which is not heard because it would be too
     *         fast: its time goes on, as when it is heard after the video ended.
     */
    private boolean isUnheardLeft() {
        return audio != null && !audio.isBroken() && !audio.isActive() && video != null && !video.isFailed()
                && clock.get() < Math.min(duration, readTime);
    }

    /**
     * Called with the lock held, while there is nothing else of the video to show.
     */
    void checkEnd() {
        if (!ended && !isUnheardLeft()) {
            update();
        }
    }

    /**
     * @return if just audio is played, from the end of the file or almost: there is
     *         nothing to hear, but nothing failed.
     */
    private boolean isAudioFromEnd() {
        return video == null && audio != null && !audio.isBroken() && duration > 0 && seek.time > 0
                && seek.time > duration - MAX_AFTER_END;
    }

    private void fail(String message) {
        failure = message;
        playing = false;
    }

    private void setDuration(double duration) {
        this.duration = duration;
        if (info != null) {
            info = new Info(duration, info.width(), info.height(), info.frameRate(), info.format(), info.videoCodec(),
                    info.audioTracks(), info.audioTrack());
        }
    }

    /**
     * @return if there is something of all the streams to start with, or so much
     *         was read that they are not waited for.
     */
    private boolean isReady() {
        return readEnough || ((video == null || video.isReady()) && (audio == null || audio.isReady()));
    }

    private long getMemory() {
        return (video == null ? 0 : video.packets.getMemory()) + (audio == null ? 0 : audio.packets.getMemory());
    }

    private long getBytes() {
        return (video == null ? 0 : video.packets.getBytes()) + (audio == null ? 0 : audio.packets.getBytes());
    }

    private void updateRunning() {
        boolean run = opened && playing && !ended && !buffering && !closing && failure == null && pendingSeek == null
                && isReady();
        setClockSpeed();
        if (run != running) {
            running = run;
            clock.setRunning(run);
            if (audio != null) {
                audio.setRunning(run);
            }
        }
    }

    /**
     * The clock has the speed of the audio being heard, which changes a bit after
     * it is asked, or else the one asked, also if the audio has nothing to play, e.g.
     * it ended long before the video.
     */
    private void setClockSpeed() {
        if (audio == null || audio.isFinished() || audio.isDrained()) {
            clock.setSpeed(speed);
        }
    }

    /**
     * Called with the lock held, while the audio has nothing to play.
     */
    void audioDrained() {
        setClockSpeed();
        startBuffering();
    }

    private void startSeek(int id, double time, boolean exact) {
        startSeek(new Seek(id, seek.serial + 1, time, exact));
    }

    private void startSeek(Seek newSeek) {
        if (closing) {
            return;
        }
        seek = newSeek;
        pendingSeek = newSeek;
        start = newSeek.exact || video == null ? newSeek.time : Double.NaN;
        ended = false;
        buffering = false;
        readEnough = false;
        outOfSync = false;
        updateRunning();
        if (video != null) {
            video.reset();
        }
        if (audio != null) {
            audio.reset();
        }
        clock.set(newSeek.time);
        output.changed();
        lock.notifyAll();
    }

    // Used by the audio and the video, without the lock

    /**
     * @return the time in seconds, from the start, of a timestamp in seconds, or NaN
     *         if it can't be right, as if there was none.
     */
    double getTime(double timestamp) {
        double time = timestamp - origin;
        return time < -MAX_BEFORE_START ? Double.NaN : time;
    }

    boolean isStaleNow(int serial) {
        synchronized (lock) {
            return isStale(serial);
        }
    }

    /**
     * @return the time until which the frames decoded after a seek are not shown,
     *         or NaN if all are.
     */
    double getSkipTime(int serial) {
        synchronized (lock) {
            return !isStale(serial) && seek.exact && seek.time > 0 ? seek.time : Double.NaN;
        }
    }

    /**
     * @return the time of the first frame after a seek, if it has no timestamp.
     */
    double getSeekTime(int serial) {
        synchronized (lock) {
            return isStale(serial) ? 0 : seek.foundTime;
        }
    }

    /**
     * @return if what is read after a seek is from the start of the file.
     */
    boolean isAtStart(int serial) {
        synchronized (lock) {
            return !isStale(serial) && seek.readTime <= 0;
        }
    }

    /**
     * Seeks again, to an earlier position, because what was found is after the time
     * asked.
     *
     * @return false if there were too many attempts.
     */
    boolean seekEarlier(int serial) {
        synchronized (lock) {
            if (isStale(serial)) {
                return true;
            }
            if (seek.attempt >= MAX_SEEK_ATTEMPTS || seek.readTime <= 0) {
                return false;
            }
            Seek earlier = new Seek(seek.id, seek.serial + 1, seek.time, seek.exact);
            earlier.attempt = seek.attempt + 1;
            // 2, 8, 32 seconds... before, and at last the start
            earlier.readTime = earlier.attempt >= MAX_SEEK_ATTEMPTS ? 0
                    : Math.max(0, seek.time - Math.pow(4, earlier.attempt) / 2);
            earlier.foundTime = earlier.readTime;
            earlier.toFrame = seek.toFrame;
            startSeek(earlier);
            return true;
        }
    }

    /**
     * Opens the file again to read it from its start, because after seeking to it
     * nothing could be decoded, although something was before: in a damaged file
     * that seek may not find what is read when it is opened.
     *
     * @return false if it was already done.
     */
    boolean reopenAtStart(int serial) {
        synchronized (lock) {
            if (isStale(serial)) {
                return true;
            }
            if (seek.attempt > 0 || seek.readTime > 0 || video == null || !video.isAnyShown()) {
                return false;
            }
            Seek again = new Seek(seek.id, seek.serial + 1, seek.time, seek.exact);
            // Not just a seek, see seekInput
            again.attempt = 1;
            again.readTime = 0;
            again.foundTime = 0;
            again.toFrame = seek.toFrame;
            startSeek(again);
            return true;
        }
    }

    /**
     * Waits until it is known from which time to play after a seek.
     *
     * @return the time, or NaN if it is not wanted anymore.
     */
    double waitStart(int serial) throws InterruptedException {
        synchronized (lock) {
            while (!isStale(serial) && Double.isNaN(start)) {
                lock.wait();
            }
            // If it was not waited for, from where it already is
            return isStale(serial) ? Double.NaN : readEnough && running ? Math.max(start, clock.get()) : start;
        }
    }

    /**
     * Shows a picture made from the frame of a time.
     */
    void show(AVFrame picture, double time) {
        output.frame(time, picture.width(), picture.height(), picture.plane(0, picture.height()));
    }

    // The thread that reads

    private void run() {
        try {
            open();
            read();
        } catch (InterruptedException e) {
            // closing
        } catch (Throwable e) {
            synchronized (lock) {
                if (!closing) {
                    FFmpegLibs.log("Can't play " + name, e);
                    fail(e.getMessage() == null ? e.toString() : e.getMessage());
                    update();
                }
            }
        } finally {
            release();
        }
    }

    private void openInput() throws IOException {
        boolean damaged;
        synchronized (lock) {
            damaged = showDamaged;
        }
        input = FFmpegLibs.openInput(reader, name, null, damaged ? DAMAGED_OPTIONS : OPTIONS,
                FFmpegLibs.deadline(OPEN_TIMEOUT));
        if (input == null) {
            throw new IOException("Not an audio or video file, or it is damaged");
        }
        // What it does not find may be found when decoding
        avformat_find_stream_info(input);
        FFmpegLibs.setDeadline(FFmpegLibs.deadline(Integer.MAX_VALUE));
    }

    private void open() throws IOException, InterruptedException {
        openInput();
        packet = av_packet_alloc();
        if (packet == null) {
            throw new IOException("Out of memory");
        }

        PlayerVideo openVideo = null;
        PlayerAudio openAudio = null;
        try {
            int videoIndex = FFmpegVideo.findVideoStream(input);
            if (videoIndex >= 0 && !FFmpegVideo.isPicture(input.streams(videoIndex))) {
                AVStream stream = input.streams(videoIndex);
                try {
                    openVideo = new PlayerVideo(this, stream, videoIndex, openDecoder(stream, DECODER_THREADS, false),
                            getFrameRate(stream), FILTER_THREADS, false);
                } catch (IOException e) {
                    FFmpegLibs.log("Video of " + name + " not decoded", e);
                }
            }
            open(openVideo, openAudio = findAudio(openVideo));
        } catch (IOException | RuntimeException e) {
            boolean given;
            synchronized (lock) {
                given = video == openVideo && audio == openAudio;
            }
            // Else release() closes them, which may have been started
            if (!given) {
                closeAll(openVideo, openAudio);
            }
            throw e;
        }
    }

    private PlayerAudio findAudio(PlayerVideo openVideo) {
        int audioIndex;
        try (Arena arena = Arena.ofConfined()) {
            audioIndex = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, openVideo == null ? -1 : openVideo.index,
                    arena.allocate(ADDRESS), 0);
        }
        for (int i = 0; i < input.nb_streams(); i++) {
            AVCodecParameters parameters = input.streams(i).codecpar();
            // With video, also those without a decoder: that they can't be played must be
            // known
            if (parameters.codec_type() == AVMEDIA_TYPE_AUDIO
                    && (openVideo != null || avcodec_find_decoder(parameters.codec_id()) != null)) {
                audioStreams.add(i);
            }
        }
        return audioIndex < 0 ? null : openAudio(audioIndex);
    }

    private void open(PlayerVideo openVideo, PlayerAudio openAudio) throws IOException {
        if (openVideo == null && openAudio == null) {
            throw new IOException("No audio or video that can be decoded");
        }
        chooseStreams(openVideo, openAudio);

        origin = input.start_time() == AV_NOPTS_VALUE ? 0 : input.start_time() / (double) AV_TIME_BASE;
        boolean known = input.duration() != AV_NOPTS_VALUE && input.duration() > 0
                && input.duration_estimation_method() != AVFMT_DURATION_FROM_BITRATE;
        double seconds = known ? input.duration() / (double) AV_TIME_BASE : findDuration(openVideo, openAudio);
        synchronized (lock) {
            duration = seconds;
            durationEstimated = !known;
            video = openVideo;
            audio = openAudio;
            wantedAudio = openAudio == null ? -1 : openAudio.index;
            if (video == null) {
                speed = Math.min(PlayerAudio.MAX_SPEED, speed);
            }
            info = getInfo();
            opened = true;
            if (!Double.isNaN(duration) && seek.time > duration) {
                seek = new Seek(seek.id, seek.serial, 0, true);
            }
            start = seek.exact || video == null ? seek.time : Double.NaN;
            clock.set(seek.time);
            if (seek.time > 0 || pendingSeek != null) {
                pendingSeek = seek;
            }
            readSerial = seek.serial;
            if (video != null) {
                video.start();
            }
            if (audio != null) {
                audio.start();
            }
            update();
        }
    }

    private void chooseStreams(PlayerVideo video, PlayerAudio audio) {
        for (int i = 0; i < input.nb_streams(); i++) {
            boolean used = (video != null && i == video.index) || (audio != null && i == audio.index);
            input.streams(i).discard(used ? AVDISCARD_DEFAULT : AVDISCARD_ALL);
        }
    }

    private PlayerAudio openAudio(int index) {
        AVStream stream = input.streams(index);
        try {
            return new PlayerAudio(this, stream, index, openDecoder(stream, 1, false));
        } catch (IOException e) {
            FFmpegLibs.log("Audio of " + name + " not decoded", e);
            return null;
        }
    }

    /**
     * @param damaged
     *            if the frames with errors, and those without the keyframes before
     *            them, are wanted.
     */
    private AVCodecContext openDecoder(AVStream stream, int threads, boolean damaged) throws IOException {
        AVCodecParameters parameters = stream.codecpar();
        AVCodec codec = avcodec_find_decoder(parameters.codec_id());
        AVCodecContext decoder = codec == null ? null : avcodec_alloc_context3(codec);
        if (decoder == null) {
            throw new IOException("No decoder");
        }
        AVDictionary options = new AVDictionary();
        boolean ok = false;
        try {
            FFmpegLibs.check(avcodec_parameters_to_context(decoder, parameters));
            decoder.pkt_timebase(stream.time_base());
            // The frames are cropped later, not limited by the alignment of the data
            decoder.apply_cropping(0);
            av_dict_set(options, "threads", String.valueOf(threads), 0);
            if (threads > 1 && (withoutFrameThreads || hasFewFrames(stream))) {
                // Frame threads give a frame only after reading as many others as threads:
                // late if they are far apart, and at the end of the file if there are less
                av_dict_set(options, "thread_type", "slice", 0);
                // That of the AV1 decoder, whose threads are others
                av_dict_set(options, "max_frame_delay", "1", 0);
            }
            if (damaged) {
                av_dict_set(options, "flags", "+output_corrupt", 0);
                av_dict_set(options, "flags2", "+showall", 0);
            }
            FFmpegLibs.check(avcodec_open2(decoder, codec, options));
            ok = true;
            return decoder;
        } finally {
            av_dict_free(options);
            if (!ok) {
                avcodec_free_context(decoder);
            }
        }
    }

    /**
     * @return if a video has less than 2 frames per second or, if that is known, so few
     *         that the threads of the decoder would hold them all, e.g. a picture with a
     *         song.
     */
    private static boolean hasFewFrames(AVStream stream) {
        AVRational rate = stream.avg_frame_rate();
        return (rate.num() > 0 && rate.den() > 0 && rate.num() < 2L * rate.den())
                || (stream.nb_frames() > 0 && stream.nb_frames() <= 2 * DECODER_THREADS);
    }

    private double getFrameRate(AVStream stream) {
        AVRational rate = av_guess_frame_rate(input, stream, null);
        return rate.num() > 0 && rate.den() > 0 ? rate.num() / (double) rate.den() : 0;
    }

    private Info getInfo() {
        int width = 0;
        int height = 0;
        double frameRate = 0;
        String videoCodec = null;
        if (video != null) {
            AVStream stream = input.streams(video.index);
            AVCodecParameters parameters = stream.codecpar();
            AVRational ratio = stream.sample_aspect_ratio();
            width = parameters.width();
            height = parameters.height();
            if (ratio.num() > 0 && ratio.den() > 0) {
                width = Math.clamp(Math.round(width * (double) ratio.num() / ratio.den()), 1, Integer.MAX_VALUE);
            }
            if (FFmpegVideo.getRotation(parameters) % 180 == 90) {
                int w = width;
                width = height;
                height = w;
            }
            frameRate = getFrameRate(stream);
            videoCodec = getCodec(parameters);
        }
        List<AudioTrack> tracks = new ArrayList<>();
        for (int index : audioStreams) {
            AVStream stream = input.streams(index);
            AVCodecParameters parameters = stream.codecpar();
            Map<String, String> tags = new HashMap<>();
            FFmpegVideo.putTags(stream.metadata(), tags);
            tracks.add(new AudioTrack(tags.get("language"), tags.get("title"), getCodec(parameters),
                    parameters.ch_layout().nb_channels(), parameters.sample_rate()));
        }
        return new Info(duration, width, height, frameRate, input.iformat().name(), videoCodec, tracks,
                audio == null ? -1 : audioStreams.indexOf(audio.index));
    }

    private static String getCodec(AVCodecParameters parameters) {
        AVCodecDescriptor descriptor = avcodec_descriptor_get(parameters.codec_id());
        return descriptor == null ? null : descriptor.name();
    }

    /**
     * Finds the duration of a file that does not tell it, e.g. raw streams and
     * videos recorded by browsers, by reading its packets.
     *
     * @param index
     *            of the main stream.
     * @return the duration, in seconds, or NaN if it is not found.
     */
    private double findDuration(PlayerVideo openVideo, PlayerAudio openAudio) throws IOException {
        int index = openVideo != null ? openVideo.index : openAudio.index;
        AVStream stream = input.streams(index);
        double timeBase = stream.time_base().num() / (double) stream.time_base().den();
        double frameRate = getFrameRate(stream);
        long size = reader.size();
        long begin = System.nanoTime();
        double last = Double.NaN;
        long position = 0;
        long count = 0;
        double[] times = new double[256];
        long[] positions = new long[256];
        int keys = 0;
        boolean end = false;
        while (true) {
            if (av_read_frame(input, packet) < 0) {
                end = true;
                break;
            }
            if (packet.stream_index() == index) {
                long order = packet.dts() != AV_NOPTS_VALUE ? packet.dts() : packet.pts();
                if (order != AV_NOPTS_VALUE && (firstTimestamp == AV_NOPTS_VALUE || order < firstTimestamp)) {
                    firstTimestamp = order;
                }
                long timestamp = packet.pts() != AV_NOPTS_VALUE ? packet.pts() : packet.dts();
                if (timestamp != AV_NOPTS_VALUE) {
                    double time = getTime((timestamp + Math.max(0, packet.duration())) * timeBase);
                    if (!Double.isNaN(time)) {
                        last = Double.isNaN(last) ? time : Math.max(last, time);
                    }
                }
                if ((packet.flags() & AV_PKT_FLAG_KEY) != 0 && frameRate > 0 && packet.pos() >= 0 && keys < MAX_KEYS) {
                    if (keys == times.length) {
                        times = Arrays.copyOf(times, 2 * keys);
                        positions = Arrays.copyOf(positions, 2 * keys);
                    }
                    times[keys] = count / frameRate;
                    positions[keys++] = packet.pos();
                }
                position = Math.max(position, packet.pos());
                count++;
            }
            av_packet_unref(packet);
            if ((size > MAX_SCAN_SIZE && position > MAX_SCAN_SIZE / 16) || System.nanoTime() - begin > MAX_SCAN_NANOS
                    || Thread.currentThread().isInterrupted()) {
                break;
            }
        }
        if (Double.isNaN(last) && count > 0 && frameRate > 0) {
            // No timestamps: the frames are counted
            last = count / frameRate;
            keyTimes = Arrays.copyOf(times, keys);
            keyPositions = Arrays.copyOf(positions, keys);
        }
        rewind(index, openVideo, openAudio);
        if (!end && position > 0 && last > 0) {
            // As if the rest was like its start
            last *= size / (double) position;
            durationEstimatedFromPart = true;
        }
        return last > 0 ? last : Double.NaN;
    }

    /**
     * Goes back to the start of the file: to the first timestamp read, e.g. -1 in a
     * raw Dirac stream, whose packet has the sequence header. Files without
     * timestamps, in which seeking to a time would read all the file to look for
     * it, and formats that can't seek, e.g. those of many games, are opened again.
     */
    private void rewind(int index, PlayerVideo openVideo, PlayerAudio openAudio) throws IOException {
        long first = firstTimestamp == AV_NOPTS_VALUE ? 0 : Math.min(0, firstTimestamp);
        if (keyTimes != null || (avformat_seek_file(input, index, Long.MIN_VALUE, first, first, 0) < 0
                && avformat_seek_file(input, index, Long.MIN_VALUE, first, Long.MAX_VALUE, 0) < 0)) {
            reopenInput(openVideo, openAudio);
        }
    }

    /**
     * Opens the file again, at its start.
     */
    private void reopenInput(PlayerVideo openVideo, PlayerAudio openAudio) throws IOException {
        int[] used = { openVideo == null ? -1 : openVideo.index, openAudio == null ? -1 : openAudio.index };
        int[] codecs = new int[used.length];
        for (int i = 0; i < used.length; i++) {
            codecs[i] = getCodecId(used[i]);
        }
        FFmpegLibs.closeInput(input);
        input = null;
        openInput();
        for (int i = 0; i < used.length; i++) {
            // Some formats, e.g. FLV, add their streams as their packets are read
            int codec = getCodecId(used[i]);
            if (codec >= 0 && codec != codecs[i]) {
                throw new IOException("It could not be read again");
            }
        }
        chooseStreams(openVideo, openAudio);
    }

    /**
     * @return the codec of a stream, or -1 if there is no such stream.
     */
    private int getCodecId(int index) {
        return index >= 0 && index < input.nb_streams() ? input.streams(index).codecpar().codec_id() : -1;
    }

    private void read() throws IOException, InterruptedException {
        while (true) {
            Seek asked;
            boolean changeAudio;
            boolean changeVideo;
            synchronized (lock) {
                while (!closing && pendingSeek == null && (endOfFile || (isFull() && !isMoreNeeded()))) {
                    lock.wait();
                }
                if (closing) {
                    return;
                }
                asked = pendingSeek;
                long wait = asked == null || asked.notBefore == 0 ? 0 : asked.notBefore - System.nanoTime();
                if (wait > 0) {
                    // Ends if something else is asked
                    lock.wait(wait / 1000000 + 1);
                    continue;
                }
                changeAudio = asked != null && wantedAudio >= 0 && (audio == null || wantedAudio != audio.index);
                changeVideo = asked != null && video != null && ((showDamaged && !video.showsDamaged())
                        || (withoutFrameThreads && !openWithoutFrameThreads));
            }
            if (changeVideo) {
                changeVideo();
                continue;
            }
            if (changeAudio) {
                changeAudio();
                // Another seek may have been asked meanwhile
                continue;
            }
            if (asked != null) {
                double found = seekInput(asked);
                synchronized (lock) {
                    if (pendingSeek == asked) {
                        asked.foundTime = found;
                        pendingSeek = null;
                        readSerial = asked.serial;
                        endOfFile = false;
                        readTime = Double.NaN;
                        update();
                    }
                }
                continue;
            }
            readPacket();
        }
    }

    /**
     * Called with the lock held.
     *
     * @return if the next frame of the video is too far to wait for it: after as much as
     *         it may read, and beyond the time seeked to, there was nothing else of it.
     */
    boolean isNextFrameFar() {
        return readEnough && isFull() && readTime >= seek.time;
    }

    /**
     * Called with the lock held.
     *
     * @return if only the video is being played, and what was read of the audio is
     *         for much later.
     */
    private boolean isAudioHolding() {
        return audio != null && audio.isHolding() && video != null && !video.isFailed();
    }

    /**
     * Called with the lock held.
     *
     * @return if just the video is wanted, whose frames are being shown one by one:
     *         the audio is read again when it is played.
     */
    private boolean isStepping() {
        return outOfSync && video != null && !video.isFailed();
    }

    private boolean isFullOfBytes() {
        return getBytes() >= MAX_BYTES || getMemory() >= MAX_MEMORY;
    }

    /**
     * Called with the lock held.
     *
     * @return if enough was read.
     */
    private boolean isFull() {
        if (isFullOfBytes()) {
            return true;
        }
        if (isAudioHolding() || isStepping()) {
            return video.packets.isEnough(speed);
        }
        boolean enough = true;
        boolean any = false;
        if (video != null && !video.isFailed()) {
            enough &= video.packets.isEnough(speed);
            any |= !video.packets.isEmpty();
        }
        if (audio != null && audio.isActive()) {
            enough &= audio.packets.isEnough(speed);
            any |= !audio.packets.isEmpty();
        }
        return enough || (any && isReady() && getAhead() > maxAhead * Math.max(1, speed));
    }

    /**
     * Called with the lock held.
     *
     * @return if the video has frames that are only shown after reading further
     *         ahead, those before a long time without other ones.
     */
    private boolean isMoreNeeded() {
        return video != null && video.needsMore() && !isFullOfBytes();
    }

    /**
     * Called with the lock held.
     *
     * @return how many seconds are read and not decoded yet: by how long the packets
     *         last, if it is known, as a damaged timestamp would stop the reading.
     */
    private double getAhead() {
        if (isAudioHolding() || isStepping()) {
            return video.packets.getSeconds();
        }
        double seconds = Math.max(video == null ? 0 : video.packets.getSeconds(),
                audio == null ? 0 : audio.packets.getSeconds());
        return seconds > 0 ? seconds : readTime - clock.get();
    }

    private void readPacket() {
        int ret = av_read_frame(input, packet);
        if (ret < 0 && !FFmpegLibs.isEnd(input, ret) && ++readErrors < MAX_READ_ERRORS) {
            return;
        }
        readErrors = 0;
        if (ret < 0) {
            synchronized (lock) {
                if (pendingSeek != null || closing) {
                    return;
                }
                endOfFile = true;
                buffering = false;
                PlayerPackets.Entry end = new PlayerPackets.Entry(null, readSerial, Double.NaN, 0);
                if (video != null) {
                    video.packets.add(end);
                }
                if (audio != null) {
                    audio.packets.add(end);
                }
                update();
            }
            return;
        }
        int index = packet.stream_index();
        boolean ofVideo = video != null && index == video.index;
        boolean ofAudio = audio != null && index == audio.index;
        if ((!ofVideo && !ofAudio) || packet.size() == 0) {
            // An empty packet would tell the decoder that the input ended
            av_packet_unref(packet);
            return;
        }
        AVRational base = input.streams(index).time_base();
        double timeBase = base.num() / (double) base.den();
        long timestamp = packet.pts() != AV_NOPTS_VALUE ? packet.pts() : packet.dts();
        double time = timestamp == AV_NOPTS_VALUE ? Double.NaN : getTime(timestamp * timeBase);
        AVPacket copy = av_packet_alloc();
        if (copy == null) {
            throw new IllegalStateException("Out of memory");
        }
        av_packet_move_ref(copy, packet);
        // Durations may be wrong too
        PlayerPackets.Entry entry = new PlayerPackets.Entry(copy, readSerial, time,
                Math.min(MAX_AHEAD, Math.max(0, copy.duration()) * timeBase));
        synchronized (lock) {
            if (pendingSeek != null || closing
                    || (ofVideo ? video.isFailed() : audio.isBroken() || isStepping())) {
                entry.free();
                return;
            }
            (ofVideo ? video.packets : audio.packets).add(entry);
            if (!Double.isNaN(time)) {
                readTime = Double.isNaN(readTime) ? time : Math.max(readTime, time);
            }
            if (!readEnough && isFullOfBytes()) {
                if (!withoutFrameThreads && video != null && video.isWaiting()
                        && !hasFewFrames(input.streams(video.index))) {
                    // The frame threads of the decoder keep the last pictures given to it until
                    // others come, and there are none near: again without them
                    withoutFrameThreads = true;
                    Seek again = new Seek(seek.id, seek.serial + 1, seek.time, seek.exact);
                    again.toFrame = seek.toFrame;
                    startSeek(again);
                } else {
                    readEnough = true;
                    buffering = false;
                    update();
                }
            } else if (buffering && isFull()) {
                buffering = false;
                update();
            }
            lock.notifyAll();
        }
    }

    /**
     * @return the time of what was found, which only matters if it has no
     *         timestamps.
     */
    private double seekInput(Seek asked) throws IOException {
        int index = video != null ? video.index : audio.index;
        if (asked.readTime <= 0) {
            if (asked.attempt > 0) {
                // Some formats do not go back to the first packet, or do not recover from
                // seeking to a position after the end of a truncated file
                reopenInput(video, audio);
            } else {
                rewind(index, video, audio);
            }
            return 0;
        }
        if (keyTimes != null && keyTimes.length > 0) {
            int key = Arrays.binarySearch(keyTimes, asked.readTime);
            key = key >= 0 ? key : Math.max(0, -key - 2);
            // After the last one read, the position is estimated below
            if ((key < keyTimes.length - 1 || !durationEstimatedFromPart) && avformat_seek_file(input, -1,
                    Long.MIN_VALUE, keyPositions[key], Long.MAX_VALUE, AVSEEK_FLAG_BYTE) >= 0) {
                return keyTimes[key];
            }
        }
        AVRational base = input.streams(index).time_base();
        long timestamp = (long) Math.floor((asked.readTime + origin) * base.den() / base.num());
        int ret = keyTimes != null ? -1 : avformat_seek_file(input, index, Long.MIN_VALUE, timestamp, timestamp, 0);
        if (ret < 0 && keyTimes == null) {
            ret = avformat_seek_file(input, index, Long.MIN_VALUE, timestamp, Long.MAX_VALUE, 0);
        }
        if (ret < 0 && !Double.isNaN(duration) && duration > 0 && (input.iformat().flags() & AVFMT_NO_BYTE_SEEK) == 0) {
            // As if all its parts had the same bit rate
            long position = (long) (reader.size() * Math.min(1, asked.readTime / duration));
            ret = avformat_seek_file(input, -1, Long.MIN_VALUE, position, Long.MAX_VALUE, AVSEEK_FLAG_BYTE);
        }
        if (ret < 0) {
            FFmpegLibs.log("Seek to " + asked.time + " failed in " + name, null);
        }
        return asked.readTime;
    }

    /**
     * Opens the decoder of the video again, to show its damaged frames or without
     * frame threads.
     */
    private void changeVideo() throws InterruptedException, IOException {
        PlayerVideo old;
        boolean damaged;
        synchronized (lock) {
            old = video;
            video = null;
            damaged = showDamaged;
            openWithoutFrameThreads = withoutFrameThreads;
        }
        if (closeAll(old, null)) {
            // Closing
            throw new InterruptedException();
        }
        AVStream stream = input.streams(old.index);
        PlayerVideo other = null;
        try {
            other = new PlayerVideo(this, stream, old.index, openDecoder(stream, DECODER_THREADS, damaged),
                    getFrameRate(stream), FILTER_THREADS, damaged);
        } catch (IOException e) {
            FFmpegLibs.log("Video of " + name + " not decoded", e);
        }
        // Read again with the options for damaged files
        reopenInput(other, audio);
        synchronized (lock) {
            video = other;
            info = getInfo();
            if (other != null) {
                other.start();
            }
        }
    }

    /**
     * Opens the decoder of another audio stream in place of the current one.
     */
    private void changeAudio() throws InterruptedException {
        int index;
        PlayerAudio old;
        synchronized (lock) {
            index = wantedAudio;
            old = audio;
            audio = null;
        }
        if (closeAll(null, old)) {
            // Closing
            throw new InterruptedException();
        }
        PlayerAudio other = openAudio(index);
        chooseStreams(video, other);
        synchronized (lock) {
            if (other == null) {
                wantedAudio = -1;
            }
            audio = other;
            info = getInfo();
            if (other != null) {
                other.start();
            }
        }
    }

    /**
     * Closes video and audio decoders, waiting for their threads even if
     * interrupted.
     *
     * @return if it was interrupted.
     */
    private static boolean closeAll(PlayerVideo video, PlayerAudio audio) {
        boolean interrupted = false;
        while (video != null || audio != null) {
            try {
                if (audio != null) {
                    audio.close();
                    audio = null;
                }
                if (video != null) {
                    video.close();
                    video = null;
                }
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        return interrupted;
    }

    private void release() {
        // To wait for the other threads, even if closing interrupted this one
        boolean interrupted = Thread.interrupted();
        PlayerVideo oldVideo;
        PlayerAudio oldAudio;
        synchronized (lock) {
            closing = true;
            updateRunning();
            oldVideo = video;
            oldAudio = audio;
            lock.notifyAll();
        }
        interrupted |= closeAll(oldVideo, oldAudio);
        if (packet != null) {
            av_packet_free(packet);
            packet = null;
        }
        if (input != null) {
            FFmpegLibs.closeInput(input);
            input = null;
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
