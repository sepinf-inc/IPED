package iped.viewers.mplayer;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItemReader;
import iped.io.IStreamSource;
import iped.properties.ExtraProperties;
import iped.viewers.api.MediaPlayer;

/**
 * Plays audio and video with MPlayer, an external process controlled in slave
 * mode, which draws the video in a window given by the caller. The file is read
 * through {@link MediaStreamServer}, without temporary files.
 * <p>
 * Everything is done in a thread of its own. Each time MPlayer is started for a
 * file is a run: it is started again, at the same time, to change what can't be
 * changed while it plays (rotation, blur), and when its window is replaced.
 * The address of the file is given to MPlayer through its input (it waits for
 * it in idle mode), not to be seen by other users in its command line.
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
     * Time to wait for MPlayer to start playing, in milliseconds.
     */
    private static final long START_TIMEOUT = 60000;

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
     * After a seek, time at 0 after which MPlayer is taken as stuck, in
     * milliseconds. Its seeks go to the next key frame: if it is after the end of
     * the audio, MPlayer waits for audio forever.
     */
    private static final long STALL_TIME = 700;

    /**
     * How far before the time asked to seek again, in seconds, when stuck.
     */
    private static final double[] STALL_STEPS = { 3, 10, 30 };

    /**
     * Number of queries of the time not answered while it plays after which it is
     * taken as ended, if MPlayer does not tell it.
     */
    private static final int MAX_TIME_ERRORS = 5;

    /**
     * Width of the frames, in pixels, before they are enlarged to be shown, to
     * blur them. The image viewer blurs images about as much.
     */
    private static final int BLUR_WIDTH = 64;

    /**
     * Volume of MPlayer at the end of its scale, in percent of the original one.
     */
    private static final int MAX_GAIN = 200;

    private static final int THREADS = Math.max(1, Math.min(16, Runtime.getRuntime().availableProcessors()));

    /**
     * The demuxers of FFmpeg (which also tell the right duration of MPEG-TS and
     * MPEG-PS files and seek in them), without the protocols they could use to
     * open other files and addresses.
     */
    static final List<String> DEMUXER_ARGS = List.of("-demuxer", "lavf", "-lavfdopts", "o=protocol_whitelist=none");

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
    long startTimeout = START_TIMEOUT;

    // Number of the last file asked to be opened or stopped: what is told about
    // others is not told anymore. Guarded by tellLock, which is also taken to
    // tell something, so that nothing is told about a file after another was asked.
    private final Object tellLock = new Object();
    private int requests;

    // Options, kept for the next files. Changed in the executor.
    private double speed = 1;
    private double volume = 1;
    private boolean loop;
    private int rotation;
    private boolean gray;
    private boolean blur;

    // The file opened, or null
    private Session session;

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
        final String url;
        final LongSupplier window;
        // Clockwise degrees told by the metadata of the item, or -1
        final int rotationHint;

        // What is known
        double duration = Double.NaN;
        // Of the first timestamps, subtracted from the times told by MPlayer
        double startTime;
        int width;
        int height;
        double frameRate;
        String format;
        String videoCodec;
        boolean seekable = true;
        int videoId = -1;
        // Clockwise degrees told by MPlayer, or -1
        int fileRotation = -1;
        final List<AudioTrack> tracks = new ArrayList<>();
        int trackId = -1;
        boolean trackChosen;

        // What is played
        State state;
        double time;
        // When it was last asked to play or pause, in milliseconds
        long stateChangedAt;
        int restarts;
        Run run;

        Session(int request, String url, LongSupplier window, int rotationHint) {
            this.request = request;
            this.url = url;
            this.window = window;
            this.rotationHint = rotationHint;
        }

        Info getInfo() {
            int track = -1;
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i).id() == trackId) {
                    track = i;
                }
            }
            return new Info(duration, width, height, frameRate, format, videoCodec, List.copyOf(tracks), track,
                    seekable);
        }

        int getRotation() {
            int file = fileRotation >= 0 ? fileRotation : Math.max(0, rotationHint);
            return Math.floorMod(file + 90 * rotation, 360);
        }
    }

    /**
     * MPlayer started for a session.
     */
    private final class Run implements Handler {
        final Session session;
        final double start;
        final boolean video;
        final int rotationUsed;
        final boolean blurUsed;
        final boolean grayUsed;
        // If the colors are removed now
        boolean grayShown;
        Instance process;
        final long startedAt = System.currentTimeMillis();

        // If it told that it started playing
        boolean playing;
        boolean ended;
        boolean timedOut;
        boolean noVideo;
        boolean noAudio;
        String exit;
        final Deque<String> errors = new ArrayDeque<>();

        // Times of the queries sent, in the order they were sent
        final Deque<Long> timeQueries = new ArrayDeque<>();
        final Deque<Long> pauseQueries = new ArrayDeque<>();
        int polls;
        int timeErrors;

        // The last seek, to tell if MPlayer is stuck after it
        double seekTarget = Double.NaN;
        long seekAt;
        int stallSteps;
        long lastSeekAt;
        // Asked while the user drags the position, sent later
        double pendingSeek = Double.NaN;

        Run(Session session, double start, boolean video) {
            this.session = session;
            this.start = start;
            this.video = video;
            this.rotationUsed = session.getRotation();
            this.blurUsed = blur;
            this.grayUsed = gray;
            this.grayShown = gray;
        }

        @Override
        public void line(String line) {
            later(() -> onLine(this, line));
        }

        @Override
        public void exited(int exitCode) {
            later(() -> onExit(this, exitCode));
        }

        boolean isCurrent() {
            return session == MPlayerClient.this.session && session.run == this;
        }

        void send(String command) {
            process.send(command);
        }
    }

    private void safely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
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
        tellStatus(s, s.run != null && !s.run.playing);
    }

    private void tellStatus(Session s, boolean waiting) {
        synchronized (tellLock) {
            if (s.request == requests) {
                listener.status(s.state, s.time, waiting);
            }
        }
    }

    private void tellFailed(Session s, String message) {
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

    @Override
    public void open(IStreamSource source, String name, double time, boolean play, LongSupplier window) {
        int request;
        synchronized (tellLock) {
            request = ++requests;
        }
        later(() -> {
            close(session);
            session = null;
            String url;
            try {
                String refused;
                try (InputStream in = source.getDirectInputStream()) {
                    refused = ManifestCheck.check(in);
                }
                if (refused != null) {
                    LOGGER.info("Not given to MPlayer: {}: {}", name, refused);
                    synchronized (tellLock) {
                        if (request == requests) {
                            listener.failed(refused);
                        }
                    }
                    return;
                }
                url = MediaStreamServer.get().publish(source, name);
            } catch (IOException e) {
                synchronized (tellLock) {
                    if (request == requests) {
                        listener.failed(e.toString());
                    }
                }
                return;
            }
            Session s = new Session(request, url, window, getRotationHint(source));
            s.state = play ? State.PLAYING : State.PAUSED;
            s.time = Math.max(0, time);
            session = s;
            startRun(s, s.time);
        });
    }

    /**
     * @return the clockwise rotation in degrees that the metadata of an item
     *         tells, or -1.
     */
    private static int getRotationHint(IStreamSource source) {
        if (source instanceof IItemReader && ((IItemReader) source).getMetadata() != null) {
            for (String key : new String[] { ExtraProperties.VIDEO_META_PREFIX + "rotation", "rotation" }) {
                String value = ((IItemReader) source).getMetadata().get(key);
                if (value != null) {
                    try {
                        return Math.floorMod(Integer.parseInt(value.trim()), 360);
                    } catch (NumberFormatException e) {
                        // Told by MPlayer
                    }
                }
            }
        }
        return -1;
    }

    @Override
    public void stop() {
        synchronized (tellLock) {
            requests++;
        }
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
                if (s.run.playing) {
                    s.run.send("pause");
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
                if (s.run != null && s.run.playing) {
                    s.run.send("pause");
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
            if (s.state == State.ENDED || s.run == null) {
                s.state = s.state == State.PLAYING ? State.PLAYING : State.PAUSED;
                s.time = to;
                if (exact) {
                    startRun(s, to);
                }
            } else if (!s.run.playing) {
                // Applied when it starts
                s.run.pendingSeek = to;
                s.time = to;
            } else if (!exact && System.currentTimeMillis() - s.run.lastSeekAt < SEEK_INTERVAL) {
                s.run.pendingSeek = to;
                s.time = to;
            } else {
                sendSeek(s.run, to);
            }
            tellStatus(s);
        });
    }

    @Override
    public void step() {
        later(() -> {
            Session s = session;
            if (s != null && s.run != null && s.run.playing && s.state != State.ENDED) {
                s.stateChangedAt = System.currentTimeMillis();
                s.run.send("frame_step");
                s.state = State.PAUSED;
                tellStatus(s);
            }
        });
    }

    @Override
    public void setSpeed(double value) {
        later(() -> {
            speed = Math.max(MIN_SPEED, Math.min(MAX_SPEED, value));
            Run run = getPlayingRun();
            if (run != null) {
                run.send("pausing_keep_force speed_set " + format(speed));
            }
        });
    }

    @Override
    public void setVolume(double value) {
        later(() -> {
            volume = Math.max(0, value);
            Run run = getPlayingRun();
            if (run != null) {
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
            Run run = getPlayingRun();
            if (run != null) {
                run.send("pausing_keep_force switch_audio " + s.trackId);
            }
            tellOpened(s);
        });
    }

    @Override
    public void setView(int quarterTurns, boolean grayValue, boolean blurValue) {
        later(() -> {
            rotation = Math.floorMod(quarterTurns, 4);
            gray = grayValue;
            blur = blurValue;
            Session s = session;
            if (s == null || s.run == null || !s.run.video) {
                return;
            }
            if (s.run.rotationUsed != s.getRotation() || s.run.blurUsed != blur) {
                restart(s);
            } else if (s.run.playing) {
                sendGray(s.run);
            }
            // Else applied when it starts playing
        });
    }

    /**
     * Shows the video with its colors or without them, as wanted, if it is not
     * already. The eq2 filter makes it; while paused, a frame more is shown to
     * apply it.
     */
    private void sendGray(Run run) {
        Session s = run.session;
        if (run.video && gray != run.grayShown) {
            String prefix = s.state == State.PLAYING ? "" : "pausing_keep ";
            run.send(prefix + "saturation " + (gray ? -100 : 0) + " 1");
            run.grayShown = gray;
        }
    }

    @Override
    public void close() {
        synchronized (tellLock) {
            requests++;
        }
        later(() -> {
            close(session);
            session = null;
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
        if (s.run != null) {
            s.run.process.quit();
            s.run = null;
        }
        try {
            MediaStreamServer.get().withdraw(s.url);
        } catch (IOException e) {
            // Not started
        }
    }

    /**
     * Starts MPlayer again at the time played, as it was.
     */
    private void restart(Session s) {
        if (s.run != null) {
            s.run.process.kill();
            s.run = null;
        }
        if (s.state != State.ENDED) {
            startRun(s, s.time);
        }
    }

    private void startRun(Session s, double start) {
        if (s.run != null) {
            s.run.process.kill();
            s.run = null;
        }
        long windowId = 0;
        if (s.window != null) {
            windowId = s.window.getAsLong();
            if (windowId == 0) {
                // Its window is not shown now: started again when it is
                s.state = s.state == State.PLAYING ? State.PAUSED : s.state;
                tellStatus(s);
                return;
            }
        }
        Run run = new Run(s, start, windowId != 0);
        s.run = run;
        if (start > 1) {
            run.seekTarget = start;
            run.seekAt = run.startedAt;
        }
        try {
            run.process = launcher.start(getArgs(s, run, windowId), run);
        } catch (IOException e) {
            LOGGER.warn("Error starting MPlayer", e);
            s.run = null;
            tellFailed(s, e.toString());
            return;
        }
        // Through its input, not to be in its command line
        run.send("loadfile " + s.url);
        // Answered after it starts playing, or with an error if it could not open the file
        run.send("get_property filename");
        tellStatus(s, true);
    }

    private List<String> getArgs(Session s, Run run, long windowId) {
        List<String> args = new ArrayList<>(List.of("-slave", "-idle", "-quiet", "-identify", "-msglevel",
                "global=6", "-noconsolecontrols", "-nomouseinput", "-noautosub", "-nosub", "-osdlevel", "0",
                "-nocache", "-lavdopts", "threads=" + THREADS, "-softvol", "-softvol-max", String.valueOf(MAX_GAIN),
                "-af", "scaletempo"));
        // Silent until paused, if it must be
        args.add("-volume");
        args.add(format(s.state == State.PLAYING ? getVolumeValue() : 0));
        args.addAll(DEMUXER_ARGS);
        if (speed != 1) {
            args.add("-speed");
            args.add(format(speed));
        }
        if (s.trackChosen) {
            args.add("-aid");
            args.add(String.valueOf(s.trackId));
        }
        if (windowId != 0) {
            args.add("-wid");
            args.add(String.valueOf(windowId));
            if (setup.isWindows()) {
                args.add("-vo");
                args.add("direct3d,gl,");
            }
            args.add("-vf");
            args.add(getVideoFilters(run.rotationUsed, run.grayUsed, run.blurUsed));
        } else {
            args.add("-novideo");
        }
        if (run.start > 0) {
            args.add("-ss");
            args.add(format(run.start));
        }
        args.addAll(setup.getExtraArgs());
        return args;
    }

    /**
     * @param rotation
     *            clockwise, in degrees.
     */
    static String getVideoFilters(int rotation, boolean gray, boolean blur) {
        StringBuilder filters = new StringBuilder();
        switch (Math.floorMod(rotation, 360)) {
            case 90:
                filters.append("rotate=1,");
                break;
            case 180:
                filters.append("flip,mirror,");
                break;
            case 270:
                filters.append("rotate=2,");
                break;
            default:
        }
        // Always there, so that the colors can be removed while it plays
        filters.append(gray ? "eq2=1:1:0:0" : "eq2");
        if (blur) {
            filters.append(",scale=").append(BLUR_WIDTH).append(":-2,boxblur=1:1");
        }
        return filters.toString();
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

    private void sendSeek(Run run, double to) {
        // While paused, a seek shows the frame and pauses again
        String prefix = run.session.state == State.PLAYING ? "" : "pausing_keep ";
        run.send(prefix + "seek " + format(to) + " 2");
        long now = System.currentTimeMillis();
        run.seekTarget = to;
        run.seekAt = now;
        run.lastSeekAt = now;
        run.stallSteps = 0;
        run.pendingSeek = Double.NaN;
        run.session.time = to;
    }

    private void poll() {
        Session s = session;
        if (s == null || s.run == null) {
            return;
        }
        Run run = s.run;
        long now = System.currentTimeMillis();
        if (!run.playing) {
            if (now - run.startedAt > startTimeout) {
                LOGGER.warn("MPlayer did not start playing in {} ms", startTimeout);
                run.timedOut = true;
                run.process.kill();
            }
            return;
        }
        if (!Double.isNaN(run.pendingSeek) && now - run.lastSeekAt >= SEEK_INTERVAL) {
            sendSeek(run, run.pendingSeek);
        }
        if (!run.timeQueries.isEmpty() && now - run.timeQueries.peekFirst() > LOST_QUERY_TIME) {
            // Not answered: asked again
            run.timeQueries.clear();
            run.pauseQueries.clear();
        }
        if (run.timeQueries.isEmpty()) {
            run.timeQueries.add(now);
            run.send("pausing_keep_force get_property time_pos");
            if (++run.polls % 10 == 0) {
                // In case its state is not the one thought
                run.pauseQueries.add(now);
                run.send("pausing_keep_force get_property pause");
            }
        } else if (now - run.timeQueries.peekFirst() > WAITING_TIME) {
            tellStatus(s, true);
        }
    }

    private void onLine(Run run, String line) {
        if (!run.isCurrent()) {
            return;
        }
        Session s = run.session;
        if (line.startsWith("ANS_")) {
            onAnswer(run, line);
        } else if (line.startsWith("ID_")) {
            onIdentify(run, line);
        } else if (line.startsWith("Starting playback...")) {
            onStarted(run);
        } else if (line.startsWith("EOF code:")) {
            if (run.playing) {
                onEndOfFile(run);
            }
        } else if (line.startsWith("Video: no video")) {
            run.noVideo = true;
        } else if (line.startsWith("Audio: no sound")) {
            run.noAudio = true;
        } else if (!line.startsWith("Failed to get value of property") && !line.contains("LIRC")) {
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.contains("error") || lower.contains("failed") || lower.contains("cannot")
                    || lower.contains("not found") || lower.contains("unsupported") || lower.contains("no stream")) {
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
                    if (length > 0) {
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
            if (run.video && !run.playing && s.getRotation() != run.rotationUsed) {
                // It must be turned to be shown as recorded
                restart(s);
            }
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
        if (s.trackId < 0 && !s.tracks.isEmpty()) {
            s.trackId = s.tracks.get(0).id();
        }
        // The filters may have changed while it started
        sendGray(run);
        if (s.state != State.PLAYING) {
            s.stateChangedAt = System.currentTimeMillis();
            run.send("pause");
        }
        // Started silent if paused, and the options may have changed meanwhile
        run.send("pausing_keep_force volume " + format(getVolumeValue()) + " 1");
        run.send("pausing_keep_force speed_set " + format(speed));
        if (!Double.isNaN(run.pendingSeek)) {
            sendSeek(run, run.pendingSeek);
        }
        tellOpened(s);
        tellStatus(s);
    }

    private void onAnswer(Run run, String line) {
        Session s = run.session;
        int equals = line.indexOf('=');
        if (equals < 0) {
            return;
        }
        String name = line.substring(4, equals);
        String value = line.substring(equals + 1).trim();
        if (name.equals("ERROR")) {
            if (!run.playing) {
                // To the query sent after the file: it could not be opened
                onLoadFailed(run);
            } else if (!run.timeQueries.isEmpty()) {
                run.timeQueries.pollFirst();
                if (++run.timeErrors >= MAX_TIME_ERRORS) {
                    // No file anymore
                    onEndOfFile(run);
                }
            }
            return;
        }
        try {
            switch (name) {
                case "time_pos":
                    Long sentAt = run.timeQueries.pollFirst();
                    run.timeErrors = 0;
                    if (sentAt != null && sentAt < run.seekAt) {
                        // From before the last seek
                        return;
                    }
                    onTime(run, Double.parseDouble(value));
                    break;
                case "pause":
                    Long pauseSentAt = run.pauseQueries.pollFirst();
                    if (pauseSentAt == null || pauseSentAt <= s.stateChangedAt) {
                        // From before the last play or pause asked
                        return;
                    }
                    boolean paused = value.equals("yes");
                    if (s.state != State.ENDED && paused != (s.state == State.PAUSED)) {
                        s.state = paused ? State.PAUSED : State.PLAYING;
                        tellStatus(s);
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
            if (time < 0.001 && run.seekTarget > 1) {
                if (System.currentTimeMillis() - run.seekAt > STALL_TIME) {
                    unstall(run);
                }
                // Not shown, as it may be stuck
                tellStatus(s, true);
                return;
            }
            run.seekTarget = Double.NaN;
        }
        s.time = Math.max(0, time - s.startTime);
        tellStatus(s);
    }

    /**
     * MPlayer seeks to the next key frame, and it is stuck if it is after the end
     * of the audio: seeks to an earlier time.
     */
    private void unstall(Run run) {
        double original = run.seekTarget;
        int steps = run.stallSteps;
        double target = steps < STALL_STEPS.length ? Math.max(0, original - STALL_STEPS[steps]) : 0;
        LOGGER.debug("MPlayer stuck after a seek to {}, seeking to {}", original, target);
        sendSeek(run, target);
        if (target > 1) {
            // Still checked, going further back from the time first asked
            run.seekTarget = original;
            run.stallSteps = steps + 1;
        } else {
            run.seekTarget = Double.NaN;
        }
    }

    /**
     * MPlayer could not open the file.
     */
    private void onLoadFailed(Run run) {
        Session s = run.session;
        run.process.kill();
        s.run = null;
        String readError = getReadError(s);
        tellFailed(s, readError != null ? readError : getMessage(run.errors));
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
        run.process.quit();
        s.run = null;
        onEnded(s, run);
    }

    private void onEnded(Session s, Run run) {
        String readError = getReadError(s);
        if (readError != null) {
            // Not the end of the file, but of what could be read
            tellFailed(s, readError);
            return;
        }
        if (run.noVideo && run.noAudio) {
            tellFailed(s, getMessage(run.errors));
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

    private static String getReadError(Session s) {
        try {
            return MediaStreamServer.get().getReadError(s.url);
        } catch (IOException e) {
            return null;
        }
    }

    private void onExit(Run run, int exitCode) {
        if (!run.isCurrent()) {
            return;
        }
        Session s = run.session;
        s.run = null;
        if (run.timedOut) {
            tellFailed(s, "MPlayer did not start playing in " + startTimeout / 1000.0 + " s");
            return;
        }
        if (run.process.isQuitting()) {
            return;
        }
        if (!run.playing) {
            // Ended before playing: an error of MPlayer
            String readError = getReadError(s);
            tellFailed(s, readError != null ? readError : getMessage(run.errors));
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
        } else if (s.restarts++ < 1) {
            LOGGER.warn("MPlayer ended with code {} while playing, starting it again", exitCode);
            startRun(s, s.time);
        } else {
            tellFailed(s, getMessage(run.errors));
        }
    }

    static String getMessage(Iterable<String> errors) {
        Set<String> lines = new LinkedHashSet<>();
        for (String error : errors) {
            // e.g. "[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff633b22460]moov atom not found"
            lines.add(error.replaceAll("\\[([^\\]@]+) @ (0x)?[0-9a-fA-F]+\\] *", "[$1] ").trim());
        }
        return lines.isEmpty() ? null : String.join("\n", lines);
    }
}
