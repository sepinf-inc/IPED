package iped.parsers.util;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URISyntaxException;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

import javax.imageio.spi.IIORegistry;

import iped.utils.ChildProcessArgs;
import iped.utils.IOUtil;
import iped.utils.JavaExecutable;

/**
 * Child processes (workers) that convert PDF pages to images, isolating the
 * OutOfMemoryErrors and the threads that never finish of some PDFs from the
 * main process. The workers are reused by all files: starting a JVM for each
 * page is slow, mainly because pdfbox scans the system fonts again in each new
 * JVM.
 *
 * A worker is borrowed for each page, not for each file, so a thread running
 * the OCR of a page does not keep it. At most maxWorkers workers run, and a
 * worker idle for longer than the idle timeout ends. A new one is started when
 * needed.
 */
class PDFToImageWorkerPool {

    // a worker is replaced after this number of files, freeing memory possibly
    // kept by the libraries
    private static final int MAX_FILES_PER_WORKER = 1000;

    // the parent discards the output of the workers
    private static final String NO_LOGGING = "-Dslf4j.provider=org.slf4j.helpers.NOP_FallbackServiceProvider";

    // classes whose jars the workers need, besides the ImageIO plugins
    private static final String[] WORKER_CLASSES = { PDFToImageWorkerPool.class.getName(), "iped.utils.IOUtil",
            "org.apache.tika.exception.TikaException", "org.slf4j.LoggerFactory",
            "org.apache.pdfbox.pdmodel.PDDocument", "org.apache.pdfbox.io.RandomAccessRead",
            "org.apache.fontbox.FontBoxFont", "org.apache.commons.logging.LogFactory",
            "org.bouncycastle.jce.provider.BouncyCastleProvider", "org.icepdf.core.pobjects.Document",
            // dependencies of the TwelveMonkeys ImageIO plugins
            "com.twelvemonkeys.lang.Validate", "com.twelvemonkeys.io.FileUtil", "com.twelvemonkeys.image.ImageUtil",
            "com.twelvemonkeys.imageio.metadata.Directory", "com.twelvemonkeys.imageio.spi.ImageReaderSpiBase" };

    // commands sent to the workers and their replies
    private static final byte LOAD = 'L';
    private static final byte CONVERT = 'C';
    private static final byte UNLOAD = 'U';
    private static final int ERROR = -1;
    private static final int ENDED = Integer.MIN_VALUE;

    private static PDFToImageWorkerPool pool;
    private static String workerClasspath;

    private final int maxWorkers;
    private final long idleTimeoutMillis;
    private final String maxMem;

    // least recently used first
    private final List<Worker> idle = new ArrayList<>();
    private final Set<Worker> all = ConcurrentHashMap.newKeySet();
    private Thread reaper;

    private PDFToImageWorkerPool(int maxWorkers, int idleTimeoutSeconds, String maxMem) {
        this.maxWorkers = Math.max(1, maxWorkers);
        this.idleTimeoutMillis = idleTimeoutSeconds * 1000L;
        this.maxMem = maxMem;
    }

    static synchronized PDFToImageWorkerPool get() {
        if (pool == null) {
            int defaultMaxWorkers = Math.max(1, Runtime.getRuntime().availableProcessors() / 4);
            pool = new PDFToImageWorkerPool(
                    Integer.getInteger(PDFToImage.EXTERNAL_CONV_MAX_WORKERS_PROP, defaultMaxWorkers),
                    Integer.getInteger(PDFToImage.EXTERNAL_CONV_IDLE_TIMEOUT_PROP, 60),
                    System.getProperty(PDFToImage.EXTERNAL_CONV_MAXMEM_PROP, "512M"));
        }
        return pool;
    }

    /**
     * Closes the file in the workers that loaded it, so it can be deleted.
     */
    static void unloadFile(File pdf) {
        PDFToImageWorkerPool current;
        synchronized (PDFToImageWorkerPool.class) {
            current = pool;
        }
        if (current != null) {
            current.unload(pdf);
        }
    }

    /**
     * @return true if the page was converted
     * @throws IOException
     *             if the worker could not load the file or ended (e.g. out of
     *             memory)
     */
    boolean convert(File pdf, String pdfLib, int resolution, int page, File output)
            throws IOException, InterruptedException {
        Worker worker = borrow(pdf);
        try {
            synchronized (worker) {
                if (!pdf.equals(worker.loaded) || !Objects.equals(pdfLib, worker.loadedLib)
                        || resolution != worker.loadedResolution) {
                    worker.loaded = null;
                    worker.loads++;
                    if (worker.load(pdfLib, resolution, pdf) < 0) {
                        throw new IOException("External PDF loading failed.");
                    }
                    worker.loadedLib = pdfLib;
                    worker.loadedResolution = resolution;
                    worker.loaded = pdf;
                }
                boolean success = worker.convert(page, output);
                if (!success) {
                    // A failed page lookup may leave the renderer in an inconsistent state.
                    worker.unload();
                    worker.loaded = null;
                }
                return success;
            }
        } catch (InterruptedException e) {
            // possibly a conversion that never finishes
            worker.kill();
            throw e;

        } finally {
            giveBack(worker);
        }
    }

    private synchronized Worker borrow(File pdf) throws IOException, InterruptedException {
        while (true) {
            // prefer a worker that already loaded the file
            Worker worker = takeIdle(pdf);
            if (worker == null) {
                worker = takeIdle(null);
            }
            if (worker == null && all.size() < maxWorkers) {
                worker = new Worker(workerProcess());
                all.add(worker);
                startReaper();
            }
            if (worker == null && !idle.isEmpty()) {
                worker = idle.remove(0);
            }
            if (worker != null) {
                return worker;
            }
            wait();
        }
    }

    // an idle worker with this file loaded, or with no file loaded if pdf is null
    private Worker takeIdle(File pdf) {
        for (int i = idle.size() - 1; i >= 0; i--) {
            Worker worker = idle.get(i);
            if (worker.ended || !worker.process.isAlive()) {
                idle.remove(i);
                all.remove(worker);
                worker.kill();
            } else if (Objects.equals(pdf, worker.loaded)) {
                return idle.remove(i);
            }
        }
        return null;
    }

    private void giveBack(Worker worker) {
        boolean keep;
        synchronized (this) {
            keep = !worker.ended && worker.loads < MAX_FILES_PER_WORKER;
            if (keep) {
                worker.idleSince = System.currentTimeMillis();
                idle.add(worker);
            } else {
                all.remove(worker);
            }
            notifyAll();
        }
        if (!keep) {
            worker.end();
        }
    }

    private void unload(File pdf) {
        for (Worker worker : all) {
            if (pdf.equals(worker.loaded)) {
                synchronized (worker) {
                    if (pdf.equals(worker.loaded)) {
                        try {
                            worker.unload();
                            worker.loaded = null;

                        } catch (IOException e) {
                            worker.kill();

                        } catch (InterruptedException e) {
                            worker.kill();
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            }
        }
    }

    private void startReaper() {
        if (reaper == null && idleTimeoutMillis > 0) {
            reaper = new Thread(this::endIdleWorkers, "PDFToImage idle workers");
            reaper.setDaemon(true);
            reaper.start();
        }
    }

    private void endIdleWorkers() {
        long interval = Math.max(100, Math.min(5000, idleTimeoutMillis / 4));
        boolean noWorkers = false;
        while (!noWorkers) {
            try {
                Thread.sleep(interval);
            } catch (InterruptedException e) {
                return;
            }
            List<Worker> expired = new ArrayList<>();
            synchronized (this) {
                long now = System.currentTimeMillis();
                while (!idle.isEmpty() && now - idle.get(0).idleSince >= idleTimeoutMillis) {
                    Worker worker = idle.remove(0);
                    all.remove(worker);
                    expired.add(worker);
                }
                if (all.isEmpty()) {
                    noWorkers = true;
                    reaper = null;
                }
            }
            expired.forEach(Worker::end);
        }
    }

    private ProcessBuilder workerProcess() throws IOException {
        ProcessBuilder builder = new ProcessBuilder();
        List<String> cmd = new ArrayList<>();
        cmd.add(JavaExecutable.getPath());
        // the temp folder of this process, through the environment if the command
        // line would change it
        cmd.addAll(ChildProcessArgs.tempDirArgs(System.getProperty("java.io.tmpdir"), builder.environment()));
        // a small initial heap, growing as needed, saves memory of idle workers
        cmd.addAll(Arrays.asList("-cp", getWorkerClasspath(), "-Xms16m", "-Xmx" + maxMem, NO_LOGGING,
                PDFToImageWorkerPool.class.getName()));
        builder.command(cmd);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        return builder;
    }

    /**
     * Only the jars the conversion needs: starting a JVM with all the jars of IPED
     * on its classpath takes seconds when many run at once.
     */
    static synchronized String getWorkerClasspath() throws IOException {
        if (workerClasspath == null) {
            Set<String> jars = new LinkedHashSet<>();
            for (String className : WORKER_CLASSES) {
                try {
                    addJar(jars, Class.forName(className, false, PDFToImageWorkerPool.class.getClassLoader()));
                } catch (ClassNotFoundException e) {
                    // optional
                }
            }
            IIORegistry registry = IIORegistry.getDefaultInstance();
            Iterator<Class<?>> categories = registry.getCategories();
            while (categories.hasNext()) {
                Iterator<?> providers = registry.getServiceProviders(categories.next(), false);
                while (providers.hasNext()) {
                    addJar(jars, providers.next().getClass());
                }
            }
            workerClasspath = String.join(File.pathSeparator, jars);
        }
        return workerClasspath;
    }

    private static void addJar(Set<String> jars, Class<?> c) throws IOException {
        CodeSource source = c.getProtectionDomain().getCodeSource();
        if (source != null && source.getLocation() != null) {
            try {
                jars.add(new File(source.getLocation().toURI()).getAbsolutePath());
            } catch (URISyntaxException e) {
                throw new IOException(e);
            }
        }
    }

    private static class Worker {

        private final Process process;
        private final DataOutputStream out;
        private final BlockingQueue<Integer> replies = new LinkedBlockingQueue<>();

        private volatile File loaded;
        private String loadedLib;
        private int loadedResolution;
        private volatile boolean ended;
        private int loads;
        private long idleSince;

        private Worker(ProcessBuilder builder) throws IOException {
            process = builder.start();
            out = new DataOutputStream(new BufferedOutputStream(process.getOutputStream()));
            Thread reader = new Thread(this::readReplies, "PDFToImage worker reader");
            reader.setDaemon(true);
            reader.start();
        }

        private void readReplies() {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(process.getInputStream()))) {
                while (true) {
                    replies.add(in.readInt());
                }
            } catch (IOException e) {
                // the process ended
            }
            replies.add(ENDED);
        }

        private int load(String pdfLib, int resolution, File pdf) throws IOException, InterruptedException {
            try {
                out.writeByte(LOAD);
                out.writeUTF(pdfLib);
                out.writeInt(resolution);
                out.writeUTF(pdf.getAbsolutePath());
            } catch (IOException e) {
                ended = true;
                throw e;
            }
            return reply();
        }

        private boolean convert(int page, File output) throws IOException, InterruptedException {
            try {
                out.writeByte(CONVERT);
                out.writeInt(page);
                out.writeUTF(output.getAbsolutePath());
            } catch (IOException e) {
                ended = true;
                throw e;
            }
            return reply() > 0;
        }

        private void unload() throws IOException, InterruptedException {
            try {
                out.writeByte(UNLOAD);
            } catch (IOException e) {
                ended = true;
                throw e;
            }
            reply();
        }

        private int reply() throws IOException, InterruptedException {
            try {
                out.flush();
            } catch (IOException e) {
                ended = true;
                throw e;
            }
            int reply = replies.take();
            if (reply == ENDED) {
                ended = true;
                throw new IOException("External PDF to IMG conversion process ended.");
            }
            return reply;
        }

        // the process ends when its input is closed
        private void end() {
            ended = true;
            try {
                out.close();
            } catch (IOException e) {
                // already ended
            }
        }

        private void kill() {
            ended = true;
            process.destroyForcibly();
        }
    }

    /**
     * Worker process: converts pages of the files the main process asks for, until
     * its input is closed.
     */
    public static void main(String[] args) throws IOException {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out)));
        // the libraries must not write to the stream of the replies
        System.setOut(System.err);
        watchParent();

        DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(FileDescriptor.in)));
        PDFToImage converter = null;
        try {
            while (true) {
                byte command;
                try {
                    command = in.readByte();
                } catch (EOFException e) {
                    break;
                }
                int reply = ERROR;
                if (command == LOAD) {
                    String pdfLib = in.readUTF();
                    int resolution = in.readInt();
                    File pdf = new File(in.readUTF());
                    IOUtil.closeQuietly(converter);
                    converter = null;
                    try {
                        PDFToImage loaded = new PDFToImage(pdfLib, resolution);
                        loaded.load(pdf);
                        converter = loaded;
                        reply = loaded.getNumPages();
                    } catch (Exception e) {
                        // the main process logs the error
                    }

                } else if (command == CONVERT) {
                    int page = in.readInt();
                    File output = new File(in.readUTF());
                    try {
                        if (converter != null && converter.convert(page, output)) {
                            reply = 1;
                        }
                    } catch (Exception e) {
                        // the main process logs the error
                    }

                } else if (command == UNLOAD) {
                    IOUtil.closeQuietly(converter);
                    converter = null;
                    reply = 0;
                }
                out.writeInt(reply);
                out.flush();
            }
        } catch (Throwable t) {
            // out of memory or other errors: the main process starts a new worker
            Runtime.getRuntime().halt(2);
        }
        // threads possibly started by the libraries must not keep the process alive
        System.exit(0);
    }

    /**
     * A conversion that never finishes does not read the end of the input: if the
     * main process ends, the worker must end too.
     */
    private static void watchParent() {
        ProcessHandle.current().parent().ifPresent(parent -> {
            Thread watchdog = new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!parent.isAlive()) {
                        Runtime.getRuntime().halt(3);
                    }
                }
            }, "Parent process watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
        });
    }
}
