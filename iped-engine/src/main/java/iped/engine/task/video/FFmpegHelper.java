package iped.engine.task.video;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client of an {@link FFmpegServer} helper process, and the pool of them. Each
 * helper does one video, or audio, at a time, so the processing workers take one
 * each: there are never more helpers than workers making thumbs or converting
 * audio at the same time.
 * <p>
 * A helper that crashes, or does not answer in the time its own deadlines
 * allow, is killed and replaced by a new one for the next video.
 */
final class FFmpegHelper {

    private static final Logger logger = LoggerFactory.getLogger(FFmpegHelper.class);

    /**
     * Time a helper has to answer after its own deadline, before it is killed: the
     * libraries check the deadline between reads, and decoding one frame of a huge
     * video can take seconds.
     */
    private static final int GRACE = 15000;

    /**
     * Seconds that the end of a helper that was killed is waited for.
     */
    private static final int MAX_KILLING = 10;

    /**
     * Videos after which a helper is replaced, in case it leaks memory.
     */
    private static final int MAX_REQUESTS = 1000;

    /**
     * Most bytes a helper may ask at once for a video that is not a file.
     */
    private static final int MAX_READ = 1 << 20;

    /**
     * Failures to start a helper in a row, while there is none, and time since the
     * first of them, after which no other one is started for some minutes: several
     * workers may fail at once because of something that does not last, e.g. the
     * computer is short of memory. The times are not final, for tests.
     */
    private static final int MAX_START_FAILURES = 3;
    static long maxStartFailuresNanos = 60000000000L;
    static long disabledNanos = 300000000000L;

    /**
     * Time after a failure without starting another helper, if there are others to
     * wait for.
     */
    private static final long START_AGAIN_NANOS = 10000000000L;

    /**
     * Attempts to start the first helper, and time between them, in milliseconds. On
     * Windows, other programs (e.g. an antivirus) may block its files for a while.
     */
    private static final int CHECK_ATTEMPTS = FFmpegLibs.IS_WINDOWS ? 5 : 1;
    private static final int CHECK_INTERVAL = 2000;

    private static final int CPUS = Runtime.getRuntime().availableProcessors();

    private static final Object lock = new Object();
    private static final Deque<FFmpegHelper> idle = new ArrayDeque<>();
    private static final Set<FFmpegHelper> all = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger busy = new AtomicInteger();
    private static final AtomicInteger ids = new AtomicInteger();
    private static int startFailures;
    private static long firstStartFailure;
    private static long lastStartFailure;
    // If no helper is started, until when
    private static boolean disabled;
    private static long disabledUntil;
    // Helpers being started, which count in the maximum
    private static int starting;
    // Threads waiting for a helper, and most of them for each one
    private static int waiting;
    private static final int MAX_WAITING = 4;

    /**
     * Most helpers at the same time; the other workers wait for one. More would not
     * be faster: each one decodes with several threads when few are busy, and many
     * would compete for the processors with the other tasks (measured with 48
     * workers on 48 logical processors: 12 helpers took 71 s, 48 took 90 s and 60%
     * more CPU time, and 6 GB more memory).
     */
    private static volatile int maxHelpers = Integer.getInteger("iped.ffmpeg.maxHelpers", Math.max(2, CPUS / 4));
    private static boolean shutdownHookAdded;
    private static volatile int startTimeout = 300000;
    private static volatile boolean verbose;
    private static volatile String version;

    private static final AtomicLong started = new AtomicLong();
    private static final AtomicLong crashed = new AtomicLong();
    private static final AtomicLong killed = new AtomicLong();

    private static final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "FFmpegHelperWatchdog");
        t.setDaemon(true);
        return t;
    });

    /**
     * State of a helper killed by the watchdog, which is never used again.
     */
    private static final Object KILLED = new Object();

    private final int id;
    private final Process process;
    private final DataInputStream in;
    private final DataOutputStream out;
    private int requests;
    // The token of the exchange running, null between exchanges, or KILLED
    private final AtomicReference<Object> exchange = new AtomicReference<>();
    // The video open, if it is not a file: the helper reads it through here
    private FFmpegLibs.Reader reader;
    private byte[] readBuffer = new byte[0];
    // Why a part of it could not be read, or null
    private IOException readError;
    // If the last video was not opened because the time given for it ended
    private boolean openTimeout;

    /**
     * Thrown when a helper did not answer in time and was killed.
     */
    static class HelperTimeoutException extends IOException {
        private static final long serialVersionUID = 1L;

        HelperTimeoutException(String message) {
            super(message);
        }
    }

    /**
     * Thrown when a helper ended while working, e.g. crashed in the libraries.
     */
    static class HelperCrashException extends IOException {
        private static final long serialVersionUID = 1L;

        HelperCrashException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Thrown when what a helper answers is not of the protocol: it crashed, as the
     * JVM then writes a message to the standard output, whatever its options are.
     */
    private static class UnexpectedAnswerException extends IOException {
        private static final long serialVersionUID = 1L;

        UnexpectedAnswerException(String message) {
            super(message);
        }
    }

    /**
     * Receives the frames extracted, in order.
     */
    interface FrameConsumer {
        void frame(BufferedImage image) throws IOException;
    }

    interface IOCallable<T> {
        T call() throws IOException;
    }

    private FFmpegHelper(int id, Process process) {
        this.id = id;
        this.process = process;
        this.in = new DataInputStream(new BufferedInputStream(process.getInputStream(), 1 << 16));
        this.out = new DataOutputStream(new BufferedOutputStream(process.getOutputStream(), 1 << 12));
    }

    /**
     * @param startTimeout
     *            time a new helper has to start, in milliseconds.
     */
    static void configure(int startTimeout, boolean verbose) {
        FFmpegHelper.startTimeout = startTimeout;
        FFmpegHelper.verbose = verbose;
    }

    /**
     * Starts a helper, if none is running, to check that they work. If it fails, it
     * is tried again, as what depends on them is not done at all without them.
     *
     * @return the version of the FFmpeg libraries.
     */
    static String checkAvailable() throws IOException {
        for (int attempt = 1;; attempt++) {
            try {
                FFmpegHelper helper = acquire();
                release(helper, true);
                return version;
            } catch (IOException e) {
                if (attempt >= CHECK_ATTEMPTS || !mayStartLater(e)) {
                    throw e;
                }
            }
            try {
                Thread.sleep(CHECK_INTERVAL);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting to start an FFmpeg helper", e);
            }
        }
    }

    /**
     * @return if a helper that could not be started may be in some seconds.
     */
    private static boolean mayStartLater(IOException failure) {
        synchronized (lock) {
            return !disabled && !(failure.getCause() instanceof HelperTimeoutException) && FFmpegLibs.isInstalled();
        }
    }

    /**
     * @return an idle helper, or a new one.
     */
    static FFmpegHelper acquire() throws IOException {
        return acquire(0);
    }

    /**
     * @param patience
     *            how long to wait for a helper in use before starting another one, in
     *            milliseconds: for short tasks, as starting it takes seconds. Another
     *            one is started anyway if too many are waiting.
     * @return an idle helper, or a new one. If it can't be started, one of the others
     *         when it is released.
     */
    static FFmpegHelper acquire(int patience) throws IOException {
        long start = System.nanoTime();
        while (true) {
            FFmpegHelper helper = takeIdle(patience, start);
            if (helper != null) {
                return helper;
            }
            // A helper takes about a second to start, other workers need not wait
            try {
                helper = start();
                busy.incrementAndGet();
                return helper;
            } catch (IOException e) {
                logger.warn(e.getMessage());
                synchronized (lock) {
                    // Those being started, by other workers, may fail too
                    if (startFailed(busy.get() > 0 || !idle.isEmpty()) || all.isEmpty()) {
                        throw e;
                    }
                }
            } finally {
                // Whatever happened, the place reserved is given back
                synchronized (lock) {
                    starting--;
                    if (helper != null) {
                        startFailures = 0;
                        disabled = false;
                    }
                    lock.notifyAll();
                }
            }
        }
    }

    /**
     * Waits for an idle helper.
     *
     * @return null if another one must be started, whose place is reserved.
     */
    private static FFmpegHelper takeIdle(int patience, long start) throws IOException {
        synchronized (lock) {
            if (!shutdownHookAdded) {
                Runtime.getRuntime().addShutdownHook(new Thread(FFmpegHelper::shutdown, "FFmpegHelperShutdown"));
                shutdownHookAdded = true;
            }
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    // The processing is aborted
                    throw new IOException("Interrupted, no FFmpeg helper is needed");
                }
                FFmpegHelper helper;
                while ((helper = idle.pollLast()) != null) {
                    if (helper.process.isAlive()) {
                        busy.incrementAndGet();
                        return helper;
                    }
                    helper.destroy();
                }
                long now = System.nanoTime();
                if (disabled && now - disabledUntil < 0) {
                    throw new IOException("FFmpeg helper processes could not be started, see the errors above");
                }
                long wait = 0;
                if (startFailures > 0 && !all.isEmpty() && now - lastStartFailure < START_AGAIN_NANOS) {
                    // Another one would fail too: one in use, or later
                    wait = (START_AGAIN_NANOS - (now - lastStartFailure)) / 1000000 + 1;
                } else if (all.size() + starting < maxHelpers) {
                    wait = patience - (now - start) / 1000000;
                    if (wait <= 0 || waiting >= MAX_WAITING * (all.size() + starting)) {
                        if (disabled) {
                            // Just this one is tried
                            disabledUntil = now + disabledNanos;
                        }
                        starting++;
                        return null;
                    }
                }
                // As many as allowed (0 waits until one is released), or one may be soon
                waiting++;
                try {
                    lock.wait(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted waiting for an FFmpeg helper", e);
                } finally {
                    waiting--;
                }
            }
        }
    }

    /**
     * Called with the lock held.
     *
     * @param anyWorks
     *            if there is another helper that could be started.
     * @return if no other one is going to be started for some time.
     */
    private static boolean startFailed(boolean anyWorks) {
        long now = System.nanoTime();
        lastStartFailure = now;
        if (startFailures++ == 0) {
            firstStartFailure = now;
        }
        if (anyWorks) {
            // What fails may not last
            firstStartFailure = now;
            return false;
        }
        if (disabled) {
            return true;
        }
        if (startFailures >= MAX_START_FAILURES && now - firstStartFailure > maxStartFailuresNanos) {
            disabled = true;
            disabledUntil = now + disabledNanos;
            logger.error("FFmpeg helper process failed to start {} times in a row: no video thumbs are made nor "
                    + "audio converted in the next {} minutes.", startFailures, disabledNanos / 60000000000L);
        }
        return disabled;
    }

    /**
     * Gives back a helper taken by {@link #acquire()}.
     *
     * @param reusable
     *            false if it may be in an unknown state, e.g. after an error.
     */
    static void release(FFmpegHelper helper, boolean reusable) {
        if (helper == null) {
            return;
        }
        busy.decrementAndGet();
        synchronized (lock) {
            if (reusable && helper.requests < MAX_REQUESTS && !helper.isKilled()
                    && helper.process.isAlive()) {
                idle.addLast(helper);
                lock.notifyAll();
                return;
            }
        }
        helper.destroy();
    }

    /**
     * Ends all the helpers. Others can be started after it.
     */
    static void shutdown() {
        synchronized (lock) {
            idle.clear();
        }
        for (FFmpegHelper helper : all) {
            helper.destroy();
        }
    }

    static String getVersion() {
        return version;
    }

    static long getStartedCount() {
        return started.get();
    }

    static long getCrashedCount() {
        return crashed.get();
    }

    static long getKilledCount() {
        return killed.get();
    }

    private static FFmpegHelper start() throws IOException {
        int id = ids.incrementAndGet();
        ProcessBuilder builder = FFmpegProcess.getBuilder(FFmpegServer.class);
        if (verbose) {
            logger.info("Starting FFmpeg helper {}: {}", id, builder.command());
        }
        Process process = builder.start();
        FFmpegHelper helper = new FFmpegHelper(id, process);
        all.add(helper);
        boolean ok = false;
        try {
            helper.logStdErr();
            String failure = helper.withDeadline(startTimeout, () -> {
                if (helper.in.readInt() != FFmpegServer.MAGIC) {
                    throw new IOException("Not an FFmpeg helper");
                }
                int protocol = helper.in.readInt();
                if (protocol != FFmpegServer.PROTOCOL_VERSION) {
                    throw new IOException("FFmpeg helper with protocol " + protocol);
                }
                byte status = helper.in.readByte();
                String text = FFmpegServer.readString(helper.in);
                if (status != FFmpegServer.READY) {
                    return text;
                }
                version = text;
                return null;
            });
            if (failure != null) {
                throw new IOException(failure);
            }
            started.incrementAndGet();
            ok = true;
            return helper;

        } catch (IOException e) {
            throw new IOException("FFmpeg helper " + id + " failed to start: " + e.getMessage(), e);

        } finally {
            if (!ok) {
                helper.destroy();
            }
        }
    }

    private void logStdErr() {
        FFmpegProcess.readStdErr(process, "FFmpegHelperStdErr-" + id, line -> {
            if (verbose) {
                logger.info("FFmpeg helper {}: {}", id, line);
            } else {
                logger.debug("FFmpeg helper {}: {}", id, line);
            }
        });
    }

    /**
     * Runs an exchange with the helper, which is killed if it is not finished in
     * time. The watchdog and the end of the exchange race for the token of the
     * exchange: a watchdog that fires late, when cancelling it can no longer stop
     * it, cannot kill the helper during a later exchange, and a helper killed is
     * never used again.
     */
    <T> T withDeadline(long timeout, IOCallable<T> call) throws IOException {
        Object token = new Object();
        if (!exchange.compareAndSet(null, token)) {
            if (isKilled()) {
                throw new HelperTimeoutException("FFmpeg helper " + id + " was killed after a timeout");
            }
            throw new IllegalStateException("FFmpeg helper " + id + " is in use");
        }
        ScheduledFuture<?> kill = watchdog.schedule(() -> killIfRunning(token), timeout, TimeUnit.MILLISECONDS);
        try {
            return call.call();

        } catch (IOException e) {
            if (isKilled()) {
                // On Windows the file it was writing can't be deleted before
                hasEnded(MAX_KILLING);
                throw new HelperTimeoutException("FFmpeg helper " + id + " killed after " + timeout + " ms");
            }
            if (e instanceof EOFException || e instanceof UnexpectedAnswerException || hasEnded(1)) {
                throw new HelperCrashException("FFmpeg helper " + id + " ended unexpectedly" + getExitCode(), e);
            }
            throw e;

        } finally {
            kill.cancel(false);
            // Ended, unless the watchdog was first
            exchange.compareAndSet(token, null);
        }
    }

    /**
     * Kills the process if the exchange of the token is still running. Called by
     * the watchdog, and by tests.
     *
     * @return true if it was killed.
     */
    boolean killIfRunning(Object token) {
        if (token != null && token != KILLED && exchange.compareAndSet(token, KILLED)) {
            process.destroyForcibly();
            return true;
        }
        return false;
    }

    /**
     * @return the token of the exchange running, for tests.
     */
    Object currentExchange() {
        return exchange.get();
    }

    /**
     * @return true if the watchdog killed the helper.
     */
    boolean isKilled() {
        return exchange.get() == KILLED;
    }

    /**
     * Counts the helpers killed or crashed while working on a video or audio.
     */
    private static IOException count(IOException e) {
        if (e instanceof HelperTimeoutException) {
            killed.incrementAndGet();
        } else if (e instanceof HelperCrashException) {
            crashed.incrementAndGet();
        }
        return e;
    }

    /**
     * @param seconds
     *            to wait for it: writing to a process fails just before it is told as
     *            ended, and one that is killed takes some time to free its memory.
     * @return if the process ended.
     */
    private boolean hasEnded(int seconds) {
        try {
            return process.waitFor(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return !process.isAlive();
        }
    }

    private String getExitCode() {
        try {
            if (process.waitFor(1, TimeUnit.SECONDS)) {
                return ", exit code " + process.exitValue();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "";
    }

    /**
     * Opens a video in the helper. Must be followed by {@link #extract} or
     * {@link #close} if it was opened.
     *
     * @param timeout
     *            in milliseconds.
     * @return its information, or null if it could not be opened.
     */
    FFmpegVideo.Info open(File file, int timeout) throws IOException {
        requests++;
        readError = null;
        try {
            return withDeadline(timeout + GRACE, () -> {
                out.writeByte(FFmpegServer.CMD_OPEN);
                FFmpegServer.writeString(out, file.getAbsolutePath());
                out.writeInt(timeout);
                out.writeBoolean(verbose);
                out.flush();
                return readInfo();
            });
        } catch (IOException e) {
            throw count(e);
        }
    }

    /**
     * Opens a video that is not a file in the helper, which reads it through this
     * client, without a temporary file, until it is closed. Must be followed by
     * {@link #extract} or {@link #close} if it was opened.
     *
     * @param name
     *            of the video, which helps detecting its format.
     * @param timeout
     *            in milliseconds.
     * @return its information, or null if it could not be opened.
     */
    FFmpegVideo.Info open(FFmpegLibs.Reader reader, String name, int timeout) throws IOException {
        requests++;
        this.reader = reader;
        readError = null;
        boolean opened = false;
        try {
            FFmpegVideo.Info info = withDeadline(timeout + GRACE, () -> {
                out.writeByte(FFmpegServer.CMD_OPEN_STREAM);
                FFmpegServer.writeString(out, name);
                out.writeLong(reader.size());
                out.writeInt(timeout);
                out.writeBoolean(verbose);
                out.flush();
                return readInfo();
            });
            opened = info != null;
            return info;

        } catch (IOException e) {
            throw count(e);

        } finally {
            if (!opened) {
                this.reader = null;
            }
        }
    }

    /**
     * @return if the last video was not opened because it took too long.
     */
    boolean isOpenTimeout() {
        return openTimeout;
    }

    private FFmpegVideo.Info readInfo() throws IOException {
        byte status = readAnswer();
        openTimeout = false;
        if (status == FFmpegServer.NOT_OPENED) {
            openTimeout = in.readBoolean();
            return null;
        }
        if (status != FFmpegServer.OPENED) {
            throw new UnexpectedAnswerException("Unexpected answer " + status);
        }
        return FFmpegVideo.Info.read(in);
    }

    /**
     * @return the next answer of the helper, after serving the reads it asks for
     *         the video open, if it is not a file.
     */
    private byte readAnswer() throws IOException {
        while (true) {
            byte answer = in.readByte();
            if (answer != FFmpegServer.READ) {
                return answer;
            }
            long position = in.readLong();
            int length = in.readInt();
            int n = -1;
            if (reader != null && length > 0 && length <= MAX_READ) {
                if (readBuffer.length < length) {
                    readBuffer = new byte[length];
                }
                n = read(position, length);
            }
            out.writeInt(n);
            if (n > 0) {
                out.write(readBuffer, 0, n);
            }
            out.flush();
        }
    }

    /**
     * Reads a part of the video or audio for the helper into {@link #readBuffer}.
     *
     * @return the number of bytes read, or -1 at the end or if it can't be read: for
     *         the helper it ends there, what comes before is still used.
     */
    private int read(long position, int length) {
        try {
            return reader.read(position, readBuffer, length);
        } catch (IOException e) {
            // It may not last: e.g. the process that reads a disk image ended, and is
            // started again by the next read
            logger.debug("Error reading for FFmpeg helper {}, trying again: {}", id, e.toString());
        }
        try {
            return reader.read(position, readBuffer, length);
        } catch (IOException e) {
            readError = e;
            return -1;
        }
    }

    /**
     * @return why a part of the last video or audio, if it is not a file, could not
     *         be read, or null.
     */
    IOException getReadError() {
        return readError;
    }

    /**
     * Closes the video opened, without extracting frames.
     */
    void close() throws IOException {
        try {
            withDeadline(GRACE, () -> {
                out.writeByte(FFmpegServer.CMD_CLOSE);
                out.flush();
                if (readAnswer() != FFmpegServer.CLOSED) {
                    throw new UnexpectedAnswerException("Unexpected answer");
                }
                return null;
            });
        } catch (IOException e) {
            throw count(e);
        } finally {
            reader = null;
        }
    }

    /**
     * Extracts frames of the video opened, and closes it.
     *
     * @param width
     *            of the frames, already rotated as the video asks for.
     * @param height
     *            of the frames, already rotated as the video asks for.
     * @param timeout
     *            in milliseconds, for reading the time range of the video and again
     *            for extracting the frames.
     */
    FFmpegVideo.ExtractResult extract(int numThumbs, int width, int height, int timeout, FrameConsumer consumer)
            throws IOException {
        // Few videos at the same time: their decoding is split among the
        // processors (at the end of the processing, typically)
        int threads = Math.max(1, Math.min(16, CPUS / Math.max(1, busy.get())));
        try {
            return extractInHelper(numThumbs, width, height, timeout, threads, consumer);
        } catch (IOException e) {
            throw count(e);
        } finally {
            reader = null;
        }
    }

    private FFmpegVideo.ExtractResult extractInHelper(int numThumbs, int width, int height, int timeout, int threads,
            FrameConsumer consumer) throws IOException {
        return withDeadline(2L * timeout + GRACE, () -> {
            out.writeByte(FFmpegServer.CMD_EXTRACT);
            out.writeInt(numThumbs);
            out.writeInt(width);
            out.writeInt(height);
            out.writeInt(timeout);
            out.writeInt(threads);
            out.flush();
            while (true) {
                byte item = readAnswer();
                if (item == FFmpegServer.END) {
                    return FFmpegVideo.ExtractResult.read(in);
                }
                if (item != FFmpegServer.FRAME) {
                    throw new UnexpectedAnswerException("Unexpected answer " + item);
                }
                int w = in.readInt();
                int h = in.readInt();
                if (w != width || h != height) {
                    throw new UnexpectedAnswerException(
                            "Frame of " + w + "x" + h + " instead of " + width + "x" + height);
                }
                BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR);
                in.readFully(((DataBufferByte) image.getRaster().getDataBuffer()).getData());
                if (in.readInt() != FFmpegServer.FRAME_END) {
                    throw new UnexpectedAnswerException("Frame without its end");
                }
                consumer.frame(image);
            }
        });
    }

    /**
     * Converts audio to a WAV file of one channel, with samples of 16 bits.
     *
     * @param file
     *            with the audio, or null if it is read through this client, without a
     *            temporary file.
     * @param reader
     *            of the audio, if it is not a file.
     * @param name
     *            of the audio, if it is not a file, which helps detecting its format.
     * @param wav
     *            written by the helper.
     * @param timeout
     *            in milliseconds.
     */
    FFmpegAudio.Result convertAudio(File file, FFmpegLibs.Reader reader, String name, File wav, int sampleRate,
            int timeout) throws IOException {
        requests++;
        this.reader = reader;
        readError = null;
        try {
            return withDeadline((long) timeout + GRACE, () -> {
                out.writeByte(FFmpegServer.CMD_CONVERT_AUDIO);
                out.writeBoolean(file == null);
                if (file != null) {
                    FFmpegServer.writeString(out, file.getAbsolutePath());
                } else {
                    FFmpegServer.writeString(out, name);
                    out.writeLong(reader.size());
                }
                FFmpegServer.writeString(out, wav.getAbsolutePath());
                out.writeInt(sampleRate);
                out.writeInt(timeout);
                out.writeBoolean(verbose);
                out.flush();
                byte answer = readAnswer();
                if (answer != FFmpegServer.CONVERTED) {
                    throw new UnexpectedAnswerException("Unexpected answer " + answer);
                }
                return FFmpegAudio.Result.read(in);
            });
        } catch (IOException e) {
            throw count(e);
        } finally {
            this.reader = null;
        }
    }

    /**
     * Kills the process of the helper, as if it crashed. For tests.
     */
    void kill() {
        process.destroyForcibly();
        try {
            process.waitFor(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void destroy() {
        synchronized (lock) {
            all.remove(this);
            // Another one may be started
            lock.notifyAll();
        }
        try {
            out.close();
        } catch (IOException e) {
            // ignore
        }
        if (process.isAlive()) {
            process.destroyForcibly();
        }
    }
}
