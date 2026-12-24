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

import iped.io.URLUtil;
import iped.utils.CharsetUtil;
import iped.utils.ChildProcessArgs;
import iped.utils.JavaExecutable;
import iped.utils.JvmFlags;

/**
 * Command line of the helper JVMs that use the FFmpeg libraries, so that a
 * crash or a hang in them does not affect this process: {@link FFmpegServer},
 * which makes the video thumbs, and {@link PlayerServer}, which plays audio and
 * video. They are used through their standard input and output.
 */
final class FFmpegProcess {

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
        cmd.addAll(getClasspathArgs(classpath));
        cmd.add(main.getName());

        ProcessBuilder builder = new ProcessBuilder(cmd);
        builder.environment().putAll(env);
        return builder;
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
