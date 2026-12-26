package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_dict_free;
import static iped.engine.task.video.FFmpegApi.av_dict_set;
import static iped.engine.task.video.FFmpegApi.av_find_input_format;
import static iped.engine.task.video.FFmpegApi.av_free;
import static iped.engine.task.video.FFmpegApi.av_log_set_level;
import static iped.engine.task.video.FFmpegApi.av_malloc;
import static iped.engine.task.video.FFmpegApi.avformat_alloc_context;
import static iped.engine.task.video.FFmpegApi.avformat_close_input;
import static iped.engine.task.video.FFmpegApi.avformat_open_input;
import static iped.engine.task.video.FFmpegApi.avio_alloc_context;
import static iped.engine.task.video.FFmpegApi.avio_context_free;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EIO;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EOF;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EXIT;
import static iped.engine.task.video.FFmpegHeaders.AVSEEK_FORCE;
import static iped.engine.task.video.FFmpegHeaders.AVSEEK_SIZE;
import static iped.engine.task.video.FFmpegHeaders.AV_LOG_ERROR;
import static iped.engine.task.video.FFmpegHeaders.AV_LOG_QUIET;
import static iped.engine.task.video.FFmpegHeaders.LIBAVCODEC_VERSION_MAJOR;
import static iped.engine.task.video.FFmpegHeaders.LIBAVFILTER_VERSION_MAJOR;
import static iped.engine.task.video.FFmpegHeaders.LIBAVFORMAT_VERSION_MAJOR;
import static iped.engine.task.video.FFmpegHeaders.LIBAVUTIL_VERSION_MAJOR;
import static iped.engine.task.video.FFmpegHeaders.LIBSWRESAMPLE_VERSION_MAJOR;
import static iped.engine.task.video.FFmpegHeaders.LIBSWSCALE_VERSION_MAJOR;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.CodeSource;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.configuration.IConfigurationDirectory;
import iped.engine.task.video.FFmpegApi.AVDictionary;
import iped.engine.task.video.FFmpegApi.AVFormatContext;
import iped.engine.task.video.FFmpegApi.AVIOContext;
import iped.utils.ChildProcessArgs;

/**
 * Loads the FFmpeg libraries, which are called in-process through the Foreign
 * Function and Memory API (see {@link FFmpegApi}), and has what their users
 * here share.
 * <p>
 * They are loaded from the folder given by the {@link #PATH_PROPERTY} system
 * property, else from the tools/ffmpeg folder of the application, else, if that
 * has none for this platform, where the system finds them (Linux). A folder may
 * have a subfolder per platform, as tools/ffmpeg has: windows-x86_64 and
 * linux-x86_64.
 */
final class FFmpegLibs {

    private static final Logger logger = LoggerFactory.getLogger(FFmpegLibs.class);

    /**
     * System property with the folder of the libraries.
     */
    static final String PATH_PROPERTY = "iped.ffmpeg.path";

    static final String TOOLS_FOLDER = "tools/ffmpeg";

    /**
     * Most bytes of each allocation of the libraries: more than those of the
     * pictures of 8K videos, less than the tables that a few bytes of a crafted file
     * can ask for.
     */
    static final String MAX_ALLOC_PROPERTY = "iped.ffmpeg.maxAlloc";
    private static final long MAX_ALLOC = 512L << 20;

    static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
            .startsWith("windows");

    /**
     * The libraries and their major versions, in the order they are loaded: each
     * after those it needs, which the system then finds among the libraries loaded,
     * without searching their folder.
     */
    private static final String[] NAMES = { "avutil", "swresample", "swscale", "avcodec", "avformat", "avfilter" };
    private static final int[] MAJORS = { LIBAVUTIL_VERSION_MAJOR, LIBSWRESAMPLE_VERSION_MAJOR,
            LIBSWSCALE_VERSION_MAJOR, LIBAVCODEC_VERSION_MAJOR, LIBAVFORMAT_VERSION_MAJOR, LIBAVFILTER_VERSION_MAJOR };

    /**
     * Size of the reads asked to a {@link Reader}: each may cost a round trip to
     * the process that has the video.
     */
    private static final int READ_SIZE = 1 << 18;

    /**
     * A video read through calls instead of from a file, e.g. from the process that
     * has it, so that it needs no temporary file.
     */
    interface Reader {

        /**
         * @return its size, in bytes.
         */
        long size();

        /**
         * Reads bytes of the video.
         *
         * @return the number of bytes read, up to length, or -1 at its end.
         */
        int read(long position, byte[] buffer, int length) throws IOException;
    }

    /**
     * Reads a file. The libraries do not open it themselves: to do it they need the
     * protocol of files, with which they also open those that its content refers to,
     * as playlists do, and those of a network path.
     */
    static final class FileReader implements Reader, Closeable {
        private final RandomAccessFile in;
        private final long size;

        FileReader(File file) throws IOException {
            in = new RandomAccessFile(file, "r");
            size = in.length();
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public int read(long position, byte[] buffer, int length) throws IOException {
            if (position >= size) {
                return -1;
            }
            in.seek(position);
            return in.read(buffer, 0, length);
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private static final class ReaderInput {
        final Reader reader;
        final byte[] buffer = new byte[READ_SIZE];
        long position;
        AVIOContext context;
        // The last one reading it, or null
        Throwable error;

        ReaderInput(Reader reader) {
            this.reader = reader;
        }
    }

    /**
     * The input each thread reads through a {@link Reader}, for the read and seek
     * callbacks: a thread has at most one input open.
     */
    private static final ThreadLocal<ReaderInput> readers = new ThreadLocal<>();

    // Function pointers to the callbacks, which are never released
    private static MemorySegment readCallback;
    private static MemorySegment seekCallback;

    /**
     * The libraries call it in the thread that called them, to know if a blocking
     * operation must be aborted.
     */
    private static MemorySegment interruptCallback;

    private static volatile boolean verbose;

    private static volatile boolean loaded;

    // Why they could not be loaded
    private static volatile String loadError;

    private static final long NO_DEADLINE = Long.MIN_VALUE;

    /**
     * Deadline (see {@link #deadline}) of the operation each thread is doing, read
     * by the interrupt callback.
     */
    private static final ThreadLocal<long[]> deadlines = ThreadLocal.withInitial(() -> new long[] { NO_DEADLINE });

    private FFmpegLibs() {
    }

    private static class Holder {
        static final boolean available = load();
    }

    /**
     * Loads the libraries on the first call.
     *
     * @return false if they could not be loaded, e.g. on a platform without them.
     */
    static boolean isAvailable() {
        return Holder.available;
    }

    /**
     * @return why the libraries are not available, or null if they are.
     */
    static String getLoadError() {
        return loadError;
    }

    /**
     * @return if there are libraries to be loaded, without loading them all, as they
     *         are used by other processes.
     */
    static boolean isInstalled() {
        if (getLibraryFolder() != null) {
            return true;
        }
        if (IS_WINDOWS) {
            return false;
        }
        // The first one, which is small, where the system finds it
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup.libraryLookup(libraryName(0), arena);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean load() {
        try {
            File folder = getLibraryFolder();
            if (folder == null && IS_WINDOWS) {
                // Those that the system may find in its search path are others
                throw new UnsatisfiedLinkError("Not found in " + getFolder());
            }
            SymbolLookup lookup = null;
            for (int i = 0; i < NAMES.length; i++) {
                String name = libraryName(i);
                SymbolLookup library = folder != null
                        ? SymbolLookup.libraryLookup(new File(folder, name).toPath(), Arena.global())
                        : SymbolLookup.libraryLookup(name, Arena.global());
                lookup = lookup == null ? library : lookup.or(library);
            }
            FFmpegApi.init(lookup);
            ignoreInvalidArguments();
            FFmpegApi.av_max_alloc(Long.getLong(MAX_ALLOC_PROPERTY, MAX_ALLOC));

            interruptCallback = upcall("interrupt", FunctionDescriptor.of(JAVA_INT, ADDRESS));
            readCallback = upcall("read", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));
            seekCallback = upcall("seek", FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_LONG, JAVA_INT));
            loaded = true;
            setLogLevel();
            return true;

        } catch (Throwable e) {
            logger.warn("FFmpeg libraries could not be loaded, they will not be used", e);
            loadError = e.toString();
            return false;
        }
    }

    /**
     * On Windows, a function of the C library that is given an invalid argument
     * ends the process at once. FFmpeg does it with the date of a damaged MLV file,
     * which it does not check. With this the function just fails, as in other
     * systems, and the file is opened, or refused, as any other one.
     */
    private static void ignoreInvalidArguments() {
        if (!IS_WINDOWS) {
            return;
        }
        try {
            // The handler of such arguments is a function that does nothing. It can
            // ignore what it is given: in the x64 convention the caller frees it
            MemorySegment nothing = SymbolLookup.libraryLookup("kernel32.dll", Arena.global())
                    .findOrThrow("GetLastError");
            MethodHandle setHandler = Linker.nativeLinker().downcallHandle(
                    SymbolLookup.libraryLookup("ucrtbase.dll", Arena.global())
                            .findOrThrow("_set_invalid_parameter_handler"),
                    FunctionDescriptor.of(ADDRESS, ADDRESS));
            MemorySegment previous = (MemorySegment) setHandler.invokeExact(nothing);
            logger.debug("Handler of invalid arguments set, before {}", previous);
        } catch (Throwable e) {
            logger.debug("Handler of invalid arguments not set", e);
        }
    }

    /**
     * @return a function pointer to a static method of this class, which is never
     *         released.
     */
    private static MemorySegment upcall(String method, FunctionDescriptor descriptor)
            throws ReflectiveOperationException {
        MethodHandle target = MethodHandles.lookup().findStatic(FFmpegLibs.class, method, descriptor.toMethodType());
        return Linker.nativeLinker().upcallStub(target, descriptor, Arena.global());
    }

    /**
     * @return the folder the libraries are loaded from, null if they are loaded
     *         from where the system finds them.
     */
    static File getLibraryFolder() {
        File folder = getFolder();
        if (folder == null || !folder.isDirectory()) {
            return null;
        }
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        arch = arch.equals("amd64") ? "x86_64" : arch.equals("aarch64") ? "arm64" : arch;
        File platform = new File(folder, (IS_WINDOWS ? "windows-" : "linux-") + arch);
        if (platform.isDirectory()) {
            return platform;
        }
        // Else the libraries in the folder itself, if they are there
        return new File(folder, libraryName(0)).isFile() ? folder : null;
    }

    /**
     * @return the file name of a library of {@link #NAMES}.
     */
    private static String libraryName(int i) {
        return IS_WINDOWS ? NAMES[i] + "-" + MAJORS[i] + ".dll" : "lib" + NAMES[i] + ".so." + MAJORS[i];
    }

    /**
     * @return the folder given for the libraries, which may have a subfolder per
     *         platform, to be given to other processes in {@link #PATH_PROPERTY}.
     *         Null if none is given and the application has none.
     */
    static File getFolder() {
        String path = System.getProperty(PATH_PROPERTY);
        if (path != null) {
            return new File(path);
        }
        String appRoot = System.getProperty(IConfigurationDirectory.IPED_APP_ROOT);
        if (appRoot != null) {
            return new File(appRoot, TOOLS_FOLDER);
        }
        // Run from the jars in the lib folder of the application
        try {
            CodeSource source = FFmpegLibs.class.getProtectionDomain().getCodeSource();
            if (source != null) {
                File jar = new File(source.getLocation().toURI());
                File lib = jar.getParentFile();
                if (jar.isFile() && lib != null && lib.getParentFile() != null) {
                    File folder = new File(lib.getParentFile(), TOOLS_FOLDER);
                    if (folder.isDirectory()) {
                        return folder;
                    }
                }
            }
        } catch (URISyntaxException | SecurityException e) {
            // Not found there
        }
        return null;
    }

    /**
     * @param verbose
     *            if true, the libraries print their error messages to the standard
     *            error output and what is done is printed there. By default nothing
     *            is printed.
     */
    static void setVerbose(boolean verbose) {
        FFmpegLibs.verbose = verbose;
        if (loaded) {
            setLogLevel();
        }
    }

    static boolean isVerbose() {
        return verbose;
    }

    /**
     * Prints a message to the standard error output, which is the log of the helper
     * processes.
     *
     * @param e
     *            or null.
     */
    static void log(String message, Throwable e) {
        System.err.println(e == null ? message : message + ": " + e);
        if (e != null && (verbose || e instanceof RuntimeException || e instanceof Error)) {
            e.printStackTrace();
        }
    }

    /**
     * @param ret
     *            what a function of the libraries returned: an error if it is
     *            negative.
     */
    static void check(int ret) throws IOException {
        if (ret < 0) {
            throw new IOException("FFmpeg error: " + FFmpegApi.av_strerror(ret));
        }
    }

    private static void setLogLevel() {
        av_log_set_level(verbose ? AV_LOG_ERROR : AV_LOG_QUIET);
    }

    /**
     * @return the URL the libraries take for a file, whatever characters its name
     *         has.
     */
    static String url(File file) {
        return "file:" + file.getAbsolutePath();
    }

    /**
     * @param timeout
     *            in milliseconds, from now.
     * @return the deadline to give to {@link #openInput} and {@link #isExpired}.
     */
    static long deadline(int timeout) {
        return System.nanoTime() + timeout * 1000000L;
    }

    /**
     * Sets the deadline of the operation the thread is doing on the input it
     * opened, from which the functions that read it fail.
     */
    static void setDeadline(long deadline) {
        deadlines.get()[0] = deadline;
    }

    static boolean isExpired(long deadline) {
        return System.nanoTime() - deadline > 0;
    }

    /**
     * @return true if the deadline passed or the thread was interrupted, as when
     *         the processing is aborted. The interruption is kept, so the caller
     *         can see it.
     */
    static boolean mustStop(long deadline) {
        return isExpired(deadline) || Thread.currentThread().isInterrupted();
    }

    /**
     * Opens an input for reading. The thread must not have another input open.
     *
     * @param format
     *            name of its format, or null to detect it.
     * @param options
     *            of the format.
     * @param deadline
     *            from which the functions that read the input fail, so they do not
     *            block or go on forever. They also fail if the thread is
     *            interrupted.
     * @return the input, to be closed with {@link #closeInput}, or null if it could
     *         not be opened.
     */
    static AVFormatContext openInput(String url, String format, Map<String, String> options, long deadline) {
        if (!isAvailable()) {
            return null;
        }
        return openInput(url, null, format, options, deadline);
    }

    /**
     * Opens an input read through a {@link Reader}, as
     * {@link #openInput(String, String, Map, long)} opens a file.
     *
     * @param name
     *            of the video, which helps detecting its format.
     */
    static AVFormatContext openInput(Reader reader, String name, String format, Map<String, String> options,
            long deadline) {
        AVFormatContext input = openReader(reader, name, format, options, deadline);
        boolean chosenByName = format == null && input != null && isChosenByName(input);
        if (format == null && !name.isEmpty() && (input == null || chosenByName) && !mustStop(deadline)) {
            // Detected just by its content
            if (input != null) {
                closeInput(input);
            }
            input = openReader(reader, "", null, options, deadline);
        }
        if (format == null && input == null && !mustStop(deadline)) {
            // It may be refused because of a damaged part that is not needed
            for (Reader repaired : HeaderRepair.repair(reader, deadline)) {
                input = openReader(repaired, "", null, options, deadline);
                if (input != null || mustStop(deadline)) {
                    break;
                }
            }
        }
        if (input == null && chosenByName && !mustStop(deadline)) {
            // Nothing else knows its content: pictures as MNG are known just by the name
            input = openReader(reader, name, null, options, deadline);
        }
        return input;
    }

    /**
     * @return true if the input was opened by the demuxer that takes pictures by
     *         their file names alone (those found by their content have other names),
     *         e.g. an MPEG program stream renamed to .jpg. It also takes a name with
     *         a number pattern as a sequence of files.
     */
    static boolean isChosenByName(AVFormatContext input) {
        return input.iformat().name().equals("image2");
    }

    private static AVFormatContext openReader(Reader reader, String name, String format, Map<String, String> options,
            long deadline) {
        if (!isAvailable()) {
            return null;
        }
        // Allocated by FFmpeg, which may replace it
        MemorySegment buffer = av_malloc(READ_SIZE);
        if (buffer == null) {
            return null;
        }
        AVIOContext context = avio_alloc_context(buffer, READ_SIZE, 0, MemorySegment.NULL, readCallback,
                MemorySegment.NULL, seekCallback);
        if (context == null) {
            av_free(buffer);
            return null;
        }
        ReaderInput readerInput = new ReaderInput(reader);
        readerInput.context = context;
        readers.set(readerInput);
        // A name with a number pattern, e.g. "my%20drawing.png" (%20d), is taken as that
        // of a sequence of images, which are other files
        AVFormatContext input = openInput(name.replace('%', '_'), context, format, options, deadline);
        if (input == null) {
            freeReader();
        }
        return input;
    }

    private static AVFormatContext openInput(String url, AVIOContext context, String format,
            Map<String, String> options, long deadline) {
        AVFormatContext input = avformat_alloc_context();
        if (input == null) {
            return null;
        }
        // The callback finds the deadline of the thread
        deadlines.get()[0] = deadline;
        input.interrupt_callback(interruptCallback, MemorySegment.NULL);
        if (context != null) {
            // FFmpeg does not free it: see freeReader()
            input.pb(context);
        }

        AVDictionary dictionary = new AVDictionary();
        // Playlists and other formats refer to other files and network addresses:
        // those of the evidence must never be opened. Input read through a Reader
        // needs none
        av_dict_set(dictionary, "protocol_whitelist", context != null ? "none" : "file", 0);
        for (Map.Entry<String, String> option : options.entrySet()) {
            av_dict_set(dictionary, option.getKey(), option.getValue(), 0);
        }
        // On Windows the libraries take file names in UTF-8, elsewhere they pass
        // them to the system as they are
        Charset charset = IS_WINDOWS ? StandardCharsets.UTF_8 : ChildProcessArgs.commandLineCharset();
        try {
            // When it fails, it frees the input
            int ret = avformat_open_input(input, url, charset, format == null ? null : av_find_input_format(format),
                    dictionary);
            return ret < 0 ? null : input;

        } finally {
            av_dict_free(dictionary);
        }
    }

    /**
     * @param ret
     *            error returned by av_read_frame.
     * @return true if it means that there is nothing more to read. The demuxer of MOV
     *         and MP4 files also gives AVERROR_EOF for a sample whose position is
     *         after the end of the file, in a damaged index: those after it may be
     *         fine. At the end it gives it again and again.
     */
    static boolean isEnd(AVFormatContext input, int ret) {
        return ret == AVERROR_EOF && !input.iformat().name().startsWith("mov,");
    }

    /**
     * Closes an input from {@link #openInput}, and frees what reading it through a
     * {@link Reader} used.
     */
    static void closeInput(AVFormatContext input) {
        ReaderInput readerInput = readers.get();
        AVIOContext pb = input.pb();
        boolean read = readerInput != null && pb != null && pb.address() == readerInput.context.address();
        avformat_close_input(input);
        if (read) {
            freeReader();
        }
    }

    private static void freeReader() {
        ReaderInput readerInput = readers.get();
        if (readerInput != null) {
            readers.remove();
            // The buffer given may have been replaced
            av_free(readerInput.context.buffer());
            avio_context_free(readerInput.context);
        }
    }

    /**
     * The interrupt callback. Must not throw: an exception can't go through the
     * native code that calls it, and would end the JVM.
     */
    private static int interrupt(MemorySegment opaque) {
        try {
            long deadline = deadlines.get()[0];
            return deadline != NO_DEADLINE && mustStop(deadline) ? 1 : 0;
        } catch (Throwable e) {
            return 1;
        }
    }

    /**
     * @return the last error reading the input that the thread has open through its
     *         {@link Reader}, or null: some formats take it as the end of the file.
     */
    static Throwable getReadError() {
        ReaderInput input = readers.get();
        return input == null ? null : input.error;
    }

    /**
     * Reads the input of the thread through its {@link Reader}. Must not throw.
     */
    private static int read(MemorySegment opaque, MemorySegment buf, int size) {
        ReaderInput input = null;
        try {
            input = readers.get();
            if (input == null) {
                return AVERROR_EIO;
            }
            if (interrupt(MemorySegment.NULL) != 0) {
                // FFmpeg asks the interrupt callback only when it reads by itself
                return AVERROR_EXIT;
            }
            int n = input.reader.read(input.position, input.buffer, Math.min(size, input.buffer.length));
            if (n <= 0) {
                return AVERROR_EOF;
            }
            MemorySegment.copy(input.buffer, 0, buf.reinterpret(n), JAVA_BYTE, 0, n);
            input.position += n;
            return n;

        } catch (Throwable e) {
            if (input != null) {
                input.error = e;
            }
            return AVERROR_EIO;
        }
    }

    /**
     * Moves in the input of the thread, or gives its size. Must not throw.
     */
    private static long seek(MemorySegment opaque, long offset, int whence) {
        try {
            ReaderInput input = readers.get();
            if (input == null) {
                return -1;
            }
            long size = input.reader.size();
            if ((whence & AVSEEK_SIZE) != 0) {
                return size;
            }
            long position;
            switch (whence & ~AVSEEK_FORCE) {
                case 0: // SEEK_SET
                    position = offset;
                    break;
                case 1: // SEEK_CUR
                    position = input.position + offset;
                    break;
                case 2: // SEEK_END
                    position = size + offset;
                    break;
                default:
                    return -1;
            }
            if (position < 0) {
                return -1;
            }
            input.position = position;
            return position;

        } catch (Throwable e) {
            return -1;
        }
    }
}
