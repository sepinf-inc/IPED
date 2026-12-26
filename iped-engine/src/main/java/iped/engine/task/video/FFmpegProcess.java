package iped.engine.task.video;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import iped.configuration.IConfigurationDirectory;
import iped.io.URLUtil;
import iped.utils.CharsetUtil;
import iped.utils.ChildProcessArgs;
import iped.utils.JavaExecutable;
import iped.utils.JvmFlags;

/**
 * Command line of the helper JVMs that use the FFmpeg libraries, so that a
 * crash or a hang in them does not affect this process: {@link FFmpegServer},
 * which makes the video thumbs and converts the audio to transcribe, and
 * {@link PlayerServer}, which plays audio and video. They are used through their
 * standard input and output.
 */
final class FFmpegProcess {

    /**
     * Most memory of a helper, in bytes. An 8K video of 10 bits with 16 reference
     * pictures takes 3.4 GB in the player, with 8 threads.
     */
    private static final long MAX_MEMORY = Long.getLong(MemoryLimit.PROPERTY, 4L << 30);

    private FFmpegProcess() {
    }

    /**
     * @param main
     *            class to run, with all the classes of this process.
     */
    static ProcessBuilder getBuilder(Class<?> main) throws IOException {
        String appRoot = System.getProperty("iped.app.root");
        String classpath = appRoot != null && new File(appRoot, "lib").isDirectory()
                ? new File(appRoot, "lib").getAbsolutePath() + File.separator + "*"
                : System.getProperty("java.class.path");
        return getBuilder(main, classpath);
    }

    /**
     * @param main
     *            class to run, just with the jars it needs: it starts in a fraction
     *            of the time it takes with all those of the application.
     * @param classes
     *            one of each jar, or folder, needed.
     */
    static ProcessBuilder getBuilder(Class<?> main, Class<?>... classes) throws IOException {
        Set<String> jars = new LinkedHashSet<>();
        for (Class<?> c : classes) {
            try {
                jars.add(new File(URLUtil.getURL(c).toURI()).getPath());
            } catch (URISyntaxException | RuntimeException e) {
                // Not from a file: with all those of the application
                return getBuilder(main);
            }
        }
        return getBuilder(main, String.join(File.pathSeparator, jars));
    }

    private static ProcessBuilder getBuilder(Class<?> main, String classpath) throws IOException {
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
        // in JAVA_TOOL_OPTIONS, thread dumps) goes to the standard error. But not the
        // message it writes when it crashes, which the clients must expect
        cmd.add("-XX:+DisplayVMOutputToStderr");
        cmd.add("-Xlog:disable");
        cmd.add("-Xlog:all=warning:stderr");
        // If the libraries crash it: the report in the temp folder, no core dump
        cmd.add("-XX:-CreateCoredumpOnCrash");
        String errorFile = new File(System.getProperty("java.io.tmpdir"), "ffmpeg-helper-%p.log").getPath();
        if (ChildProcessArgs.canPassOnCommandLine(errorFile)) {
            cmd.add("-XX:ErrorFile=" + errorFile);
        }
        // A video can't take the memory of the other processes
        cmd.add("-D" + MemoryLimit.PROPERTY + "=" + MAX_MEMORY);
        // Where the libraries are
        File libraries = getLibraries();
        if (libraries != null) {
            cmd.add(ChildProcessArgs.systemPropertyArg(FFmpegLibs.PATH_PROPERTY, libraries.getAbsolutePath()));
        }
        String maxAlloc = System.getProperty(FFmpegLibs.MAX_ALLOC_PROPERTY);
        if (maxAlloc != null) {
            cmd.add("-D" + FFmpegLibs.MAX_ALLOC_PROPERTY + "=" + maxAlloc);
        }
        cmd.addAll(ChildProcessArgs.tempDirArgs(System.getProperty("java.io.tmpdir"), env));
        cmd.addAll(getClasspathArgs(classpath));
        cmd.add(main.getName());

        ProcessBuilder builder = new ProcessBuilder(cmd);
        // Options given for other JVMs may conflict with the ones above, e.g. another
        // garbage collector, and this one would not start
        builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"));
        builder.environment().putAll(env);
        return builder;
    }

    /**
     * @return the folder of the libraries, or null if it is not known. A case may not
     *         have them: when it is processed to make a report, they are those of the
     *         application that the user ran last.
     */
    static File getLibraries() {
        File folder = FFmpegLibs.getFolder();
        String root = System.getProperty(IConfigurationDirectory.IPED_ROOT);
        if (root != null && (folder == null || !folder.isDirectory())) {
            File installed = new File(root, FFmpegLibs.TOOLS_FOLDER);
            if (installed.isDirectory()) {
                return installed;
            }
        }
        return folder;
    }

    private static List<String> getClasspathArgs(String classpath) throws IOException {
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

    /**
     * Gives each line the process prints to its standard error to a consumer, in a
     * thread that ends with it.
     */
    static void readStdErr(Process process, String threadName, Consumer<String> consumer) {
        InputStream err = process.getErrorStream();
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(err, CharsetUtil.NATIVE))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    consumer.accept(line);
                }
            } catch (IOException e) {
                // the helper ended
            }
        }, threadName);
        thread.setDaemon(true);
        thread.start();
    }
}
