package iped.engine.task.video;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

import iped.utils.CharsetUtil;
import iped.utils.ChildProcessArgs;
import iped.utils.JavaExecutable;
import iped.utils.JvmFlags;

/**
 * Client of an {@link FFmpegServer} helper process, and the pool of them. Each
 * helper does one video at a time, so the processing workers take one each:
 * there are never more helpers than workers making thumbs at the same time.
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
     * Videos after which a helper is replaced, in case it leaks memory.
     */
    private static final int MAX_REQUESTS = 1000;

    /**
     * Most bytes a helper may ask at once for a video that is not a file.
     */
    private static final int MAX_READ = 1 << 20;

    /**
     * Failures to start a helper in a row after which no other one is started.
     */
    private static final int MAX_START_FAILURES = 3;

    private static final int CPUS = Runtime.getRuntime().availableProcessors();

    private static final Object lock = new Object();
    private static final Deque<FFmpegHelper> idle = new ArrayDeque<>();
    private static final Set<FFmpegHelper> all = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger busy = new AtomicInteger();
    private static final AtomicInteger ids = new AtomicInteger();
    private static int startFailures;
    private static boolean disabled;
    // Helpers being started, which count in the maximum
    private static int starting;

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
     * Starts a helper, if none is running, to check that they work.
     *
     * @return the version of the FFmpeg libraries.
     */
    static String checkAvailable() throws IOException {
        FFmpegHelper helper = acquire();
        release(helper, true);
        return version;
    }

    /**
     * @return an idle helper, or a new one.
     */
    static FFmpegHelper acquire() throws IOException {
        synchronized (lock) {
            if (disabled) {
                throw new IOException("FFmpeg helper processes could not be started, see the errors above");
            }
            if (!shutdownHookAdded) {
                Runtime.getRuntime().addShutdownHook(new Thread(FFmpegHelper::shutdown, "FFmpegHelperShutdown"));
                shutdownHookAdded = true;
            }
            while (true) {
                FFmpegHelper helper;
                while ((helper = idle.pollLast()) != null) {
                    if (helper.process.isAlive()) {
                        busy.incrementAndGet();
                        return helper;
                    }
                    helper.destroy();
                }
                if (all.size() + starting < maxHelpers) {
                    starting++;
                    break;
                }
                // As many as allowed: waits for one to be released
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted waiting for an FFmpeg helper", e);
                }
                if (disabled) {
                    throw new IOException("FFmpeg helper processes could not be started, see the errors above");
                }
            }
        }
        // A helper takes about a second to start, other workers need not wait
        FFmpegHelper helper = null;
        try {
            helper = start();
        } catch (IOException e) {
            logger.warn(e.getMessage());
            synchronized (lock) {
                if (++startFailures >= MAX_START_FAILURES && !disabled) {
                    disabled = true;
                    logger.error("FFmpeg helper process failed to start {} times in a row, video thumbs disabled.",
                            startFailures);
                }
            }
            throw e;
        } finally {
            // Whatever happened, the place reserved is given back
            synchronized (lock) {
                starting--;
                if (helper != null) {
                    startFailures = 0;
                }
                lock.notifyAll();
            }
        }
        busy.incrementAndGet();
        return helper;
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
            if (reusable && !disabled && helper.requests < MAX_REQUESTS && !helper.isKilled()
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
        Map<String, String> env = new HashMap<>();
        List<String> cmd = new ArrayList<>();
        cmd.add(JavaExecutable.getPath());
        cmd.addAll(JvmFlags.NATIVE_AND_UNSAFE_NO_JAVAFX);
        // The work is done by the libraries, in native memory: a small Java heap
        // (by default the initial one would be committed at once), a light JIT, no
        // performance data file
        cmd.add("-Xms4m");
        cmd.add("-Xmx128m");
        cmd.add("-XX:MinHeapFreeRatio=10");
        cmd.add("-XX:MaxHeapFreeRatio=30");
        cmd.add("-XX:+UseSerialGC");
        cmd.add("-XX:TieredStopAtLevel=1");
        cmd.add("-XX:ReservedCodeCacheSize=32m");
        cmd.add("-XX:-UsePerfData");
        // The standard output carries the protocol: what the JVM prints (logs given
        // in JAVA_TOOL_OPTIONS, thread dumps) goes to the standard error
        cmd.add("-XX:+DisplayVMOutputToStderr");
        cmd.add("-Xlog:disable");
        cmd.add("-Xlog:all=warning:stderr");
        // If the libraries crash it: the report in the temp folder, no core dump
        cmd.add("-XX:-CreateCoredumpOnCrash");
        String errorFile = new File(System.getProperty("java.io.tmpdir"), "ffmpeg-helper-%p.log").getPath();
        if (ChildProcessArgs.canPassOnCommandLine(errorFile)) {
            cmd.add("-XX:ErrorFile=" + errorFile);
        }
        // Where the libraries are
        File libraries = FFmpegLibs.getFolder();
        if (libraries != null) {
            cmd.add(ChildProcessArgs.systemPropertyArg(FFmpegLibs.PATH_PROPERTY, libraries.getAbsolutePath()));
        }
        cmd.addAll(ChildProcessArgs.tempDirArgs(System.getProperty("java.io.tmpdir"), env));
        cmd.addAll(getClasspathArgs());
        cmd.add(FFmpegServer.class.getName());

        if (verbose) {
            logger.info("Starting FFmpeg helper {}: {}", id, cmd);
        }
        ProcessBuilder builder = new ProcessBuilder(cmd);
        builder.environment().putAll(env);
        Process process = builder.start();
        FFmpegHelper helper = new FFmpegHelper(id, process);
        all.add(helper);
        boolean ok = false;
        try {
            helper.logStdErr();
            helper.withDeadline(startTimeout, () -> {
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
                    throw new IOException(text);
                }
                version = text;
                return null;
            });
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

    /**
     * @return the arguments that give the helper the classes of this process.
     */
    private static List<String> getClasspathArgs() throws IOException {
        String classpath = null;
        String appRoot = System.getProperty("iped.app.root");
        if (appRoot != null && new File(appRoot, "lib").isDirectory()) {
            classpath = new File(appRoot, "lib").getAbsolutePath() + File.separator + "*";
        } else {
            classpath = System.getProperty("java.class.path");
        }
        if (classpath.length() < 8000) {
            return List.of("-cp", classpath);
        }
        // Too long for a command line on Windows: given in a file, see the
        // java launcher's @argfiles
        File argFile = File.createTempFile("ffmpeg-helper-cp", ".txt");
        argFile.deleteOnExit();
        String quoted = "\"" + classpath.replace('\\', '/') + "\"";
        Files.writeString(argFile.toPath(), "-cp " + quoted + System.lineSeparator(), StandardCharsets.UTF_8);
        return List.of("@" + argFile.getAbsolutePath());
    }

    private void logStdErr() {
        InputStream err = process.getErrorStream();
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(err, CharsetUtil.NATIVE))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (verbose) {
                        logger.info("FFmpeg helper {}: {}", id, line);
                    } else {
                        logger.debug("FFmpeg helper {}: {}", id, line);
                    }
                }
            } catch (IOException e) {
                // the helper ended
            }
        }, "FFmpegHelperStdErr-" + id);
        thread.setDaemon(true);
        thread.start();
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
                throw new HelperTimeoutException("FFmpeg helper " + id + " killed after " + timeout + " ms");
            }
            if (!process.isAlive() || e instanceof EOFException) {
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
     * Counts the helpers killed or crashed while working on a video.
     */
    private static IOException count(IOException e) {
        if (e instanceof HelperTimeoutException) {
            killed.incrementAndGet();
        } else if (e instanceof HelperCrashException) {
            crashed.incrementAndGet();
        }
        return e;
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

    private FFmpegVideo.Info readInfo() throws IOException {
        byte status = readAnswer();
        if (status == FFmpegServer.NOT_OPENED) {
            return null;
        }
        if (status != FFmpegServer.OPENED) {
            throw new IOException("Unexpected answer " + status);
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
                try {
                    n = reader.read(position, readBuffer, length);
                } catch (IOException e) {
                    // As the end of the video: what was read is still used
                    logger.debug("Error reading a video for FFmpeg helper {}: {}", id, e.toString());
                }
            }
            out.writeInt(n);
            if (n > 0) {
                out.write(readBuffer, 0, n);
            }
            out.flush();
        }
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
                    throw new IOException("Unexpected answer");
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
                    throw new IOException("Unexpected answer " + item);
                }
                int w = in.readInt();
                int h = in.readInt();
                if (w != width || h != height) {
                    throw new IOException("Frame of " + w + "x" + h + " instead of " + width + "x" + height);
                }
                BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR);
                in.readFully(((DataBufferByte) image.getRaster().getDataBuffer()).getData());
                consumer.frame(image);
            }
        });
    }

    /**
     * Kills the process of the helper, without waiting: the thread using it gets an
     * exception.
     */
    void abort() {
        process.destroyForcibly();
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
