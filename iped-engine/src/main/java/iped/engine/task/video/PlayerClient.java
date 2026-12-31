package iped.engine.task.video;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.configuration.IConfigurationDirectory;
import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.utils.ChildProcessArgs;
import iped.viewers.api.MediaPlayer;

/**
 * Plays audio and video with the FFmpeg libraries in a {@link PlayerServer}
 * helper process, which reads the files through this client, so they need no
 * temporary file.
 * <p>
 * The process is started when it is first needed, and ended after some time
 * without being used. If it crashes, or does not close a file in time, another
 * one is started for the next file.
 */
public final class PlayerClient implements MediaPlayer {

    private static final Logger logger = LoggerFactory.getLogger(PlayerClient.class);

    private static final int START_TIMEOUT = 60000;

    /**
     * Time to close a file, in milliseconds, after which the process is killed.
     */
    private static final int CLOSE_TIMEOUT = 5000;

    /**
     * Time to open a file, in milliseconds, after which the process is killed: some
     * damaged files make the libraries loop forever. It is less if nothing is read
     * meanwhile. The time spent reading the file here, which may be slow, does not
     * count. Not final, for tests.
     */
    static int openTimeout = 60000;
    static int idleOpenTimeout = 15000;

    private static final int IDLE_MINUTES = 10;

    /**
     * Most bytes the process may ask at once.
     */
    private static final int MAX_READ = 1 << 20;

    /**
     * Size of the parts read again after an error, those that can't be read being
     * taken as zeros.
     */
    private static final int DAMAGED_UNIT = 4096;

    /**
     * Reads in a row that give no bytes, from a stream with a problem, taken as an
     * error.
     */
    private static final int MAX_EMPTY_READS = 1000;

    /**
     * Time reading again the parts of a request, after which the rest of it is taken
     * as zeros, and requests in a row that reach it after which the file is taken as
     * unreadable: in damaged compressed data each attempt opens and decompresses it
     * from its start.
     */
    private static final long MAX_RETRY_NANOS = 2000000000L;
    private static final int MAX_SLOW_FAILURES = 5;

    private static final int MAX_PICTURE_SIZE = 1 << 14;

    /**
     * Time after which a seek that was not done, in milliseconds, does not hold the
     * next ones.
     */
    private static final int SEEK_TIMEOUT = 1000;

    /**
     * Kills the processes that do not answer, which may block the other threads.
     */
    private static final ScheduledThreadPoolExecutor watchdog = newExecutor("PlayerWatchdog");

    private final Listener listener;

    // The commands are sent by this thread, in the order they are asked. It has all
    // the state below that is not guarded by something else
    private final ScheduledThreadPoolExecutor commands;
    private Helper helper;
    private ScheduledFuture<?> idleTimer;
    private double speed = 1;
    private double volume = 1;
    private boolean loop;
    private int viewWidth = 1920;
    private int viewHeight = 1080;
    private int viewRotation;
    private boolean viewGray;
    private boolean viewBlur;

    // The listener is called with this lock held, only about the current file
    private final Object callbacks = new Object();
    private Media current;
    private int lastMedia;

    /**
     * @param listener
     *            told what happens.
     */
    public PlayerClient(Listener listener) {
        this.listener = listener;
        commands = newExecutor("PlayerCommands");
    }

    private static ScheduledThreadPoolExecutor newExecutor(String threadName) {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, r -> {
            Thread thread = new Thread(r, threadName);
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        return executor;
    }

    /**
     * @return false if there are no FFmpeg libraries for this platform.
     */
    public static boolean isAvailable() {
        return FFmpegLibs.isInstalled();
    }

    private void execute(IOTask task) {
        try {
            commands.execute(() -> {
                try {
                    task.run();
                } catch (IOException e) {
                    // Writing to a process that ended: its reader tells it
                    logger.debug("Player command failed: {}", e.toString());
                } catch (RuntimeException e) {
                    logger.warn("Player command failed", e);
                }
            });
        } catch (RejectedExecutionException e) {
            // closed
        }
    }

    private interface IOTask {
        void run() throws IOException;
    }

    /**
     * Does something with the process, if it has the file opened.
     *
     * @param before
     *            done if the file is still to be opened.
     */
    private void executeOpen(MediaTask task, MediaTask before) {
        Media media;
        int number;
        synchronized (callbacks) {
            media = current;
            number = media == null ? 0 : ++media.asked;
        }
        if (media != null) {
            execute(() -> {
                media.command = number;
                if (media.helper != null) {
                    if (media.helper == helper) {
                        task.run(media);
                    }
                } else {
                    before.run(media);
                }
            });
        }
    }

    private interface MediaTask {
        void run(Media media) throws IOException;
    }

    // MediaPlayer

    @Override
    public void prepare() {
        execute(() -> {
            try {
                startHelper();
            } catch (IOException e) {
                // Told when a file is opened
                logger.warn(e.getMessage());
            }
        });
    }

    @Override
    public void open(IStreamSource source, String name, double time, boolean play) {
        replace(new Media(source, name, time, play));
    }

    @Override
    public void stop() {
        replace(null);
    }

    private void replace(Media next) {
        Media old;
        synchronized (callbacks) {
            old = current;
            current = next;
            if (next != null) {
                next.id = ++lastMedia;
            }
        }
        if (old != null) {
            old.close();
            // Not only by the thread of the commands, which may be waiting for a process
            // that does not answer
            Helper h = old.helper;
            if (h != null) {
                h.watchClosing(old);
            }
            execute(() -> closeInHelper(old));
        }
        if (next != null) {
            next.start();
        }
    }

    @Override
    public void play() {
        setPlaying(true);
    }

    @Override
    public void pause() {
        setPlaying(false);
    }

    private void setPlaying(boolean play) {
        executeOpen(media -> {
            media.play = play;
            send(media, play ? PlayerServer.CMD_PLAY : PlayerServer.CMD_PAUSE, out -> {
                // Nothing else
            });
        }, media -> media.play = play);
    }

    @Override
    public void seek(double time, boolean exact) {
        executeOpen(media -> {
            media.time = time;
            seek(media, time, exact);
        }, media -> media.time = time);
    }

    /**
     * While the user drags the position, each seek waits for the one before it to
     * show its frame, and only the last one asked is done.
     */
    private void seek(Media media, double time, boolean exact) throws IOException {
        if (!exact && media.seeking && System.nanoTime() - media.seekStart < SEEK_TIMEOUT * 1000000L) {
            media.nextSeek = time;
            return;
        }
        media.nextSeek = Double.NaN;
        media.seeking = true;
        media.seekStart = System.nanoTime();
        int id = ++media.lastSeek;
        send(media, PlayerServer.CMD_SEEK, out -> {
            out.writeInt(id);
            out.writeDouble(time);
            out.writeBoolean(exact);
        });
    }

    private void seekDone(Media media, int id) throws IOException {
        if (media.seeking && id == media.lastSeek) {
            media.seeking = false;
            if (!Double.isNaN(media.nextSeek) && helper != null) {
                seek(media, media.nextSeek, false);
            }
        }
    }

    @Override
    public void step(boolean forward) {
        executeOpen(media -> {
            media.play = false;
            send(media, PlayerServer.CMD_STEP, out -> out.writeBoolean(forward));
        }, media -> media.play = false);
    }

    @Override
    public void setSpeed(double speed) {
        execute(() -> {
            this.speed = speed;
            if (helper != null) {
                sendSpeed();
            }
        });
    }

    @Override
    public void setVolume(double volume) {
        execute(() -> {
            this.volume = volume;
            if (helper != null) {
                sendVolume();
            }
        });
    }

    @Override
    public void setLoop(boolean loop) {
        execute(() -> {
            this.loop = loop;
            if (helper != null) {
                sendLoop();
            }
        });
    }

    @Override
    public void setAudioTrack(int track) {
        executeOpen(media -> {
            media.track = track;
            media.trackSent = true;
            sendTrack(media);
        }, media -> media.track = track);
    }

    private void sendTrack(Media media) throws IOException {
        send(media, PlayerServer.CMD_TRACK, out -> out.writeInt(media.track));
    }

    private void send(Media media, byte command, Helper.Writer writer) throws IOException {
        helper.send(command, out -> {
            out.writeInt(media.id);
            out.writeInt(media.command);
            writer.write(out);
        });
    }

    @Override
    public void setView(int width, int height, int rotation, boolean gray, boolean blur) {
        execute(() -> {
            viewWidth = width;
            viewHeight = height;
            viewRotation = rotation;
            viewGray = gray;
            viewBlur = blur;
            if (helper != null) {
                sendView();
            }
        });
    }

    private void sendSpeed() throws IOException {
        helper.send(PlayerServer.CMD_SPEED, out -> out.writeDouble(speed));
    }

    private void sendVolume() throws IOException {
        helper.send(PlayerServer.CMD_VOLUME, out -> out.writeDouble(volume));
    }

    private void sendLoop() throws IOException {
        helper.send(PlayerServer.CMD_LOOP, out -> out.writeBoolean(loop));
    }

    private void sendView() throws IOException {
        helper.send(PlayerServer.CMD_VIEW, out -> {
            out.writeInt(viewWidth);
            out.writeInt(viewHeight);
            out.writeInt(viewRotation);
            out.writeBoolean(viewGray);
            out.writeBoolean(viewBlur);
        });
    }

    @Override
    public void close() {
        stop();
        execute(() -> {
            endHelper();
            commands.shutdown();
        });
    }

    /**
     * @return the helper process, or null if there is none, for tests.
     */
    Process getProcess() {
        try {
            return commands.submit(() -> helper == null ? null : helper.process).get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Ends the process as if it did not close another file, for tests.
     */
    void abandonProcess() {
        execute(() -> {
            helper.abandoned = true;
            helper.process.destroyForcibly();
        });
    }

    // Of the thread of the commands

    private void startHelper() throws IOException {
        if (helper != null && !helper.ended && helper.process.isAlive()) {
            return;
        }
        endHelper();
        helper = Helper.start(this);
        sendSpeed();
        sendVolume();
        sendLoop();
        sendView();
        startIdleTimer();
    }

    private void endHelper() {
        if (helper != null) {
            helper.process.destroyForcibly();
            helper = null;
        }
    }

    private void startIdleTimer() {
        if (idleTimer != null) {
            idleTimer.cancel(false);
        }
        idleTimer = commands.schedule(() -> {
            synchronized (callbacks) {
                if (current != null) {
                    return;
                }
            }
            endHelper();
        }, IDLE_MINUTES, TimeUnit.MINUTES);
    }

    /**
     * Opens a file whose stream is open, with what was asked meanwhile.
     */
    private void openInHelper(Media media) throws IOException {
        if (media.closed) {
            return;
        }
        try {
            startHelper();
        } catch (IOException e) {
            fail(media, e.getMessage());
            return;
        }
        media.helper = helper;
        long now = System.nanoTime();
        media.progress = now;
        media.readingNanos = 0;
        // Before the command, which may block if the process does not answer
        checkOpening(media, helper, now);
        send(media, PlayerServer.CMD_OPEN, out -> {
            FFmpegServer.writeString(out, media.name);
            out.writeLong(media.size);
            out.writeDouble(media.time);
            out.writeBoolean(media.play);
            out.writeInt(media.lastSeek);
        });
    }

    private static void checkOpening(Media media, Helper helper, long start) {
        watchdog.schedule(() -> {
            if (media.opened || media.closed || media.helper != helper || !helper.process.isAlive()) {
                return;
            }
            long now = System.nanoTime();
            long readingSince = media.readingSince;
            boolean reading = readingSince != 0;
            // Time spent by the process, not waiting for this one to read
            long spent = now - start - media.readingNanos - (reading ? now - readingSince : 0);
            if ((!reading && now - media.progress > idleOpenTimeout * 1000000L) || spent > openTimeout * 1000000L) {
                logger.warn("The player did not open {} in time, its process is killed", media.name);
                helper.process.destroyForcibly();
            } else {
                checkOpening(media, helper, start);
            }
        }, Math.max(1, idleOpenTimeout / 3), TimeUnit.MILLISECONDS);
    }

    /**
     * Opens a file again, in another process, where it was.
     */
    private void reopen(Media media) throws IOException {
        if (media.helper != null && media.helper != helper) {
            return;
        }
        if (!media.seeking && !Double.isNaN(media.shownTime)) {
            // Else where it was going to
            media.time = media.shownTime;
        }
        media.opened = false;
        media.seeking = false;
        media.nextSeek = Double.NaN;
        media.trackSent = false;
        media.helper = null;
        openInHelper(media);
    }

    private void closeInHelper(Media media) throws IOException {
        Helper h = media.helper;
        if (h == null || h != helper || h.ended) {
            return;
        }
        startIdleTimer();
        h.watchClosing(media);
        h.send(PlayerServer.CMD_CLOSE, out -> out.writeInt(media.id));
    }

    private void fail(Media media, String message) {
        logger.info("{} not played: {}", media.name, message);
        // Not waited for anymore
        media.opened = true;
        synchronized (callbacks) {
            if (media == current) {
                listener.failed(message);
            }
        }
    }

    /**
     * A file being played, whose stream is opened, read and closed by a thread of
     * its own, as it may be slow.
     */
    private final class Media implements Runnable {
        // Part of the file asked by the process
        private record Request(int id, long position, int length) {
        }

        private static final Request END = new Request(0, 0, 0);

        final IStreamSource source;
        final String name;
        int id;
        volatile boolean closed;
        // Set when the process is told to open it
        volatile Helper helper;
        // If the process opened it, or it failed, so that the time to open it is not
        // watched anymore, and when the process last asked for something
        volatile boolean opened;
        volatile long progress;
        // When the read being done started, or 0, and the time spent reading
        volatile long readingSince;
        volatile long readingNanos;
        // Where it is, NaN if not known yet
        volatile double shownTime = Double.NaN;
        // If the process asked for its data
        volatile boolean answered;
        private final BlockingQueue<Request> requests = new LinkedBlockingQueue<>();
        // Of the thread that reads it
        private SeekableInputStream in;
        private long size;
        // Requests in a row whose parts took too long to be read again
        private int slowFailures;

        // Number of the last command asked, and if it was opened again in another
        // process, because the first one ended. Guarded by the callbacks lock
        int asked;
        boolean reopened;

        // Of the thread of the commands. The first one is the number of the last one
        // taken by it
        int command;
        double time;
        boolean play;
        int lastSeek;
        boolean seeking;
        long seekStart;
        double nextSeek = Double.NaN;
        // The audio track chosen, or -1, and if it was already asked for in the process
        // that has it open
        int track = -1;
        boolean trackSent;

        // Of the thread that reads the messages
        int doneSeek;

        Media(IStreamSource source, String name, double time, boolean play) {
            this.source = source;
            this.name = name == null ? "" : name;
            this.time = time;
            this.play = play;
        }

        void start() {
            Thread thread = new Thread(this, "PlayerStream-" + id);
            thread.setDaemon(true);
            thread.start();
        }

        void close() {
            closed = true;
            requests.add(END);
        }

        void request(int requestId, long position, int length) {
            requests.add(new Request(requestId, position, length));
        }

        // Never interrupted: that could close a channel of the evidence used by others
        @Override
        public void run() {
            try {
                in = source.getDirectInputStream();
                size = in.size();
                if (size <= 0) {
                    throw new IOException("Empty file");
                }
                execute(() -> openInHelper(this));
                byte[] buffer = new byte[0];
                while (true) {
                    Request request = requests.take();
                    if (closed || request == END) {
                        return;
                    }
                    if (buffer.length < request.length()) {
                        buffer = new byte[request.length()];
                    }
                    long begin = System.nanoTime();
                    readingSince = begin;
                    int n = read(request, buffer);
                    progress = System.nanoTime();
                    readingSince = 0;
                    readingNanos += progress - begin;
                    Helper h = helper;
                    try {
                        if (h != null) {
                            h.sendData(request.id(), buffer, n);
                        }
                    } catch (IOException e) {
                        // The process ended: its reader tells it
                        logger.debug("Data not sent to the player: {}", e.toString());
                    }
                }
            } catch (InterruptedException e) {
                // Never interrupted
            } catch (Throwable e) {
                // Also the errors, e.g. out of memory: else nothing would be told
                logger.warn("Error reading {} to play it", name, e);
                if (!closed) {
                    fail(this, e.getMessage() == null ? e.toString() : e.getMessage());
                }
            } finally {
                closeStream();
            }
        }

        private void reopenStream() throws IOException {
            closeStream();
            try {
                in = source.getDirectInputStream();
            } catch (IOException | RuntimeException e) {
                throw new IOException("The file can't be read anymore: " + e, e);
            }
        }

        private void closeStream() {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException | RuntimeException e) {
                    logger.debug("Error closing {}: {}", name, e.toString());
                }
                in = null;
            }
        }

        /**
         * If the file can't be read, it is read again in small parts, with the stream
         * opened again. Those that still can't be read are given as zeros, as damaged
         * sectors usually are, so that what comes after them can be played.
         *
         * @return the number of bytes read, less than asked only at the end of the
         *         file.
         * @throws IOException
         *             if the file can't be opened again.
         */
        private int read(Request request, byte[] buffer) throws IOException {
            try {
                return readFully(request.position(), buffer, 0, request.length());
            } catch (IOException | RuntimeException e) {
                logger.info("Error reading {} at {} to play it, trying again: {}", name, request.position(),
                        e.toString());
                reopenStream();
            }
            int total = 0;
            int zeros = 0;
            long begin = System.nanoTime();
            boolean slow = false;
            while (total < request.length() && !closed) {
                long position = request.position() + total;
                slow = zeros > 0 && System.nanoTime() - begin > MAX_RETRY_NANOS;
                int length = slow ? request.length() - total : Math.min(DAMAGED_UNIT, request.length() - total);
                int n;
                try {
                    if (slow) {
                        throw new IOException("Too slow");
                    }
                    n = readFully(position, buffer, total, length);
                } catch (IOException | RuntimeException e) {
                    reopenStream();
                    n = (int) Math.max(0, Math.min(length, size - position));
                    Arrays.fill(buffer, total, total + n, (byte) 0);
                    zeros += n;
                }
                total += n;
                if (n < length) {
                    break;
                }
            }
            if (zeros > 0) {
                logger.warn("Error reading {} at {} to play it: {} bytes taken as zeros", name, request.position(),
                        zeros);
            }
            slowFailures = slow ? slowFailures + 1 : 0;
            if (slowFailures >= MAX_SLOW_FAILURES) {
                throw new IOException("The file can't be read from " + request.position() + " on");
            }
            return total;
        }

        /**
         * @return the number of bytes read, less than asked only at the end of the
         *         file.
         */
        private int readFully(long position, byte[] buffer, int offset, int length) throws IOException {
            if (in == null) {
                in = source.getDirectInputStream();
            }
            if (in.position() != position) {
                in.seek(position);
            }
            int total = 0;
            int empty = 0;
            while (total < length && !closed) {
                int n = in.read(buffer, offset + total, length - total);
                if (n < 0) {
                    break;
                }
                if (n > 0) {
                    empty = 0;
                } else if (++empty >= MAX_EMPTY_READS) {
                    throw new IOException("Nothing was read at " + (position + total));
                }
                total += n;
            }
            return total;
        }
    }

    /**
     * The process, whose messages are read by a thread of its own.
     */
    private static final class Helper {

        private static final int MAX_POOL = 3;
        private static final int MAX_TELL_ATTEMPTS = 120;

        final PlayerClient client;
        final Process process;
        private final DataInputStream in;
        private final DataOutputStream out;
        // Images that the listener does not use anymore
        private final ArrayDeque<BufferedImage> pool = new ArrayDeque<>();
        private final byte[] pixels = new byte[PlayerServer.PIXELS_CHUNK];
        // What kills the process if it does not close a file, by the numbers of them
        final Map<Integer, ScheduledFuture<?>> closing = new ConcurrentHashMap<>();
        // If it was killed because of a file that is not the current one
        volatile boolean abandoned;
        // If it does not answer anymore, even if the process still seems alive
        volatile boolean ended;

        private interface Writer {
            void write(DataOutputStream out) throws IOException;
        }

        private Helper(PlayerClient client, Process process) {
            this.client = client;
            this.process = process;
            in = new DataInputStream(new BufferedInputStream(process.getInputStream(), 1 << 16));
            out = new DataOutputStream(new BufferedOutputStream(process.getOutputStream(), 1 << 16));
        }

        static Helper start(PlayerClient client) throws IOException {
            long begin = System.nanoTime();
            // Just the jars of the classes it uses: it starts faster
            ProcessBuilder builder = FFmpegProcess.getBuilder(PlayerServer.class, PlayerServer.class,
                    ChildProcessArgs.class, IConfigurationDirectory.class, MediaPlayer.class, Logger.class);
            String device = System.getProperty(PlayerAudioDevice.DEVICE_PROPERTY);
            if (device != null) {
                builder.command().add(1, ChildProcessArgs.systemPropertyArg(PlayerAudioDevice.DEVICE_PROPERTY, device));
            }
            logger.debug("Starting player: {}", builder.command());
            Helper helper = new Helper(client, builder.start());
            FFmpegProcess.readStdErr(helper.process, "PlayerStdErr", line -> logger.debug("Player: {}", line));
            ScheduledFuture<?> timeout = watchdog.schedule(helper.process::destroyForcibly, START_TIMEOUT,
                    TimeUnit.MILLISECONDS);
            boolean ok = false;
            try {
                if (helper.in.readInt() != PlayerServer.MAGIC || helper.in.readInt() != PlayerServer.PROTOCOL_VERSION) {
                    throw new IOException("unexpected answer");
                }
                byte status = helper.in.readByte();
                String text = FFmpegServer.readString(helper.in);
                if (status != PlayerServer.READY) {
                    throw new IOException(text);
                }
                logger.info("Player started in {} ms, FFmpeg {}", (System.nanoTime() - begin) / 1000000, text);
                ok = true;
            } catch (IOException e) {
                throw new IOException("The player could not be started: " + e.getMessage(), e);
            } finally {
                timeout.cancel(false);
                if (!ok) {
                    helper.process.destroyForcibly();
                }
            }
            Thread thread = new Thread(helper::read, "PlayerMessages");
            thread.setDaemon(true);
            thread.start();
            return helper;
        }

        void send(byte command, Writer writer) throws IOException {
            synchronized (out) {
                out.writeByte(command);
                writer.write(out);
                out.flush();
            }
        }

        void sendData(int requestId, byte[] data, int length) throws IOException {
            send(PlayerServer.CMD_DATA, output -> {
                output.writeInt(requestId);
                output.writeInt(length);
                if (length > 0) {
                    output.write(data, 0, length);
                }
            });
        }

        /**
         * Kills the process if it does not close a file in time.
         */
        void watchClosing(Media media) {
            closing.computeIfAbsent(media.id, id -> watchdog.schedule(() -> {
                if (!ended) {
                    logger.warn("The player did not close {} in time, its process is killed", media.name);
                    abandoned = true;
                    process.destroyForcibly();
                }
            }, CLOSE_TIMEOUT, TimeUnit.MILLISECONDS));
        }

        private String getExitCode() {
            try {
                if (process.waitFor(1, TimeUnit.SECONDS)) {
                    return "0x" + Integer.toHexString(process.exitValue());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "unknown";
        }

        private void read() {
            Throwable error = null;
            try {
                while (true) {
                    int message = in.read();
                    if (message < 0) {
                        break;
                    }
                    read(message);
                }
            } catch (Throwable e) {
                // Also the errors, e.g. out of memory: else the process would seem fine.
                // Nothing is allocated before it is marked as ended
                error = e;
            }
            ended = true;
            if (error instanceof Error) {
                process.destroyForcibly();
            }
            for (int i = 0; i < MAX_TELL_ATTEMPTS; i++) {
                try {
                    tellEnd(error);
                    return;
                } catch (OutOfMemoryError e) {
                    // There may be memory again later
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e1) {
                        return;
                    }
                }
            }
        }

        /**
         * Tells that the process ended, if it had the current file.
         */
        private void tellEnd(Throwable error) {
            // A file still being closed may be what ended it
            boolean others = !closing.isEmpty();
            closing.values().forEach(kill -> kill.cancel(false));
            String exitCode = getExitCode();
            process.destroyForcibly();
            logger.debug("Player ended, exit code {}: {}", exitCode, String.valueOf(error));
            synchronized (client.callbacks) {
                Media media = client.current;
                if (media != null && media.helper == this) {
                    logger.warn("The player ended with {}, exit code {}", media.name, exitCode);
                    if (abandoned || (!media.reopened && (others || !media.answered))) {
                        media.reopened = true;
                        client.execute(() -> client.reopen(media));
                    } else {
                        media.close();
                        client.listener.failed("The player stopped unexpectedly");
                    }
                }
            }
        }

        private void read(int message) throws IOException {
            int id = in.readInt();
            switch (message) {
                case PlayerServer.READ: {
                    int requestId = in.readInt();
                    long position = in.readLong();
                    int length = in.readInt();
                    if (position < 0 || length < 0 || length > MAX_READ) {
                        throw new IOException("Unexpected read of " + length + " bytes at " + position);
                    }
                    Media media;
                    synchronized (client.callbacks) {
                        media = client.current;
                    }
                    if (media != null && media.id == id) {
                        media.answered = true;
                        media.progress = System.nanoTime();
                        media.request(requestId, position, length);
                    }
                    break;
                }
                case PlayerServer.INFO: {
                    Info info = PlayerServer.readInfo(in);
                    call(id, media -> {
                        media.opened = true;
                        client.listener.opened(info);
                        client.execute(() -> {
                            // Chosen in another process, which ended
                            if (media.helper == this && media.track >= 0 && media.track != info.audioTrack()
                                    && media.track < info.audioTracks().size() && !media.trackSent) {
                                media.trackSent = true;
                                client.sendTrack(media);
                            }
                        });
                    });
                    break;
                }
                case PlayerServer.FRAME:
                    readFrame(id);
                    break;
                case PlayerServer.STATUS: {
                    int command = in.readInt();
                    State state = State.values()[in.readByte()];
                    double time = in.readDouble();
                    boolean waiting = in.readBoolean();
                    int seekId = in.readInt();
                    call(id, media -> {
                        if (seekId != media.doneSeek) {
                            media.doneSeek = seekId;
                            client.execute(() -> client.seekDone(media, seekId));
                        }
                        media.shownTime = time;
                        // Else it is from before what was asked: another one comes
                        if (command == media.asked) {
                            client.listener.status(state, time, waiting);
                        }
                    });
                    break;
                }
                case PlayerServer.FAILED: {
                    String text = FFmpegServer.readString(in);
                    call(id, media -> {
                        // It is not being opened anymore
                        media.opened = true;
                        logger.info("{} not played: {}", media.name, text);
                        client.listener.failed(text);
                    });
                    break;
                }
                case PlayerServer.CLOSED: {
                    ScheduledFuture<?> kill = closing.remove(id);
                    if (kill != null) {
                        kill.cancel(false);
                    }
                    break;
                }
                default:
                    throw new IOException("Unexpected message " + message);
            }
        }

        private interface Call {
            void call(Media media);
        }

        /**
         * Calls the listener if the file is still the current one.
         */
        private void call(int id, Call call) {
            synchronized (client.callbacks) {
                Media media = client.current;
                if (media != null && media.id == id) {
                    try {
                        call.call(media);
                    } catch (RuntimeException | Error e) {
                        // Of the listener: the process is fine
                        logger.warn("Error telling what the player did", e);
                    }
                }
            }
        }

        private void readFrame(int id) throws IOException {
            double time = in.readDouble();
            int width = in.readInt();
            int height = in.readInt();
            if (width <= 0 || height <= 0 || width > MAX_PICTURE_SIZE || height > MAX_PICTURE_SIZE) {
                throw new IOException("Unexpected frame of " + width + "x" + height);
            }
            BufferedImage image = null;
            BufferedImage pooled;
            while (image == null && (pooled = pool.pollFirst()) != null) {
                // Those of another size are not used anymore
                image = pooled.getWidth() == width && pooled.getHeight() == height ? pooled : null;
            }
            if (image == null) {
                image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            }
            int[] data = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            for (int from = 0; from < data.length;) {
                int length = Math.min(pixels.length, (data.length - from) * 4);
                in.readFully(pixels, 0, length);
                ByteBuffer.wrap(pixels, 0, length).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(data, from,
                        length / 4);
                from += length / 4;
            }
            BufferedImage read = image;
            BufferedImage[] unused = { read };
            call(id, media -> unused[0] = client.listener.frame(read, time));
            if (unused[0] != null && pool.size() < MAX_POOL) {
                pool.addFirst(unused[0]);
            }
        }
    }
}
