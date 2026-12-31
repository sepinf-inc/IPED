package iped.viewers.mplayer;

import java.io.IOException;
import java.io.InputStream;
import java.text.MessageFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItemReader;
import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.properties.ExtraProperties;
import iped.viewers.api.MediaPlayer;
import iped.viewers.localization.Messages;
import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * Plays audio and video with MPlayer, an external process controlled in slave
 * mode, which draws the video in a window given by the caller. The file is read
 * through {@link MediaStreamServer}, without temporary files.
 * <p>
 * Everything is done in a thread of its own. Each time MPlayer is started for a
 * file is a run: it is started again, at the same time, if it ended or does not
 * answer, if the file needs other options ({@link StartOptions}), if its window
 * is replaced, and to change what its video output can't while it plays
 * (rotation and blur, without OpenGL). The address of the file is given to
 * MPlayer through its input (it waits for it in idle mode), not to be seen by
 * other users in its command line.
 * <p>
 * MPlayer only seeks to key frames. In videos the frame shown at the time wanted
 * is found by {@link FrameSeek}, with MPlayer paused and its audio off, which is
 * switched on again to play.
 * <p>
 * MPlayer must open nothing but that address: just the demuxers of FFmpeg are
 * used, and they may not open other files or addresses. The demuxer of MPlayer
 * for QuickTime plays the addresses and paths named in "reference movies"
 * (servers, shared folders, files of this computer, in place of the item), and
 * the demuxers of FFmpeg for HLS, DASH and SDP open the addresses named in the
 * file. As some FFmpeg builds ignore the protocol whitelist (the system MPlayer
 * of Linux uses the system FFmpeg), playlists and stream descriptions are not
 * given to MPlayer at all ({@link ManifestCheck}).
 */
public class MPlayerClient implements MediaPlayer {

    private static final Logger LOGGER = LoggerFactory.getLogger(MPlayerClient.class);

    /**
     * Time between the queries of the time played, in milliseconds.
     */
    private static final long POLL_INTERVAL = 100;

    /**
     * Time between the looks at the parts of the item that can't be read, in
     * milliseconds.
     */
    private static final long UNREADABLE_INTERVAL = 500;

    /**
     * Most time that a picture is seen as it was after it was asked to be gray or
     * blurred, in milliseconds: then it is hidden, until it is so.
     */
    private static final long EXPOSED_TIME = 300;

    /**
     * Time without an answer after which it is told that the player waits, in
     * milliseconds, e.g. while the evidence is slow to read.
     */
    private static final long WAITING_TIME = 1000;

    /**
     * Time after which a query not answered is taken as lost, in milliseconds.
     */
    private static final long LOST_QUERY_TIME = 10000;

    /**
     * Least time between seeks while the user drags the position, in
     * milliseconds.
     */
    private static final long SEEK_INTERVAL = 150;

    /**
     * Most time to repair the header of a file that FFmpeg refuses, in
     * milliseconds: some MB of it may be read.
     */
    private static final long REPAIR_TIMEOUT = 10000;

    /**
     * Most time to find a frame, in milliseconds: then the one reached is shown,
     * e.g. if key frames are minutes apart.
     */
    private static final long SEARCH_TIMEOUT = 20000;

    /**
     * Most times that the file may end in a row while a frame is searched. After the
     * last one, it is not searched anymore.
     */
    private static final int MAX_ENDS_PASSED = 4;

    /**
     * Time after the last position dragged after which it is taken as the one
     * wanted, in milliseconds.
     */
    private static final long DRAG_TIMEOUT = 1500;

    /**
     * Time that MPlayer does not answer, in milliseconds, after which another one is
     * started if the user asks for another position.
     */
    private static final long SILENCE_TIME = 2500;

    /**
     * After a start or a seek without a search, time at 0 after which nothing is
     * there, in milliseconds. MPlayer goes to the next key frame: if there is none, it
     * may wait for audio forever.
     */
    private static final long STALL_TIME = 700;

    /**
     * Most time to wait for a frame that is being searched when it is to be copied,
     * in milliseconds.
     */
    private static final long COPY_WAIT = 5000;

    /**
     * Number of queries of the time not answered while it plays after which it is
     * taken as ended, if MPlayer does not tell it.
     */
    private static final int MAX_TIME_ERRORS = 5;

    /**
     * What it tells at the end of a file, as if it was an error ("nop_streaming_read
     * error : No error"), and after the reason why a file was not opened.
     */
    private static final String READ_END = "nop_streaming_read error";
    private static final String NOT_OPENED = "LAVF_header: av_open_input_stream() failed";

    /**
     * Part of a file after which it was read whole, in percent: MPlayer tells it
     * without decimals, and the last packet begins before the end.
     */
    private static final int WHOLE_FILE = 99;

    /**
     * Least time that some sound is played, in seconds, if any of it can be decoded:
     * else MPlayer ends at once.
     */
    private static final double HEARD_TIME = 2;

    /**
     * What MPlayer tells, once, if it finds no pictures in the next seconds of the
     * file, just sound: it goes on without them then.
     * <p>
     * {@link OutputFilter} must know the lines that are waited for, as this one and
     * PICTURE: it drops others if there are many.
     */
    static final String NO_PICTURES_AHEAD = "Possibly bad interleaving detected.";

    /**
     * Volume of MPlayer at the end of its scale, in percent of the original one.
     */
    private static final int MAX_GAIN = 200;

    /**
     * Pauses, or shows the next frame if it is paused: unlike "pause", it never
     * makes it play.
     */
    private static final String PAUSE = "frame_step";

    /**
     * Plays: a command without a prefix ends the pause. Unlike "pause", it never
     * pauses. Its answer is not used.
     */
    private static final String PLAY = "get_property pause";

    /**
     * Property whose value is not used: asked after queries that were not answered
     * in time, its answer comes after theirs.
     */
    private static final String MARK = "osdlevel";

    /**
     * Opens a file. After "pausing", it is paused at its first frame.
     */
    static final String LOAD_FILE = "loadfile ";

    /**
     * Makes MPlayer not wait between the frames, while one is searched.
     */
    private static final int SEARCH_SPEED = 100;
    private static final String FAST = "pausing_keep_force speed_set " + SEARCH_SPEED;

    /**
     * Most difference between audio and video corrected at each frame, in seconds.
     * By default MPlayer takes seconds to bring them together after a seek, and
     * uses a whole processor while there is just audio after the video. It would
     * also do it from 0.05 on.
     */
    private static final String MAX_CORRECTION = "0.04";

    /**
     * Most time that the video starts before the one wanted, not to lose audio, in
     * seconds.
     */
    private static final double MAX_AUDIO_DELAY = 1;

    /**
     * The value that the manual of MPlayer recommends to not depend just on the
     * delay told by the audio device: without it, the video stands still for as long
     * as there is audio that can't be decoded.
     */
    private static final String AUTOSYNC = "30";

    /**
     * MPlayer tells the time of the next frame, and waits for it. If it is much
     * later, it may be a still picture, e.g. in the recording of a screen, a pause
     * of the recording, or a wrong timestamp, for which it may wait for hours. Least
     * jump, in seconds, that is noticed, that is skipped if there is no audio, and
     * that is taken as a wrong timestamp if there is; and time that it stands still
     * after it, in milliseconds.
     */
    private static final double JUMP = 5;
    private static final double LONG_PAUSE = 30;
    private static final double LONG_STILL_PICTURE = 120;
    long stillTime = 2000;

    /**
     * If a file ends this long before its duration, in seconds, it may be damaged
     * there: it is tried again this long after it, one after another until something
     * is shown, and at most these times in all.
     */
    private static final double EARLY_END = 1;
    static final double[] SKIPS = { 0.3, 2, 5, 10, 20 };
    private static final double PROGRESS = 0.5;
    private static final int MAX_SKIPS = 100;

    /**
     * If MPlayer has to be ended because it does not answer, it is started again
     * this long after the time played, in seconds, unless it already was this many
     * times around the same place.
     */
    private static final double[] STUCK_SKIPS = { 0, 2 };
    private static final double SAME_PLACE = 10;

    /**
     * Video filter that tells the time of each picture when it is going to be shown,
     * and does not change it.
     */
    private static final String TELL_PICTURES = "fixpts=print:autostart=-1";
    static final String PICTURE = "PTS: ";

    /**
     * Time that MPlayer may work without showing a picture, in milliseconds, before
     * it is started in another way or, if there is none, before it is told that it
     * can't be shown.
     */
    private static final long NOTHING_SHOWN_TIME = 5000;
    private static final long GIVE_UP_TIME = 20000;

    /**
     * Most time to wait for the frames of a raw video stream to be found before it
     * is played, in milliseconds: then the part read is played meanwhile.
     */
    private static final long INDEX_TIMEOUT = 1000;

    /**
     * Most time to wait for what the header tells before MPlayer is started, in
     * milliseconds: more than that takes to start it again for that.
     */
    private static final long HEADER_TIMEOUT = 100;

    /**
     * E.g. "[mpeg4 @ 00007ff733941360]ANS_time_pos=0.040000".
     */
    private static final Pattern PREFIXED = Pattern.compile(
            "(?:\\[[^\\[\\]]{1,80} @ (?:0x)?[0-9a-fA-F]+\\] ?)+"
                    + "(?=ANS_|ID_|PTS: |Starting playback|EOF code:|Video: no|Audio: no)");

    /**
     * What the player needs of an MPlayer process.
     */
    interface Instance {

        /**
         * Sends a command, without waiting for it to be read.
         */
        void send(String command);

        /**
         * Asks it to end, and ends it if it doesn't soon. Does not block.
         */
        void quit();

        /**
         * Ends it at once.
         */
        void kill();

        /**
         * @return if it was asked to end.
         */
        boolean isQuitting();

        /**
         * @return the most memory that it could use, in MB, if it was refused more for
         *         this file, or 0.
         */
        default long getMemoryLimitReached() {
            return 0;
        }

        /**
         * @return the time that the processors worked for it, in milliseconds.
         */
        default long getWorkTime() {
            return 0;
        }
    }

    /**
     * Gets what MPlayer tells, from a thread of the process.
     */
    interface Handler {

        void line(String line);

        void exited(int exitCode);
    }

    /**
     * Starts MPlayer.
     */
    interface Launcher {

        Instance start(List<String> args, Handler handler) throws IOException;
    }

    private final MPlayerSetup setup;
    private final Listener listener;
    private final Launcher launcher;
    private final ScheduledExecutorService executor;
    // Shorter in tests
    long startTimeout = Watchdog.WORK_LIMIT;
    long stuckTime = Watchdog.IDLE_LIMIT;
    long nothingShownTime = NOTHING_SHOWN_TIME;
    long giveUpTime = GIVE_UP_TIME;
    long indexTimeout = INDEX_TIMEOUT;
    long headerTimeout = HEADER_TIMEOUT;
    long lostQueryTime = LOST_QUERY_TIME;
    long dragTimeout = DRAG_TIMEOUT;
    long copyWait = COPY_WAIT;
    long silenceTime = SILENCE_TIME;

    // Number of the last file asked to be opened or stopped: what is told about
    // others is not told anymore. Guarded by tellLock, which is also taken to
    // tell something, so that nothing is told about a file after another was asked.
    private final Object tellLock = new Object();
    private int requests;

    // The address of the file whose start is being read, withdrawn when another is
    // asked: it may be slow to read
    private volatile String checked;

    // Options, kept for the next files. Changed in the executor.
    private double speed = 1;
    private double volume = 1;
    private boolean loop;
    private int rotation;
    private boolean gray;
    private boolean blur;
    // If the picture was told to be hidden
    private boolean hidden;
    // The last frame copied, or being copied
    private FrameCopy copy;
    // Of the file opened
    private double zoom = 1;
    private double zoomX = 0.5;
    private double zoomY = 0.5;

    // The file opened, or null
    private Session session;
    // The last one, how it was started, and its index if it is a raw video stream:
    // it may be opened again, e.g. in another window
    private IStreamSource lastSource;
    private StartOptions lastOptions;
    private RawVideoIndex lastIndex;

    public MPlayerClient(MPlayerSetup setup, Listener listener) {
        this(setup, listener, (args, handler) -> new MPlayerProcess(setup, args, handler));
    }

    /**
     * @param launcher
     *            starts MPlayer, another one in tests.
     */
    MPlayerClient(MPlayerSetup setup, Listener listener, Launcher launcher) {
        this.setup = setup;
        this.listener = listener;
        this.launcher = launcher;
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "MPlayerClient");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(() -> safely(this::poll), POLL_INTERVAL, POLL_INTERVAL,
                TimeUnit.MILLISECONDS);
    }

    /**
     * A file opened.
     */
    private final class Session {
        final int request;
        final IStreamSource item;
        // What MPlayer reads: the item, with its header repaired, or with an index
        IStreamSource source;
        final String name;
        String url;
        boolean repaired;
        final LongSupplier window;
        // Clockwise degrees told by the metadata of the item, or -1
        final int rotationHint;
        // How MPlayer is started for it
        final StartOptions options;
        // If it is a raw video stream: its index, the part of it that MPlayer reads,
        // and the time to start at when it is found, or NaN
        RawVideoIndex index;
        RawVideoIndex.Part part;
        double wantedStart = Double.NaN;
        long durationToldAt;
        // If it was found in the file, as MPlayer does not tell the right one
        boolean durationFound;

        // What is known
        double duration = Double.NaN;
        // Of the first timestamps, subtracted from the times told by MPlayer
        double startTime;
        int width;
        int height;
        // If MPlayer showed some picture. Set by the thread that reads what it tells
        volatile boolean shown;
        // If none can be decoded, so just the sound is played, and if there was some
        boolean noPictures;
        boolean heard;
        // If the last frame of the video is searched: its time may not be known yet
        boolean lastFrameWanted;
        // What was told about the parts that can't be read, and when it was looked at
        String unreadable;
        long unreadableAt;
        // Null until MPlayer shows one
        Picture picture;
        VideoColors colors = VideoColors.UNKNOWN;
        // If the best output of the video did not work with it
        boolean filterOutput;
        double frameRate;
        String format;
        String videoCodec;
        boolean seekable = true;
        // Told by the header of the file, NaN if it does not
        double videoEnd = Double.NaN;
        // If seeks may go to any packet, not just to key frames
        boolean anyPacket;
        int videoId = -1;
        // Clockwise degrees told by MPlayer, or -1
        int fileRotation = -1;
        final List<AudioTrack> tracks = new ArrayList<>();
        int trackId = -1;
        boolean trackChosen;
        // If its audio is not played: no audio device, or its format is not supported
        boolean audioLost;
        // If the file has audio that MPlayer does not see, as its header was repaired
        boolean audioHidden;

        // What is played
        State state;
        double time;
        // When it was last asked to play or pause, in milliseconds
        long stateChangedAt;
        int restarts;
        // Times that MPlayer went on after the last frame while one was searched, and
        // that it had to read the file from its beginning to find one
        int endsPassed;
        int rereads;
        // If the audio is not known to go on after the video: maybe the file was cut
        boolean cut;
        // If the frames are shown by their rate, not by their times, which are wrong
        boolean byRate;
        // Where it ended before its duration the last time, how many times it was tried
        // again after there, and in all
        double endedAt = Double.NaN;
        int skips;
        int allSkips;
        // Where it had to be ended the last time, and how many times around there
        double stuckAt = Double.NaN;
        int stuck;
        // What is known of its frames, null until it starts
        FrameSeek.Memory memory;
        Run run;
        // The one that played to the end: idle, it goes on showing the last frame until
        // another one starts
        Run last;

        Session(int request, IStreamSource source, String name, String url, LongSupplier window, int rotationHint,
                StartOptions options, RawVideoIndex index) {
            this.request = request;
            this.item = source;
            this.source = source;
            this.name = name;
            this.url = url;
            this.window = window;
            this.rotationHint = rotationHint;
            this.options = options;
            this.index = index;
        }

        Info getInfo() {
            int track = -1;
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i).id() == trackId && !audioLost) {
                    track = i;
                }
            }
            // As it is shown: with the shape of its pixels, and turned as the file tells
            int shownWidth = picture == null ? width : (int) Math.round(height * picture.shape());
            boolean turned = getFileTurns() % 2 != 0;
            List<AudioTrack> all = tracks.isEmpty() && audioHidden ? List.of(new AudioTrack(-1, null, null, null))
                    : List.copyOf(tracks);
            return new Info(duration, turned ? height : shownWidth, turned ? shownWidth : height, frameRate, format,
                    noPictures ? null : videoCodec, all, track, seekable);
        }

        private int getFileTurns() {
            return (fileRotation >= 0 ? fileRotation : Math.max(0, rotationHint)) / 90;
        }

        View getView() {
            return new View(Math.floorMod(getFileTurns() + rotation, 4), gray, blur, zoom, zoomX, zoomY);
        }
    }

    /**
     * A query of the time sent.
     *
     * @param search
     *            that asked it, or null.
     */
    private record TimeQuery(long sentAt, FrameSeek search) {
    }

    /**
     * MPlayer started for a session.
     */
    private final class Run implements Handler {
        final Session session;
        final double start;
        // If the frame at the start is searched, else it starts at a key frame near it
        final boolean exact;
        // Null if just the audio is played
        final VideoOutput output;
        Instance process;
        final long startedAt = System.currentTimeMillis();

        // Tells if it is stuck
        Watchdog watchdog;

        // If it told that it started playing
        boolean playing;
        boolean ended;
        boolean noVideo;
        boolean noAudio;
        long playingAt;
        String exit;
        final Deque<String> errors = new ArrayDeque<>();

        // The queries sent and not answered yet, in the order they were sent
        final Deque<TimeQuery> timeQueries = new ArrayDeque<>();
        // Number of pictures shown and the time that came with the last one, just for
        // who reads its lines, and when the line that is taken now was told
        private int pictures;
        private double printed = Double.NaN;
        int picturesTold;
        double printedTold = Double.NaN;
        // Marks sent and not answered yet: until then the answers are of queries given
        // up
        int marks;
        int timeErrors;

        // How MPlayer is after the commands sent. Silent: its volume is still 0, as it
        // was started to search a time or to be paused
        boolean paused;
        boolean silent;
        boolean audioOff;
        double speed;
        double sentVolume;

        // The frame found by the last search while it is shown, else NaN, and the time
        // told last
        double shown = Double.NaN;
        double about = Double.NaN;

        // The frame being searched, and what to search after it
        FrameSeek search;
        long searchAt;
        Supplier<FrameSeek> nextSearch;
        // Frames to go forward, or back if negative, after it
        int nextFrames;
        // The time searched last, and if a frame before it was, not to lose audio
        double wanted = Double.NaN;
        boolean early;
        // If it was playing when that was asked, so its audio is ready to be heard
        boolean heardThere;
        // Asked while the user drags the position: the exact one is not wanted yet
        boolean dragging;

        // Where it is while it goes on with just the sound, after the last picture
        final TailClock tail = new TailClock();

        // The last time told while it plays, and when it changed
        double lastTime = Double.NaN;
        long lastTimeAt;
        // The time before it jumped too far, if it did, and before a pause was skipped,
        // until it goes on after it
        double jumpedFrom = Double.NaN;
        double skippedFrom = Double.NaN;

        // The last start or seek without a search, until its time is known
        double seekTarget = Double.NaN;
        long seekAt;
        long lastSeekAt;
        // Asked while the user drags the position, sent later
        double pendingSeek = Double.NaN;

        Run(Session session, double start, boolean exact, long windowId) {
            this.session = session;
            this.start = start;
            this.exact = exact;
            this.output = windowId == 0 ? null : createOutput(windowId, new OutputPlayer(this));
        }

        @Override
        public void line(String line) {
            String text = withoutPrefix(line);
            if (text.startsWith(PICTURE)) {
                session.shown = true;
                pictures++;
                printed = getPictureTime(text);
                return;
            }
            int shown = pictures;
            double time = printed;
            later(() -> {
                picturesTold = shown;
                printedTold = time;
                onLine(this, line);
            });
        }

        @Override
        public void exited(int exitCode) {
            later(() -> onExit(this, exitCode));
        }

        boolean isCurrent() {
            return session == MPlayerClient.this.session && session.run == this;
        }

        /**
         * @return if there are frames to search, not just audio.
         */
        boolean hasFrames() {
            return output != null && !noVideo;
        }

        void send(String command) {
            process.send(command);
        }

        /**
         * @return for how long an answer is missing, in milliseconds: to the file given
         *         when it was started, or to the oldest query of the time.
         */
        long getSilence(long now) {
            return !playing ? now - startedAt : timeQueries.isEmpty() ? 0 : now - timeQueries.peekFirst().sentAt();
        }

        Watchdog createWatchdog(long idleLimit, long workLimit) {
            return new Watchdog(() -> getWaitedTime(session), process::getWorkTime, idleLimit, workLimit);
        }

        void askTime(FrameSeek search) {
            timeQueries.add(new TimeQuery(System.currentTimeMillis(), search));
        }

        void quit() {
            process.quit();
            closeOutput();
        }

        void kill() {
            process.kill();
            closeOutput();
        }

        void closeOutput() {
            if (output != null) {
                output.close();
            }
        }
    }

    /**
     * What the output of the video needs.
     */
    private final class OutputPlayer implements VideoOutput.Player {
        private final Run run;

        OutputPlayer(Run run) {
            this.run = run;
        }

        @Override
        public void send(String command) {
            run.send(command);
        }

        @Override
        public void sendAndShowAgain(String command) {
            if (!run.hasFrames()) {
                return;
            }
            if (run.paused && run.search == null) {
                run.heardThere = false;
                startSearch(run, FrameSeek.again("pausing_keep " + command, run.session.startTime, run.session.memory));
            } else {
                // A frame that is being searched is still to be shown
                run.send("pausing_keep_force " + command);
            }
        }

        @Override
        public void pictureKnown(Picture picture) {
            boolean changed = !picture.equals(run.session.picture);
            run.session.picture = picture;
            if (changed && run.playing) {
                tellOpened(run.session);
            }
        }

        @Override
        public void outputFailed(String reason) {
            if (run.isCurrent()) {
                run.session.filterOutput = true;
                run.session.options.onOutputChanged();
                restart(run.session);
            }
        }
    }

    private void safely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | Error e) {
            // Also an error, e.g. without memory: the player goes on
            LOGGER.warn("Error in the media player", e);
        }
    }

    private void later(Runnable action) {
        try {
            executor.execute(() -> safely(action));
        } catch (RejectedExecutionException e) {
            // Closed
        }
    }

    // Told to the listener, if it is still about the file asked

    private void tellOpened(Session s) {
        synchronized (tellLock) {
            if (s.request == requests) {
                listener.opened(s.getInfo());
            }
        }
    }

    private void tellStatus(Session s) {
        tellStatus(s, s.run != null ? !s.run.playing : !Double.isNaN(s.wantedStart));
    }

    private void tellStatus(Session s, boolean waiting) {
        synchronized (tellLock) {
            if (s.request == requests) {
                listener.status(s.state, s.time, waiting);
            }
        }
    }

    /**
     * Tells how much of the item can't be read, if that changed. MPlayer gets zeros
     * for it and goes on, so nothing else would tell it.
     */
    private void tellUnreadable(Session s) {
        String unreadable = getUnreadable(s);
        if (!Objects.equals(unreadable, s.unreadable)) {
            s.unreadable = unreadable;
            synchronized (tellLock) {
                if (s.request == requests) {
                    listener.unreadable(unreadable);
                }
            }
        }
    }

    private void tellFailed(Session s, String message) {
        // The message is shown in the place of the video
        endLast(s);
        synchronized (tellLock) {
            if (s.request == requests) {
                listener.failed(message);
            }
        }
    }

    // Commands

    @Override
    public void prepare() {
        later(() -> {
            try {
                MediaStreamServer.get();
            } catch (IOException e) {
                LOGGER.warn("Error starting the server of the media player", e);
            }
        });
    }

    /**
     * What was asked before is not told anymore, and is not waited for.
     *
     * @return the number of the new request.
     */
    private int newRequest() {
        int request;
        synchronized (tellLock) {
            request = ++requests;
        }
        withdraw(checked);
        return request;
    }

    private static void withdraw(String url) {
        if (url != null) {
            try {
                MediaStreamServer.get().withdraw(url);
            } catch (IOException e) {
                // Not started
            }
        }
    }

    @Override
    public void open(IStreamSource source, String name, double time, boolean play, LongSupplier window) {
        int request = newRequest();
        later(() -> {
            close(session);
            session = null;
            String url = null;
            String refused;
            boolean transportStream = false;
            boolean anyPacket = false;
            RawVideoIndex index = null;
            try {
                url = MediaStreamServer.get().publish(source, name);
                checked = url;
                if (!isAsked(request)) {
                    refused = "Not needed anymore";
                } else {
                    // The same bytes that MPlayer will get
                    try (SeekableInputStream in = MediaStreamServer.get().open(url)) {
                        ManifestCheck.Start start = ManifestCheck.read(in);
                        refused = start.refused();
                        transportStream = start.transportStream();
                        anyPacket = transportStream || start.programStream();
                    }
                    if (refused == null && window != null) {
                        index = getIndex(source, name, url);
                    }
                }
            } catch (IOException | RuntimeException | Error e) {
                // Whatever it is, the user must not wait for ever
                if (isAsked(request)) {
                    LOGGER.warn("Error reading {} to play it", name, e);
                }
                refused = e instanceof IOException && e.getMessage() != null ? e.getMessage() : e.toString();
            } finally {
                checked = null;
            }
            if (refused != null) {
                LOGGER.info("Not given to MPlayer: {}: {}", name, refused);
                withdraw(url);
                synchronized (tellLock) {
                    if (request == requests) {
                        listener.failed(refused);
                    }
                }
                return;
            }
            if (source != lastSource) {
                lastSource = source;
                lastOptions = new StartOptions(getThreads(source), setup.getCodecs());
                if (transportStream && setup.isWindows()) {
                    lastOptions.setFarPackets();
                }
            }
            lastIndex = index;
            Session s = new Session(request, source, name, url, window, getRotationHint(source), lastOptions, index);
            s.anyPacket = anyPacket;
            s.state = play ? State.PLAYING : State.PAUSED;
            s.time = Math.max(0, time);
            session = s;
            zoom = 1;
            readHeader(s);
            startRun(s, s.time);
        });
    }

    /**
     * @return the index of an item, or null if it is not a raw video stream.
     */
    private RawVideoIndex getIndex(IStreamSource source, String name, String url) throws IOException {
        if (source == lastSource && lastIndex != null && lastIndex.isComplete()) {
            return lastIndex;
        }
        try (InputStream in = MediaStreamServer.get().open(url)) {
            return RawVideoIndex.open(source, name, in);
        }
    }

    /**
     * Finds how the colors of the video are coded, what must be told to its decoder,
     * and the duration if MPlayer can just estimate it. In a thread of its own, as
     * some items are slow to read. Others take some milliseconds, and are waited
     * for: MPlayer is started just once then.
     */
    private void readHeader(Session s) {
        String url = s.url;
        CompletableFuture<VideoHeaderReader.Header> video = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                readHeader(s, url, video);
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("Header not read", e);
            }
        }, "MPlayerClient-header");
        thread.setDaemon(true);
        thread.start();
        if (s.window == null) {
            return;
        }
        VideoHeaderReader.Header header = video.copy().completeOnTimeout(null, headerTimeout, TimeUnit.MILLISECONDS)
                .join();
        if (header != null) {
            onHeader(s, header);
        } else {
            video.thenAccept(late -> later(() -> onHeader(s, late)));
        }
    }

    private void onHeader(Session s, VideoHeaderReader.Header header) {
        s.colors = header.colors();
        s.videoEnd = header.videoEnd();
        limitEnd(s);
        if (s.run != null && s.run.output != null) {
            s.run.output.setColors(s.colors);
        }
        if (s.options.setHeader(header) && s.run != null) {
            startAgain(s, s.run);
        }
    }

    private void onDuration(Session s, double duration) {
        s.duration = duration;
        s.durationFound = true;
        if (s.memory != null && !s.memory.endPassed) {
            s.memory.end = s.startTime + duration;
        }
        if (s.run != null && s.run.playing) {
            tellOpened(s);
        }
    }

    /**
     * Reads the header with what is read for MPlayer, which needs it too: the item
     * is opened just once, and it is not read anymore when it is not played anymore.
     *
     * @param url
     *            of the item as it is.
     * @param video
     *            given what the header tells about the video.
     */
    private void readHeader(Session s, String url, CompletableFuture<VideoHeaderReader.Header> video)
            throws IOException {
        try (SeekableInputStream in = MediaStreamServer.get().open(url)) {
            readHeader(s, in, video);
            return;
        } catch (IOException e) {
            if (!isAsked(s)) {
                throw e;
            }
        }
        // MPlayer gets the item with another header now, which may tell something else
        try (SeekableInputStream in = s.item.getDirectInputStream()) {
            readHeader(s, in, video);
        }
    }

    private void readHeader(Session s, SeekableInputStream in, CompletableFuture<VideoHeaderReader.Header> video)
            throws IOException {
        // The size can't be read if the item was withdrawn: neither what is before it
        if (s.window != null) {
            VideoHeaderReader.Header header = VideoHeaderReader.readHeader(in);
            in.size();
            video.complete(header);
        }
        double duration = MatroskaDuration.read(in);
        in.size();
        if (duration > 0) {
            later(() -> onDuration(s, duration));
        }
    }

    /**
     * MPlayer tells the duration of the whole file: the video may end long before.
     */
    private static void limitEnd(Session s) {
        if (s.memory != null && s.videoEnd < s.duration) {
            s.memory.end = Math.min(s.memory.end, s.startTime + s.videoEnd);
        }
    }

    /**
     * @return the clockwise rotation in degrees that the metadata of an item
     *         tells, or -1.
     */
    private static int getRotationHint(IStreamSource source) {
        int rotation = getNumber(source, ExtraProperties.VIDEO_META_PREFIX + "rotation", "rotation");
        return rotation == Integer.MIN_VALUE ? -1 : Math.floorMod(rotation, 360);
    }

    /**
     * @return the number of threads to decode an item. Each one holds a frame, and
     *         the audio switched on after a search starts after them: more are used
     *         just for the videos that need them. Never less than 8, not even with
     *         less processors: with 2 or 4 threads MPlayer crashes at random when it
     *         starts with some codecs, as MPEG-4 and VP8.
     */
    private static int getThreads(IStreamSource source) {
        long width = Math.max(0, getNumber(source, ExtraProperties.VIDEO_META_PREFIX + "Width"));
        long height = Math.max(0, getNumber(source, ExtraProperties.VIDEO_META_PREFIX + "Height"));
        return width * height > 1920 * 1088 ? 16 : 8;
    }

    /**
     * @return a number of the metadata of an item, or Integer.MIN_VALUE if it does
     *         not tell it.
     */
    private static int getNumber(IStreamSource source, String... keys) {
        if (source instanceof IItemReader && ((IItemReader) source).getMetadata() != null) {
            for (String key : keys) {
                String value = ((IItemReader) source).getMetadata().get(key);
                if (value != null) {
                    try {
                        return Integer.parseInt(value.trim());
                    } catch (NumberFormatException e) {
                        // Told by MPlayer
                    }
                }
            }
        }
        return Integer.MIN_VALUE;
    }

    @Override
    public void stop() {
        newRequest();
        later(() -> {
            close(session);
            session = null;
        });
    }

    @Override
    public void play() {
        later(() -> {
            Session s = session;
            if (s == null) {
                return;
            }
            s.stateChangedAt = System.currentTimeMillis();
            if (s.state == State.ENDED) {
                s.state = State.PLAYING;
                s.time = 0;
                startRun(s, 0);
            } else if (s.run == null) {
                s.state = State.PLAYING;
                startRun(s, s.time);
            } else if (s.state == State.PAUSED) {
                s.state = State.PLAYING;
                if (s.run.playing && s.run.search == null) {
                    // Else when the frame searched is found
                    playShown(s.run);
                }
            }
            tellStatus(s);
        });
    }

    @Override
    public void pause() {
        later(() -> {
            Session s = session;
            if (s != null && s.state == State.PLAYING) {
                s.stateChangedAt = System.currentTimeMillis();
                s.state = State.PAUSED;
                if (s.run != null && s.run.playing && !s.run.paused) {
                    s.run.send(PAUSE);
                    s.run.paused = true;
                }
                tellStatus(s);
            }
        });
    }

    @Override
    public void seek(double time, boolean exact) {
        later(() -> {
            Session s = session;
            if (s == null) {
                return;
            }
            double to = Math.max(0, s.duration > 0 ? Math.min(s.duration, time) : time);
            boolean ended = s.state == State.ENDED;
            s.time = to;
            s.lastFrameWanted = false;
            if (!Double.isNaN(s.wantedStart)) {
                // When that part of the stream is read
                s.wantedStart = to;
            } else if (!ended && !isIndexed(s, to)) {
                if (exact) {
                    startRun(s, to);
                }
            } else if (ended || s.run == null) {
                s.state = s.state == State.PLAYING ? State.PLAYING : State.PAUSED;
                if (exact) {
                    startRun(s, to);
                }
            } else if (!s.run.playing) {
                // Applied when it starts, after which nothing else was asked
                s.run.pendingSeek = to;
                s.run.nextFrames = 0;
            } else if (exact && s.run.getSilence(System.currentTimeMillis()) > silenceTime) {
                // It waits for a part of the item that can't be read, or decodes something that
                // does not end: another one goes there
                LOGGER.info("MPlayer does not answer, starting it again at {} s: {}", to, s.name);
                startRun(s, to);
            } else if (s.window != null && !s.noPictures && (s.run.output != null) == isAfterVideo(s, to)) {
                // The audio goes on after the video, or it goes back to the video
                if (exact) {
                    leaveAtEnd(s);
                    startRun(s, to);
                }
            } else if (s.run.hasFrames()) {
                if (exact) {
                    find(s.run, to);
                } else {
                    drag(s.run, to);
                }
            } else if (exact) {
                find(s.run, to);
            } else if (System.currentTimeMillis() - s.run.lastSeekAt < SEEK_INTERVAL) {
                s.run.pendingSeek = to;
            } else {
                sendSeek(s.run, to);
            }
            tellStatus(s);
        });
    }

    @Override
    public void step(boolean forward) {
        later(() -> {
            Session s = session;
            if (s == null || s.state == State.ENDED && forward) {
                return;
            }
            if (s.run == null && s.last != null) {
                // From the last frame
                startRun(s, getLastFrameTime(s));
            } else if (s.run != null && s.run.output == null && s.window != null && !s.noPictures && !forward) {
                // Just the audio is played, after the video: to its last frame
                s.stateChangedAt = System.currentTimeMillis();
                s.state = State.PAUSED;
                s.time = getLastFrameTime(s);
                s.lastFrameWanted = true;
                startRun(s, s.time);
                tellStatus(s);
                return;
            }
            Run run = s.run;
            if (run == null || !run.hasFrames()) {
                return;
            }
            s.stateChangedAt = System.currentTimeMillis();
            s.state = State.PAUSED;
            run.nextFrames += forward ? 1 : -1;
            if (run.playing && run.search == null) {
                searchNext(run);
            }
            // Else when it starts, or when the frame being searched is found
            tellStatus(s);
        });
    }

    @Override
    public void setSpeed(double value) {
        later(() -> {
            speed = Math.max(MIN_SPEED, Math.min(MAX_SPEED, value));
            Run run = getPlayingRun();
            if (run != null && run.speed != SEARCH_SPEED) {
                sendSpeed(run);
            }
        });
    }

    /**
     * Plays at the speed wanted. Faster than it can be heard, the audio is switched
     * off, not just silent: with it, MPlayer goes on to where the audio already is
     * when the speed is reduced, some seconds after the frame being shown, and
     * shows nothing if it can't decode the video in time. Audio alone is not played
     * faster than that.
     */
    private void sendSpeed(Run run) {
        Session s = run.session;
        boolean silent = speed > MAX_AUDIO_SPEED && run.hasFrames() && s.videoCodec != null;
        if (silent && !run.audioOff) {
            run.send("pausing_keep_force switch_audio -2");
            run.audioOff = true;
        }
        double wanted = silent ? speed : Math.min(MAX_AUDIO_SPEED, speed);
        if (run.speed != wanted) {
            run.send("pausing_keep_force speed_set " + format(wanted));
            run.speed = wanted;
        }
        if (!silent && run.audioOff) {
            if (s.trackId >= 0) {
                switchAudio(run, s.trackId);
            }
            run.audioOff = false;
        }
    }

    @Override
    public void setVolume(double value) {
        later(() -> {
            volume = Math.max(0, value);
            Run run = getPlayingRun();
            if (run != null && !run.audioOff && !run.silent) {
                run.send("pausing_keep_force volume " + format(getVolumeValue()) + " 1");
            }
        });
    }

    @Override
    public void setLoop(boolean value) {
        // Done here when it ends: MPlayer would go back to where it was started
        later(() -> loop = value);
    }

    @Override
    public void setAudioTrack(int track) {
        later(() -> {
            Session s = session;
            if (s == null || track < 0 || track >= s.tracks.size()) {
                return;
            }
            s.trackId = s.tracks.get(track).id();
            s.trackChosen = true;
            s.options.setAudioChosen();
            // Told again if it is
            s.audioLost = false;
            if (s.run != null && !s.run.playing) {
                // It was started with the other one
                restart(s);
            }
            Run run = getPlayingRun();
            if (run != null && !run.audioOff) {
                // What was read of the file until now has no audio of the other track, so it is
                // read again. With frames, it is switched on when it plays
                quiet(run);
                if (!run.hasFrames()) {
                    switchAudio(run, s.trackId);
                }
                if (!run.hasFrames() || s.state == State.PLAYING) {
                    find(run, s.time);
                }
            }
            // Else when it is switched on
            tellOpened(s);
        });
    }

    /**
     * Switches the audio to another track. MPlayer forgets the volume then: it is
     * sent at once with it, so that nothing is heard louder than wanted.
     */
    private void switchAudio(Run run, int trackId) {
        run.send("pausing_keep_force switch_audio " + trackId + "\npausing_keep_force volume "
                + format(getVolumeValue()) + " 1");
    }

    @Override
    public void setView(int quarterTurns, boolean grayValue, boolean blurValue) {
        later(() -> {
            rotation = Math.floorMod(quarterTurns, 4);
            gray = grayValue;
            blur = blurValue;
            updateView();
        });
    }

    @Override
    public void setZoom(double value, double centerX, double centerY) {
        later(() -> {
            zoom = Math.max(1, value);
            zoomX = centerX;
            zoomY = centerY;
            updateView();
        });
    }

    /**
     * Gives the frame at the time told, which another MPlayer searches: this one
     * can't give it.
     */
    @Override
    public void copyFrame(Consumer<Frame> consumer) {
        later(() -> copyFrame(session, consumer, System.currentTimeMillis() + copyWait));
    }

    private void copyFrame(Session s, Consumer<Frame> consumer, long limit) {
        long now = System.currentTimeMillis();
        // If another item was opened, this one has no MPlayer anymore
        if (s == null || s.state != State.PAUSED || s.run == null || !s.run.hasFrames() || blur || now > limit) {
            consumer.accept(null);
        } else if (!s.run.playing || s.run.search != null || s.run.dragging
                || now < s.stateChangedAt + 3 * POLL_INTERVAL) {
            // The one to be shown is still searched, maybe by an MPlayer that is starting,
            // or its time may not be told yet
            executor.schedule(() -> safely(() -> copyFrame(s, consumer, limit)), POLL_INTERVAL,
                    TimeUnit.MILLISECONDS);
        } else {
            endCopy();
            copy = new FrameCopy(setup, launcher, s.time, s.startTime, s.getView(), s.run.output, consumer);
            copy.start(s.source, s.name);
        }
    }

    /**
     * Just one frame is copied at a time, and none of an item that is not open
     * anymore.
     */
    private void endCopy() {
        if (copy != null) {
            copy.cancel();
            copy = null;
        }
    }

    /**
     * @return how the video is shown by an MPlayer.
     */
    VideoOutput createOutput(long windowId, VideoOutput.Player player) {
        return VideoOutput.create(setup, session.filterOutput, windowId, session.getView(), session.picture,
                session.colors, player);
    }

    /**
     * Hides the picture if it should be gray or blurred and MPlayer did not do it in
     * time, and shows it again when it did. While another frame is searched it does
     * not wait: MPlayer could show one that was not seen yet as it is.
     */
    private void hideExposed() {
        Run run = session == null ? null : session.run;
        boolean value = false;
        if (run != null && run.output != null) {
            long wait = run.search != null || run.dragging ? 0 : EXPOSED_TIME;
            value = run.output.isExposedSince(System.currentTimeMillis() - wait);
        }
        if (hidden != value) {
            hidden = value;
            listener.hidePicture(value);
        }
    }

    private void updateView() {
        Session s = session;
        if (s == null) {
            return;
        }
        if (s.run != null && s.run.output != null) {
            if (!s.run.output.setView(s.getView())) {
                restart(s);
            }
            hideExposed();
        } else if (s.run != null) {
            // Just the audio is played, after the video
            if (s.last != null && !s.getView().equals(s.last.output.view)) {
                endLast(s);
            }
        } else if (s.last != null && !s.getView().equals(s.last.output.view)) {
            // Without a file MPlayer can't show its last frame in another way
            restart(s);
        }
        if (s.last != null) {
            View shown = s.last.output.view;
            View wanted = s.getView();
            if (wanted.blur() && !shown.blur() || wanted.gray() && !shown.gray()) {
                // Not to be seen as it is anymore, not even until another MPlayer starts
                endLast(s);
            }
        }
    }

    @Override
    public void close() {
        newRequest();
        later(() -> {
            close(session);
            session = null;
            hideExposed();
            executor.shutdown();
        });
    }

    private Run getPlayingRun() {
        Session s = session;
        return s != null && s.run != null && s.run.playing ? s.run : null;
    }

    // Runs

    private void close(Session s) {
        if (s == null) {
            return;
        }
        endCopy();
        if (s.run != null) {
            // Not asked to end: the window that it draws in may be about to be destroyed,
            // and Windows waits then for the window of MPlayer, and the interface with it
            s.run.kill();
            s.run = null;
        }
        endLast(s);
        if (s.index != null) {
            s.index.close();
        }
        withdraw(s.url);
    }

    /**
     * Ends the MPlayer that shows the last frame, if there is one.
     */
    private static void endLast(Session s) {
        if (s.last != null) {
            s.last.kill();
            s.last = null;
        }
    }

    /**
     * If the video is played, leaves it at its last frame while just the audio goes
     * on after it.
     */
    private void leaveAtEnd(Session s) {
        Run run = s.run;
        if (run == null || !run.hasFrames()) {
            return;
        }
        run.search = null;
        run.nextSearch = null;
        quiet(run);
        // To the last key frame, and from there to the end
        run.send("pausing_keep seek " + format(Math.max(0, getLastFrameTime(s))) + " 2");
        run.send(PLAY);
        endLast(s);
        s.last = run;
        s.run = null;
    }

    /**
     * Starts MPlayer again at the time played, as it was, or at the last frame after
     * the end.
     */
    private void restart(Session s) {
        if (s.run != null) {
            s.run.kill();
            s.run = null;
        }
        startRun(s, getWanted(s));
    }

    private void startRun(Session s, double start) {
        startRun(s, start, true);
    }

    /**
     * @param exact
     *            if the frame shown at that time is wanted, else it starts at a key
     *            frame near it, with the audio.
     */
    private void startRun(Session s, double start, boolean exact) {
        s.wantedStart = Double.NaN;
        if (s.run != null) {
            s.run.kill();
            s.run = null;
        }
        long windowId = 0;
        if (s.window != null && !s.noPictures && !isAfterVideo(s, start)) {
            windowId = s.window.getAsLong();
            if (windowId == 0) {
                // Its window is not shown now: started again when it is
                s.state = s.state == State.PLAYING ? State.PAUSED : s.state;
                tellStatus(s);
                return;
            }
        }
        if (s.index != null && !useIndex(s, start)) {
            s.wantedStart = start;
            tellStatus(s, true);
            return;
        }
        Run run = new Run(s, start, exact && start > 0, windowId);
        s.run = run;
        if (start > 1) {
            run.seekTarget = start;
            run.seekAt = run.startedAt;
        }
        try {
            run.process = launcher.start(getArgs(s, run), run);
        } catch (IOException | RuntimeException | Error e) {
            LOGGER.warn("Error starting MPlayer", e);
            run.closeOutput();
            s.run = null;
            tellFailed(s, e.toString());
            return;
        }
        run.watchdog = run.createWatchdog(Watchdog.START_IDLE_LIMIT, startTimeout);
        // Through its input, not to be in its command line. If it is to be paused, at
        // the first frame: a pause asked after it shows the second one
        run.paused = s.state != State.PLAYING || run.exact;
        run.send((run.paused ? "pausing " : "") + LOAD_FILE + s.url);
        // Answered after it starts playing, or with an error if it could not open the file
        run.send("pausing_keep_force get_property filename");
        tellStatus(s, true);
    }

    /**
     * Starts MPlayer again for a file, in the way that its options tell now.
     */
    private void startAgain(Session s, Run run) {
        LOGGER.info("Starting MPlayer again for {}: {}", s.name, s.options);
        double start = s.state == State.ENDED ? getLastFrameTime(s) : s.time;
        s.memory = null;
        if (s.options.getVideo() >= 0 && s.options.getVideo() != s.videoId) {
            s.videoId = s.options.getVideo();
            s.fileRotation = -1;
        }
        if (s.options.getAudio() >= 0 && !s.trackChosen) {
            s.trackId = s.options.getAudio();
        }
        startRun(s, start);
        if (s.run != null) {
            s.run.nextFrames = run.nextFrames;
        }
    }

    /**
     * @return if MPlayer opened a video and never showed a picture of it. If it did
     *         not start at the beginning, it may just be too near the end.
     */
    private static boolean isNothingShown(Run run) {
        return run.hasFrames() && run.playing && !run.session.shown && run.start == 0;
    }

    /**
     * No picture of a video was shown, and there will be none: starts MPlayer in
     * another way or, if there is none and it has no audio either, tells it.
     *
     * @return if it is not played anymore as it was.
     */
    private boolean onNothingShown(Session s, Run run) {
        if (s.options.onNothingShown(!run.noAudio) || removeIndex(s)) {
            startAgain(s, run);
            return true;
        }
        if (!run.noAudio) {
            if (run.playing && !run.ended && run.hasFrames()) {
                // Maybe there are pictures later: not if it already read the whole file
                run.send("pausing_keep_force get_property percent_pos");
            }
            return false;
        }
        String failure = getFailure(run);
        run.kill();
        s.run = null;
        tellFailed(s, addDetails(Messages.getString("MediaPlayer.NothingDecoded"), failure));
        return true;
    }

    /**
     * The whole file was read and no picture could be decoded: plays its sound as if
     * it had no video. With it MPlayer can't tell the time, and if the sound can't
     * be decoded either it never ends.
     */
    private void playWithoutPictures(Session s) {
        LOGGER.warn("No picture can be decoded, just the sound is played: {}", s.name);
        s.noPictures = true;
        startRun(s, s.time);
    }

    private static String addDetails(String message, String details) {
        return details == null ? message : message + "\n" + details;
    }

    /**
     * Until there is a picture MPlayer reads the file, and does not answer.
     *
     * @return if it decoded for so long that there will be none.
     */
    private boolean isWorkingInVain(Run run, long now) {
        long limit = run.session.options.hasAnotherWay() ? nothingShownTime : giveUpTime;
        return isNothingShown(run) && now - run.playingAt > limit && run.process.getWorkTime() > limit;
    }

    // Raw video streams

    /**
     * @return if MPlayer can go to a time in what it reads: of a raw stream, it may
     *         be the part found when it was started.
     */
    private static boolean isIndexed(Session s, double time) {
        return s.part == null || s.part.complete() || time < s.part.duration();
    }

    /**
     * Gives MPlayer a raw stream with the index of what was read of it until now, if
     * it does not have it already.
     *
     * @return false if the time wanted was not reached yet.
     */
    private boolean useIndex(Session s, double time) {
        if (s.part == null) {
            s.index.await(indexTimeout, () -> !isAsked(s));
        } else if (s.part.complete() || isIndexed(s, time) && !s.index.isComplete()) {
            return true;
        }
        if (!s.index.isComplete() && s.index.getTimeRead() <= time) {
            return false;
        }
        RawVideoIndex.Part part = s.index.getPart();
        if (part != null && replaceSource(s, part.source(), ".mp4")) {
            s.part = part;
            s.memory = null;
            s.duration = s.index.getDuration();
        }
        return true;
    }

    /**
     * Gives MPlayer the raw stream as it is, if it could not play it with its index.
     *
     * @return false if it did not have one.
     */
    private boolean removeIndex(Session s) {
        if (s.part == null || !replaceSource(s, s.item, MediaStreamServer.getExtension(s.item, s.name))) {
            return false;
        }
        s.index.close();
        s.index = null;
        s.part = null;
        s.duration = Double.NaN;
        return true;
    }

    /**
     * Tells the duration of a raw stream, better known as it is read.
     */
    private void updateDuration(Session s, long now) {
        double duration = s.index.getDuration();
        if (duration != s.duration && (s.index.isComplete() || now - s.durationToldAt > WAITING_TIME)) {
            s.duration = duration;
            s.durationToldAt = now;
            tellOpened(s);
        }
    }

    /**
     * Makes MPlayer read something else the next time it is started.
     */
    private static boolean replaceSource(Session s, IStreamSource source, String extension) {
        try {
            String url = MediaStreamServer.get().publish(source, s.name, extension);
            MediaStreamServer.get().withdraw(s.url);
            s.source = source;
            s.url = url;
            return true;
        } catch (IOException e) {
            LOGGER.warn("Error publishing a stream for the media player", e);
            return false;
        }
    }

    private List<String> getArgs(Session s, Run run) {
        List<String> args = new ArrayList<>(List.of("-slave", "-idle", "-quiet", "-identify", "-msglevel",
                "global=6", "-noconsolecontrols", "-nomouseinput", "-noautosub", "-nosub", "-osdlevel", "0",
                "-nocache", "-mc", MAX_CORRECTION, "-autosync", AUTOSYNC, "-softvol", "-softvol-max",
                String.valueOf(MAX_GAIN), "-af", "scaletempo"));
        // Silent until paused, until the frame wanted is found, or until the audio is
        // switched off
        run.silent = s.state != State.PLAYING || run.exact || speed > MAX_AUDIO_SPEED;
        args.add("-volume");
        run.sentVolume = getVolumeValue();
        args.add(format(run.silent ? 0 : run.sentVolume));
        args.addAll(s.options.getArgs());
        if (s.byRate) {
            args.add("-nocorrect-pts");
        }
        run.speed = Math.min(MAX_AUDIO_SPEED, speed);
        if (run.speed != 1) {
            // A higher one is set when it starts playing
            args.add("-speed");
            args.add(format(run.speed));
        }
        if (s.trackChosen) {
            args.add("-aid");
            args.add(String.valueOf(s.trackId));
        }
        if (run.output != null) {
            args.addAll(run.output.getArgs());
            // Goes on showing the last frame after the end
            args.add("-fixed-vo");
        } else {
            args.add("-novideo");
        }
        if (isStartSought(run)) {
            args.add("-ss");
            args.add(format(run.start));
        }
        args.addAll(setup.getExtraArgs());
        if (run.output != null) {
            // The first one of the filters: the others work as without it
            args.add("-vf-pre");
            args.add(TELL_PICTURES);
        }
        return args;
    }

    /**
     * @return if MPlayer seeks to the time where it starts. If it can't in this
     *         file, a frame is searched from the beginning.
     */
    private static boolean isStartSought(Run run) {
        FrameSeek.Memory memory = run.session.memory;
        return run.start > 0 && !(run.exact && memory != null && memory.unseekable);
    }

    /**
     * @return the volume in the scale of MPlayer, from 0 to 100.
     */
    private double getVolumeValue() {
        return Math.min(100, volume * 10000 / MAX_GAIN);
    }

    static String format(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    /**
     * Leaves MPlayer paused and, if there is video, without audio, and ready to show
     * frames without waiting between them.
     */
    private void quiet(Run run) {
        if (!run.paused) {
            run.send(PAUSE);
            run.paused = true;
        }
        if (!run.hasFrames()) {
            return;
        }
        if (!run.audioOff) {
            run.send("pausing_keep_force switch_audio -2");
            run.audioOff = true;
        }
        if (run.speed != SEARCH_SPEED) {
            run.send(FAST);
            run.speed = SEARCH_SPEED;
        }
    }

    /**
     * Plays from the frame shown while it was paused.
     */
    private void playShown(Run run) {
        if (hasAudio(run.session) && (run.silent || run.audioOff)) {
            // The audio read until now is not heard, and it would start later than that. If
            // there is just audio, it was found a bit before the time wanted: not even
            // earlier now
            find(run, run.hasFrames() || Double.isNaN(run.wanted) ? run.session.time : run.wanted);
        } else {
            resume(run);
        }
    }

    /**
     * @return if audio is heard while a file plays.
     */
    private boolean hasAudio(Session s) {
        return !s.tracks.isEmpty() && !s.audioLost && speed <= MAX_AUDIO_SPEED;
    }

    /**
     * Sets the volume if it was not set yet, as it started silent.
     */
    private void endSilence(Run run) {
        if (run.silent) {
            run.send("pausing_keep_force volume " + format(getVolumeValue()) + " 1");
            run.silent = false;
        }
    }

    /**
     * Gives MPlayer the speed and the volume wanted, if it has others, and the
     * audio.
     */
    private void prepareToPlay(Run run) {
        // With the volume, if the audio is switched on
        run.silent &= !run.audioOff;
        sendSpeed(run);
        endSilence(run);
    }

    /**
     * Plays from the frame shown, after {@link #quiet} or a pause.
     */
    private void resume(Run run) {
        prepareToPlay(run);
        run.send(PLAY);
        run.paused = false;
        run.shown = Double.NaN;
        run.dragging = false;
        run.pendingSeek = Double.NaN;
        run.lastTime = Double.NaN;
        run.jumpedFrom = Double.NaN;
    }

    /**
     * Plays from the beginning. Nothing is searched, so the audio is not switched
     * off, and none of it is lost.
     */
    private void playFromBeginning(Run run) {
        Session s = run.session;
        if (s.memory.unseekable || !s.seekable) {
            startRun(s, 0);
            return;
        }
        // Their answers are not waited for
        run.search = null;
        run.nextSearch = null;
        prepareToPlay(run);
        run.paused = true;
        sendSeek(run, 0);
        resume(run);
    }

    /**
     * Shows the frame of a time, and then goes on as it was. If it is playing, it
     * starts a bit earlier: when the audio is switched on, it starts after the
     * frames that the decoder already read.
     */
    private void find(Run run, double wanted) {
        Session s = run.session;
        run.pendingSeek = Double.NaN;
        run.dragging = false;
        run.nextFrames = 0;
        run.wanted = wanted;
        run.heardThere = s.state == State.PLAYING;
        double delay = 0;
        if (s.state == State.PLAYING && hasAudio(s)) {
            if (run.hasFrames()) {
                delay = Math.min(MAX_AUDIO_DELAY, (s.options.getFrameThreads() - 1) * s.memory.frameTime);
                if (wanted <= delay) {
                    playFromBeginning(run);
                    return;
                }
            } else {
                // Before what will be heard is read
                endSilence(run);
            }
        }
        run.early = delay > 0;
        double to = wanted - delay;
        Supplier<FrameSeek> search = () -> run.hasFrames()
                ? new FrameSeek(to + s.startTime, s.startTime, s.memory)
                : FrameSeek.audio(to + s.startTime, s.startTime, s.memory);
        if (run.search == null) {
            startSearch(run, search.get());
        } else {
            // When the frames already asked were shown
            run.nextSearch = search;
        }
    }

    private void startSearch(Run run, FrameSeek search) {
        quiet(run);
        run.search = search;
        run.searchAt = System.currentTimeMillis();
        if (run.output != null) {
            run.output.searching(true);
        }
        double shown = run.shown;
        double about = run.about;
        // Not known anymore after its first seek, until it ends
        run.shown = Double.NaN;
        run.about = Double.NaN;
        // Of a seek, or a start, before it
        run.seekTarget = Double.NaN;
        // It is done if that is the frame wanted
        goOnSearching(run, search.begin(shown, about));
    }

    private void ask(Run run, List<String> commands) {
        for (String command : commands) {
            if (command.equals(FrameSeek.QUERY)) {
                run.askTime(run.search);
            }
        }
        // At once: MPlayer sleeps for a while when it finds no command
        run.send(String.join("\n", commands));
    }

    private void onSearchAnswer(Run run, double told) {
        List<String> commands = run.search.answer(told, run.printedTold, run.picturesTold);
        if (run.search.isDone() || !commands.isEmpty()) {
            goOnSearching(run, commands);
        }
        // Else more answers are to come
    }

    /**
     * @param commands
     *            the next ones of the search, none if it is done.
     */
    private void goOnSearching(Run run, List<String> commands) {
        Session s = run.session;
        FrameSeek search = run.search;
        if (run.nextSearch != null) {
            // Another time is wanted now
            run.search = null;
            searchNext(run);
        } else if (!search.isDone() && System.currentTimeMillis() - run.searchAt < SEARCH_TIMEOUT) {
            ask(run, commands);
        } else if (search.isLost() && s.rereads++ < 3) {
            // It can't seek in this file, or not back: read from its beginning again
            int frames = run.nextFrames;
            s.memory.unseekable = true;
            startRun(s, getWanted(s));
            if (s.run != null) {
                s.run.nextFrames = frames;
            }
        } else {
            run.search = null;
            double wanted = search.getGoal() - s.startTime;
            if (search.isDone() && run.hasFrames() && wanted < s.duration + 1 && isAfterVideo(s, wanted)) {
                // It was not known that the video ends before it
                leaveAtEnd(s);
                startRun(s, wanted);
                return;
            }
            onFound(run, search.getTime());
        }
    }

    /**
     * Searches what was asked during the last search, if something was.
     *
     * @return false if nothing was.
     */
    private boolean searchNext(Run run) {
        Session s = run.session;
        Supplier<FrameSeek> next = run.nextSearch;
        int frames = run.nextFrames;
        run.nextSearch = null;
        if (next != null) {
            startSearch(run, next.get());
        } else if (frames != 0) {
            run.nextFrames = 0;
            run.heardThere = false;
            startSearch(run, FrameSeek.frames(frames, s.startTime, s.memory));
        }
        return next != null || frames != 0;
    }

    private void onFound(Run run, double time) {
        Session s = run.session;
        s.endsPassed = 0;
        s.rereads = 0;
        s.lastFrameWanted = false;
        run.shown = time;
        run.about = time;
        run.tail.start(time);
        if (!Double.isNaN(time) && s.state != State.ENDED) {
            s.time = Math.max(0, time - s.startTime);
        }
        if (run.early && s.state != State.PLAYING) {
            // It was paused meanwhile: now the frame of the time asked, and the steps asked
            // from it
            int frames = run.nextFrames;
            find(run, run.wanted);
            run.nextFrames = frames;
            return;
        }
        run.early = false;
        if (searchNext(run)) {
            return;
        }
        if (run.output != null) {
            run.output.searching(false);
        }
        if (s.state == State.PLAYING) {
            if (run.heardThere) {
                resume(run);
            } else {
                // It was paused when that was asked: the audio from there would be lost
                playShown(run);
            }
        }
        tellStatus(s);
    }

    /**
     * Shows a key frame near a position while the user drags it.
     */
    private void drag(Run run, double to) {
        run.dragging = true;
        run.wanted = to;
        if (run.search != null) {
            // Its answers are not waited for
            run.search = null;
            run.nextSearch = null;
            run.nextFrames = 0;
        }
        quiet(run);
        if (System.currentTimeMillis() - run.lastSeekAt < SEEK_INTERVAL) {
            run.pendingSeek = to;
        } else {
            sendSeek(run, to);
        }
    }

    /**
     * Seeks to the key frame after a time, or to the time itself if there is just
     * audio.
     */
    private void sendSeek(Run run, double to) {
        // While paused, a seek shows the frame and pauses again
        run.send((run.paused ? "pausing_keep " : "") + "seek "
                + format(to > 0 || !run.hasFrames() ? to : FrameSeek.BEGINNING) + " 2");
        long now = System.currentTimeMillis();
        run.shown = Double.NaN;
        run.about = Double.NaN;
        run.tail.start(Double.NaN);
        run.lastTime = Double.NaN;
        run.jumpedFrom = Double.NaN;
        run.seekTarget = run.audioOff ? Double.NaN : to;
        run.seekAt = now;
        run.lastSeekAt = now;
        run.pendingSeek = Double.NaN;
        run.session.time = to;
        if (run.session.memory != null) {
            run.session.memory.moved();
        }
    }

    private void poll() {
        Session s = session;
        long now = System.currentTimeMillis();
        hideExposed();
        if (s != null && s.part != null && !s.part.complete()) {
            updateDuration(s, now);
        }
        if (s != null && now - s.unreadableAt >= UNREADABLE_INTERVAL) {
            // Also after the end: the last parts were read just before it
            s.unreadableAt = now;
            tellUnreadable(s);
        }
        if (s != null && !Double.isNaN(s.wantedStart)
                && (s.index.isComplete() || s.index.getTimeRead() > s.wantedStart)) {
            startRun(s, s.wantedStart);
        }
        if (s == null || s.run == null) {
            return;
        }
        Run run = s.run;
        if (run.getSilence(now) > WAITING_TIME && run.watchdog.isStuck(now)) {
            onStuck(run);
            return;
        }
        if (isWorkingInVain(run, now) && onNothingShown(s, run)) {
            return;
        }
        if (!run.playing) {
            return;
        }
        if (run.search != null) {
            if (!run.timeQueries.isEmpty()
                    && now - Math.max(run.searchAt, run.timeQueries.peekFirst().sentAt()) > lostQueryTime) {
                // Not answered: it stays where it is
                LOGGER.warn("MPlayer did not answer while a frame was searched");
                giveUpQueries(run);
                run.search = null;
                s.memory.moved();
                onFound(run, Double.NaN);
            } else if (now - run.searchAt > WAITING_TIME) {
                tellStatus(s, true);
            }
            return;
        }
        if (s.state == State.ENDED) {
            // Just its last frame is shown
            return;
        }
        if (!Double.isNaN(run.pendingSeek) && now - run.lastSeekAt >= SEEK_INTERVAL) {
            sendSeek(run, run.pendingSeek);
        } else if (run.dragging && now - run.lastSeekAt > dragTimeout) {
            // The end of the drag was not told
            find(run, run.wanted);
            return;
        }
        if (!run.timeQueries.isEmpty() && now - run.timeQueries.peekFirst().sentAt() > lostQueryTime) {
            // Not answered: asked again
            giveUpQueries(run);
        }
        if (run.timeQueries.isEmpty()) {
            run.askTime(null);
            run.send(FrameSeek.QUERY);
        } else if (now - run.timeQueries.peekFirst().sentAt() > WAITING_TIME) {
            tellStatus(s, true);
        }
    }

    /**
     * Their answers may still come, and must not be taken as those of the next ones.
     */
    private static void giveUpQueries(Run run) {
        run.timeQueries.clear();
        run.marks++;
        run.send("pausing_keep_force get_property " + MARK);
    }

    /**
     * MPlayer does not answer anymore: ends it. If it was playing, another one goes
     * on from there or from a bit later.
     */
    private void onStuck(Run run) {
        Session s = run.session;
        LOGGER.warn("MPlayer does not answer at {} s of {}, it is ended", s.time, s.name);
        String failure = getFailure(run, Messages.getString("MediaPlayer.NotAnswering"));
        run.kill();
        s.run = null;
        if (!(Math.abs(s.time - s.stuckAt) < SAME_PLACE)) {
            s.stuck = 0;
        }
        if (run.playing && s.stuck < STUCK_SKIPS.length && getReadError(s) == null) {
            s.stuckAt = s.time;
            // The frame wanted is not searched again if that is what does not end
            boolean exact = run.search != null && s.stuck == 0;
            startRun(s, s.time + STUCK_SKIPS[s.stuck++], exact);
        } else {
            tellFailed(s, failure);
        }
    }

    /**
     * The threads of the decoder write the beginning of a message and its text
     * apart, so what MPlayer tells may come after the beginning of one.
     */
    static String withoutPrefix(String line) {
        Matcher matcher = line.startsWith("[") ? PREFIXED.matcher(line) : null;
        return matcher != null && matcher.lookingAt() ? line.substring(matcher.end()) : line;
    }

    /**
     * @param line
     *            e.g. "PTS: 0.040000", or "PTS: undef".
     * @return the time of a picture, NaN if it is not known.
     */
    static double getPictureTime(String line) {
        try {
            return Double.parseDouble(line.substring(PICTURE.length()));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private void onLine(Run run, String text) {
        if (!run.isCurrent()) {
            return;
        }
        Session s = run.session;
        String line = withoutPrefix(text);
        if (s.options.mustRestart(line)) {
            LOGGER.debug("MPlayer: {} {}", s.url, line);
            startAgain(s, run);
        } else if (run.output != null && run.output.onLine(line)) {
            LOGGER.debug("MPlayer: {} {}", s.url, line);
            hideExposed();
        } else if (!run.playing && line.equals("Failed to open " + s.url + ".")) {
            // Then it forgets the query sent after the file
            onLoadFailed(run);
        } else if (line.startsWith("ANS_")) {
            onAnswer(run, line);
        } else if (line.startsWith("ID_")) {
            onIdentify(run, line);
        } else if (line.startsWith("Starting playback...")) {
            onStarted(run);
        } else if (line.startsWith(NO_PICTURES_AHEAD)) {
            run.tail.setAlone();
        } else if (line.startsWith("EOF code:")) {
            if (run.playing) {
                onEndOfFile(run);
            }
        } else if (line.startsWith("Video: no video")) {
            run.noVideo = true;
        } else if (line.startsWith("Audio: no sound")) {
            run.noAudio = true;
        } else if (!line.startsWith("Failed to get value of property") && !line.contains("LIRC")) {
            if (run.playing && (line.startsWith("Could not open/initialize audio device")
                    || line.startsWith("Cannot find codec for audio format"))) {
                // The audio was switched on, or to another track
                onAudioLost(run, line);
            }
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.contains("error") || lower.contains("failed") || lower.contains("cannot")
                    || lower.contains("could not") || lower.contains("not found") || lower.contains("unsupported")
                    || lower.contains("no stream")) {
                run.errors.add(line);
                if (run.errors.size() > 5) {
                    run.errors.removeFirst();
                }
            }
        }
        LOGGER.trace("MPlayer: {} {}", s.url, line);
    }

    private void onIdentify(Run run, String line) {
        Session s = run.session;
        int equals = line.indexOf('=');
        if (equals < 0) {
            return;
        }
        String key = line.substring(3, equals);
        String value = line.substring(equals + 1).trim();
        try {
            switch (key) {
                case "LENGTH":
                    double length = Double.parseDouble(value);
                    if (length > 0 && !s.durationFound && (s.part == null || s.part.complete())) {
                        s.duration = length;
                    }
                    break;
                case "START_TIME":
                    // MPlayer tells the times from it, e.g. in MPEG-TS, but seeks from 0
                    s.startTime = Math.max(0, Double.parseDouble(value));
                    break;
                case "VIDEO_ID":
                    if (s.videoId < 0) {
                        s.videoId = Integer.parseInt(value);
                    }
                    break;
                case "VIDEO_WIDTH":
                    s.width = Integer.parseInt(value);
                    break;
                case "VIDEO_HEIGHT":
                    s.height = Integer.parseInt(value);
                    break;
                case "VIDEO_FPS":
                    s.frameRate = Double.parseDouble(value);
                    break;
                case "VIDEO_CODEC":
                    s.videoCodec = value;
                    break;
                case "DEMUXER":
                    s.format = value;
                    break;
                case "SEEKABLE":
                    s.seekable = !value.equals("0");
                    break;
                case "AUDIO_ID":
                    int id = Integer.parseInt(value);
                    if (findTrack(s, id) < 0) {
                        s.tracks.add(new AudioTrack(id, null, null, null));
                    }
                    break;
                case "AUDIO_CODEC":
                    int current = findTrack(s,
                            s.trackId >= 0 ? s.trackId : s.tracks.isEmpty() ? -1 : s.tracks.get(0).id());
                    if (current >= 0) {
                        AudioTrack t = s.tracks.get(current);
                        s.tracks.set(current, new AudioTrack(t.id(), t.language(), t.title(), value));
                    }
                    break;
                case "EXIT":
                    run.exit = value;
                    break;
                default:
                    onStreamInfo(run, key, value);
            }
        } catch (NumberFormatException e) {
            // Not used
        }
    }

    /**
     * Information of a stream: ID_VID_n_ROTATE, ID_AID_n_LANG, ID_AID_n_NAME.
     */
    private void onStreamInfo(Run run, String key, String value) {
        Session s = run.session;
        String[] parts = key.split("_", 3);
        if (parts.length < 3) {
            return;
        }
        int id = Integer.parseInt(parts[1]);
        if (parts[0].equals("VID") && parts[2].equals("ROTATE") && (s.videoId < 0 || id == s.videoId)) {
            s.fileRotation = Math.floorMod(-(int) Math.round(Double.parseDouble(value)), 360);
            // It must be turned to be shown as recorded
            updateView();
        } else if (parts[0].equals("AID")) {
            int index = findTrack(s, id);
            if (index < 0) {
                s.tracks.add(new AudioTrack(id, null, null, null));
                index = s.tracks.size() - 1;
            }
            AudioTrack t = s.tracks.get(index);
            if (parts[2].equals("LANG")) {
                s.tracks.set(index, new AudioTrack(id, value, t.title(), t.codec()));
            } else if (parts[2].equals("NAME")) {
                s.tracks.set(index, new AudioTrack(id, t.language(), value, t.codec()));
            }
        }
    }

    private static int findTrack(Session s, int id) {
        for (int i = 0; i < s.tracks.size(); i++) {
            if (s.tracks.get(i).id() == id) {
                return i;
            }
        }
        return -1;
    }

    private void onStarted(Run run) {
        Session s = run.session;
        run.playing = true;
        run.playingAt = System.currentTimeMillis();
        run.watchdog = run.createWatchdog(stuckTime, Watchdog.WORK_LIMIT);
        if (run.output != null) {
            // Its window is now above the one with the last frame
            endLast(s);
        }
        if (s.trackId < 0 && !s.tracks.isEmpty()) {
            s.trackId = s.tracks.get(0).id();
        }
        s.audioLost = run.noAudio;
        if (run.hasFrames() && s.videoCodec == null) {
            // Its line was not taken: there is a video anyway
            s.videoCodec = "";
        }
        if (run.noAudio && !s.tracks.isEmpty()) {
            LOGGER.warn("The audio is not played: {}", getMessage(run.errors));
        }
        if (s.memory == null) {
            // With its index a raw stream is as an MP4 file
            s.memory = new FrameSeek.Memory(s.frameRate, s.options.getFrameThreads(), s.anyPacket && s.part == null);
            double end = s.part != null ? s.part.duration() : s.duration;
            if (end > 0) {
                s.memory.end = s.startTime + end;
            }
            limitEnd(s);
        }
        s.memory.restarted();
        if (isStartSought(run)) {
            s.memory.moved();
        }
        // The video may begin after the sound: then its first picture is waited for
        run.tail.start(run.start > 0 ? Double.NaN : s.startTime);
        if (s.options.isSlides()) {
            // Then it does not tell it
            run.tail.setAlone();
        }
        if (run.output != null) {
            run.output.started();
        }
        double to = !Double.isNaN(run.pendingSeek) ? run.pendingSeek : run.exact ? run.start : Double.NaN;
        if (!Double.isNaN(run.pendingSeek) && s.window != null && !s.noPictures
                && (run.output != null) == isAfterVideo(s, to)) {
            // Asked while it started: with the video, or without it
            startRun(s, to);
            return;
        }
        // It may have changed while it started: sent when it plays
        run.silent |= run.sentVolume != getVolumeValue();
        // Asked while it started
        int frames = run.hasFrames() ? run.nextFrames : 0;
        if (!Double.isNaN(to)) {
            find(run, to);
            run.nextFrames = frames;
        } else if (s.state != State.PLAYING) {
            if (!run.paused) {
                // Asked while it started
                s.stateChangedAt = System.currentTimeMillis();
                run.send(PAUSE);
                run.paused = true;
            }
            if (frames != 0) {
                searchNext(run);
            }
        } else if (run.paused) {
            // Asked to play while it started
            playShown(run);
        } else {
            sendSpeed(run);
            // The options may have changed meanwhile
            run.silent = false;
            run.send("pausing_keep_force volume " + format(getVolumeValue()) + " 1");
        }
        tellOpened(s);
        tellStatus(s);
    }

    /**
     * The video goes on without its audio.
     */
    private void onAudioLost(Run run, String message) {
        // It is switched on after each search
        if (!run.session.audioLost) {
            LOGGER.warn("The audio is not played: {}", message);
            run.session.audioLost = true;
            tellOpened(run.session);
        }
    }

    private void onAnswer(Run run, String line) {
        Session s = run.session;
        int equals = line.indexOf('=');
        if (equals < 0) {
            return;
        }
        String name = line.substring(4, equals);
        String value = line.substring(equals + 1).trim();
        run.watchdog.answered();
        if (name.equals("ERROR")) {
            if (!run.playing) {
                // To the query sent after the file: it could not be opened
                onLoadFailed(run);
            } else if (!run.timeQueries.isEmpty() && run.marks == 0) {
                FrameSeek search = run.timeQueries.pollFirst().search();
                if (search != null) {
                    if (search == run.search) {
                        onSearchAnswer(run, Double.NaN);
                    }
                } else if (++run.timeErrors >= MAX_TIME_ERRORS) {
                    // No file anymore
                    onEndOfFile(run);
                }
            }
            return;
        }
        try {
            switch (name) {
                case "filename":
                    // Answered after the first picture, or when none could be decoded
                    if (isNothingShown(run)) {
                        onNothingShown(s, run);
                    }
                    break;
                case "time_pos":
                    if (run.marks > 0) {
                        break;
                    }
                    TimeQuery query = run.timeQueries.pollFirst();
                    run.timeErrors = 0;
                    if (query != null && query.search() != null) {
                        // Else it was replaced by another one
                        if (query.search() == run.search) {
                            onSearchAnswer(run, Double.parseDouble(value));
                        }
                    } else if (run.search == null && (query == null || query.sentAt() >= run.seekAt)) {
                        // Else it is from before the last seek
                        onTime(run, Double.parseDouble(value));
                    }
                    break;
                case MARK:
                    run.marks = Math.max(0, run.marks - 1);
                    break;
                case "percent_pos":
                    if (Integer.parseInt(value) >= WHOLE_FILE && isNothingShown(run)) {
                        playWithoutPictures(s);
                    }
                    break;
                case "length":
                    double length = Double.parseDouble(value);
                    if (length > 0 && length != s.duration) {
                        s.duration = length;
                        tellOpened(s);
                    }
                    break;
                default:
            }
        } catch (NumberFormatException e) {
            // Not used
        }
    }

    private void onTime(Run run, double time) {
        Session s = run.session;
        if (!(time >= 0 && time < 1e9)) {
            // Not known, e.g. in raw streams without timestamps
            return;
        }
        if (!Double.isNaN(run.seekTarget)) {
            boolean nothing = time < 0.001 && run.seekTarget > 1;
            if (nothing && System.currentTimeMillis() - Math.max(run.seekAt, run.playingAt) < STALL_TIME) {
                // It may not be known yet
                tellStatus(s, true);
                return;
            }
            boolean afterDamage = run.seekTarget == run.start && run.start > s.endedAt;
            run.seekTarget = Double.NaN;
            if (nothing || afterDamage && time < s.startTime + s.endedAt + 0.001) {
                // There are no key frames after it, as in a file that was cut: MPlayer went
                // back to the last one, or waits. Ends at the last frame, not to play it again
                s.skips = SKIPS.length;
                find(run, s.time);
                return;
            }
            if (afterDamage) {
                // It goes on: from the same place if that part is played again
                s.skips = Math.max(0, s.skips - 1);
            }
        }
        if (isStuck(run, time)) {
            return;
        }
        run.about = time;
        s.time = Math.max(0, getTimePlayed(run, time) - s.startTime);
        tellStatus(s);
    }

    /**
     * @param time
     *            told by MPlayer: that of the picture, if there are pictures.
     * @return the time played, which is later if just the sound goes on.
     */
    private double getTimePlayed(Run run, double time) {
        Session s = run.session;
        if (!run.hasFrames()) {
            return time;
        }
        boolean playing = s.state == State.PLAYING && !run.paused && !run.audioOff && hasAudio(s);
        run.tail.told(time, playing, speed, System.currentTimeMillis());
        double played = run.tail.getTime();
        return s.duration > 0 ? Math.max(time, Math.min(played, s.startTime + s.duration)) : played;
    }

    /**
     * Notices a jump of the time after which it stands still, and gets it going
     * again.
     *
     * @return if the time told is not to be used.
     */
    private boolean isStuck(Run run, double time) {
        Session s = run.session;
        long now = System.currentTimeMillis();
        if (!run.hasFrames() || run.paused || s.state != State.PLAYING) {
            run.lastTime = Double.NaN;
            return false;
        }
        double last = run.lastTime;
        if (Double.isNaN(last) || time != last) {
            double passed = (now - run.lastTimeAt) / 1000.0 * speed;
            if (!Double.isNaN(last) && (time > last + passed + JUMP || time < last - JUMP)) {
                run.jumpedFrom = last;
            } else {
                run.jumpedFrom = Double.NaN;
                if (!Double.isNaN(last)) {
                    run.skippedFrom = Double.NaN;
                }
            }
            run.lastTime = time;
            run.lastTimeAt = now;
            return false;
        }
        // If it does not go on after skipping a pause, it was not one
        boolean skipped = !Double.isNaN(run.skippedFrom);
        double from = skipped ? run.skippedFrom : run.jumpedFrom;
        if (Double.isNaN(from) || now - run.lastTimeAt < stillTime || s.byRate) {
            return false;
        }
        boolean possible = !skipped && time > from && !(time > s.startTime + s.duration + 1);
        if (possible && time - from < (s.tracks.isEmpty() ? LONG_PAUSE : LONG_STILL_PICTURE)) {
            return false;
        }
        LOGGER.info("The time goes from {} s to {} s in {}", from - s.startTime, time - s.startTime, s.name);
        if (possible && s.tracks.isEmpty()) {
            // Nothing is lost if it goes on from there
            sendSeek(run, time - s.startTime);
            run.skippedFrom = from;
        } else {
            s.byRate = true;
            s.time = Math.max(0, from - s.startTime);
            startRun(s, s.time, false);
        }
        return true;
    }

    /**
     * MPlayer could not open the file.
     */
    private void onLoadFailed(Run run) {
        Session s = run.session;
        String details = getMessage(run.errors);
        // If it told its streams the file is not what failed, e.g. there is no audio
        // device. And that a part can't be read already tells why
        boolean known = s.videoId >= 0 || !s.tracks.isEmpty() || getUnreadable(s) != null;
        String failure = getFailure(run,
                known ? details : addDetails(Messages.getString("MediaPlayer.NotMedia"), details));
        run.kill();
        s.run = null;
        if (getReadError(s) == null && (s.window != null && removeIndex(s) || repair(s))) {
            startRun(s, s.time);
            return;
        }
        tellFailed(s, failure);
    }

    /**
     * @return why MPlayer could not play a file, or null if it is not known.
     */
    private static String getFailure(Run run) {
        return getFailure(run, getMessage(run.errors));
    }

    private static String getFailure(Run run, String other) {
        String readError = getReadError(run.session);
        if (readError != null) {
            return readError;
        }
        long memoryLimit = run.process.getMemoryLimitReached();
        if (memoryLimit > 0) {
            return MessageFormat.format(Messages.getString("MediaPlayer.MemoryLimit"), memoryLimit);
        }
        String unreadable = getUnreadable(run.session);
        if (unreadable == null) {
            return other;
        }
        // What MPlayer tells is about the zeros it got for them
        return other == null ? unreadable : unreadable + "\n" + other;
    }

    /**
     * Gives MPlayer the item with its header repaired, if it can be, instead of as
     * it is.
     */
    private boolean repair(Session s) {
        if (s.repaired) {
            return false;
        }
        s.repaired = true;
        long limit = System.nanoTime() + REPAIR_TIMEOUT * 1000000;
        HeaderRepair.RepairedSource repaired;
        // Withdrawn if another file is asked, also while a read does not return
        checked = s.url;
        try (SeekableInputStream in = MediaStreamServer.get().open(s.url)) {
            repaired = HeaderRepair.repair(s.source, in, () -> System.nanoTime() > limit || !isAsked(s));
        } catch (IOException e) {
            return false;
        } finally {
            checked = null;
        }
        if (repaired == null || s.window == null && repaired.isSoundHidden()) {
            // Nothing could be seen nor heard
            return false;
        }
        LOGGER.info("Header repaired to play {}{}", s.name, repaired.isSoundHidden() ? ", without its sound" : "");
        s.audioHidden = repaired.isSoundHidden();
        return replaceSource(s, repaired, MediaStreamServer.getExtension(s.item, s.name));
    }

    /**
     * @return if no other file was asked after one.
     */
    private boolean isAsked(Session s) {
        return isAsked(s.request);
    }

    private boolean isAsked(int request) {
        synchronized (tellLock) {
            return request == requests;
        }
    }

    /**
     * The file was played to its end, and MPlayer waits for another one.
     */
    private void onEndOfFile(Run run) {
        if (run.ended) {
            return;
        }
        run.ended = true;
        Session s = run.session;
        s.run = null;
        if ((s.noPictures || !s.shown)
                && System.currentTimeMillis() - run.playingAt > 1000 * Math.min(HEARD_TIME, s.duration / 2)) {
            s.heard = true;
        }
        if (run.hasFrames() && s.shown) {
            s.last = run;
        } else {
            run.quit();
        }
        if (s.part != null && !s.part.complete()) {
            // Just of the part of the stream that was found when it started
            startRun(s, Math.max(s.time, s.part.duration()));
            return;
        }
        if (isNothingShown(run) && getReadError(s) == null && onNothingShown(s, run)) {
            return;
        }
        if (run.search != null && run.hasFrames() && ++s.endsPassed <= MAX_ENDS_PASSED) {
            onEndPassed(s, run);
        } else if (run.output == null && s.window != null && !s.noPictures && s.time < run.start + 0.1
                && run.start < s.duration - EARLY_END) {
            // There is no audio there either: shows the end of the video
            s.cut = true;
            startRun(s, s.time);
        } else if (isPlayedToEnd(s, run) || !goOnAfterDamage(s, run)) {
            onEnded(s, run);
        }
    }

    /**
     * @return if just the sound was played after the last picture, up to the end of
     *         the file.
     */
    private boolean isPlayedToEnd(Session s, Run run) {
        return run.hasFrames() && s.duration > 0 && run.tail.isPlayedTo(s.startTime + s.duration, speed);
    }

    /**
     * MPlayer takes the first part of a file that it can't read for its end: tries
     * to play from a bit later. If the file was cut there, it ends again.
     *
     * @return false if it is taken as the end.
     */
    private boolean goOnAfterDamage(Session s, Run run) {
        if (run.hasFrames() && !Double.isNaN(run.tail.getPicture())) {
            // From the last picture, not to lose others
            s.time = Math.max(0, run.tail.getPicture() - s.startTime);
        }
        if (s.state != State.PLAYING || !(s.duration > 0) || s.time > s.duration - EARLY_END || !s.seekable
                || getReadError(s) != null || ++s.allSkips > MAX_SKIPS) {
            return false;
        }
        if (!(s.time < s.endedAt + PROGRESS)) {
            s.skips = 0;
        }
        s.endedAt = s.time;
        if (s.skips >= SKIPS.length) {
            return false;
        }
        double from = s.endedAt + SKIPS[s.skips++];
        if (from > s.duration - EARLY_END) {
            return false;
        }
        LOGGER.info("Ended at {} s of {} s, going on from {} s: {}", s.endedAt, s.duration, from, s.name);
        startRun(s, from, false);
        return true;
    }

    /**
     * MPlayer went on after the last frame of the video while it searched one:
     * starts again. Now it is known where the video ends.
     */
    private void onEndPassed(Session s, Run run) {
        int frames = run.nextFrames;
        run.search.ended();
        if (run.search.isLost() && s.rereads++ < 3) {
            // Now from its beginning, without seeks
            s.memory.unseekable = true;
            s.endsPassed = 0;
        }
        startRun(s, getWanted(s), s.endsPassed < MAX_ENDS_PASSED);
        if (s.run != null) {
            s.run.nextFrames = frames;
        }
    }

    /**
     * @return where to start again: the time of the frame that is searched, which
     *         for a step back is not the one told yet, else that of the one shown.
     */
    private static double getWanted(Session s) {
        if (s.state == State.ENDED || s.lastFrameWanted) {
            return getLastFrameTime(s);
        }
        double goal = Double.NaN;
        if (s.run != null && s.run.search != null && !s.run.early) {
            goal = s.run.search.getGoal() - s.startTime;
        }
        return Double.isFinite(goal) ? Math.max(0, goal) : s.time;
    }

    /**
     * @return a time at which the last frame of the video is shown. If it is still
     *         after it, as the audio may end later, the last one is found then.
     */
    private static double getLastFrameTime(Session s) {
        double end = s.duration > 0 ? s.duration : s.time;
        if (s.memory != null) {
            // That of the frame, if one was searched there
            double last = s.memory.end - s.startTime;
            end = last < end ? last : end - s.memory.frameTime / 2;
        }
        return Math.max(0, end);
    }

    /**
     * @return if a time is after the end of the video, as far as it is known, but
     *         before that of the audio: MPlayer can only go there without the video.
     */
    private static boolean isAfterVideo(Session s, double time) {
        if (s.memory == null || s.tracks.isEmpty() || s.cut || s.memory.unseekable) {
            return false;
        }
        double end = s.memory.end - s.startTime;
        // Unless the header told it, what ended there may be just a damaged part
        boolean sure = s.videoEnd < s.duration || time + s.startTime >= s.memory.nothingFrom;
        return sure && s.duration > end + 1 && time > end + 0.5;
    }

    private void onEnded(Session s, Run run) {
        String readError = getReadError(s);
        if (readError != null) {
            // Not the end of the file, but of what could be read
            tellFailed(s, readError);
            return;
        }
        if (!s.heard && (s.noPictures || run.hasFrames() && !s.shown && run.start < s.duration / 2)) {
            // It ended at once, as its sound can't be decoded either
            tellFailed(s, addDetails(Messages.getString("MediaPlayer.NothingDecoded"), getFailure(run)));
            return;
        }
        if (run.noVideo && run.noAudio) {
            tellFailed(s, getFailure(run));
            return;
        }
        if (loop && s.state == State.PLAYING) {
            s.time = 0;
            startRun(s, 0);
            return;
        }
        s.state = State.ENDED;
        if (s.duration > 0) {
            s.time = s.duration;
        }
        tellStatus(s);
    }

    private static String getUnreadable(Session s) {
        try {
            return MediaStreamServer.get().getUnreadable(s.url);
        } catch (IOException e) {
            return null;
        }
    }

    private static String getReadError(Session s) {
        try {
            return MediaStreamServer.get().getReadError(s.url);
        } catch (IOException e) {
            return null;
        }
    }

    private static long getWaitedTime(Session s) {
        try {
            return MediaStreamServer.get().getWaitedTime(s.url);
        } catch (IOException e) {
            return 0;
        }
    }

    private void onExit(Run run, int exitCode) {
        if (run.session.last == run) {
            // Its window was closed
            endLast(run.session);
        }
        if (!run.isCurrent()) {
            return;
        }
        Session s = run.session;
        run.closeOutput();
        s.run = null;
        if (run.process.isQuitting()) {
            return;
        }
        if (run.exit == null && exitCode != 0 && s.options.onCrash()) {
            LOGGER.warn("MPlayer ended with code {}", exitCode);
            startAgain(s, run);
            return;
        }
        if (run.output != null && run.output.crashed()) {
            LOGGER.warn("MPlayer ended with code {}, starting it again with another video output", exitCode);
            s.filterOutput = true;
            s.options.onOutputChanged();
            restart(s);
            return;
        }
        if (!run.playing) {
            // Ended before playing: an error of MPlayer
            tellFailed(s, getFailure(run));
            return;
        }
        if ("EOF".equals(run.exit) || (run.exit == null && exitCode == 0)) {
            onEnded(s, run);
        } else if ("QUIT".equals(run.exit)) {
            // Its window was closed
            if (s.state == State.PLAYING) {
                s.state = State.PAUSED;
            }
            tellStatus(s);
        } else if (s.restarts++ < 1 && run.process.getMemoryLimitReached() == 0) {
            LOGGER.warn("MPlayer ended with code {} while playing, starting it again", exitCode);
            restart(s);
        } else {
            tellFailed(s, getFailure(run));
        }
    }

    static String getMessage(Iterable<String> errors) {
        Set<String> lines = new LinkedHashSet<>();
        for (String error : errors) {
            if (error.startsWith(READ_END) || error.startsWith(NOT_OPENED)) {
                continue;
            }
            // e.g. "[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff633b22460]moov atom not found"
            lines.add(error.replaceAll("\\[([^\\]@]+) @ (0x)?[0-9a-fA-F]+\\] *", "[$1] ").trim());
        }
        return lines.isEmpty() ? null : String.join("\n", lines);
    }
}
