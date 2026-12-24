package iped.viewers.mplayer;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Where MPlayer is, and how it is started.
 */
public final class MPlayerSetup {

    /**
     * MPlayer distributed for Windows, relative to the folder of the application.
     */
    public static final String WINDOWS_PATH = "tools/mplayer/mplayer.exe";

    /**
     * List of codecs distributed with it: the one that MPlayer has, and those of its
     * FFmpeg that it lacks.
     */
    public static final String CODECS_PATH = "tools/mplayer/codecs.conf";

    /**
     * Extra arguments given to MPlayer, separated by spaces, e.g. to choose another
     * video output.
     */
    public static final String ARGS_PROPERTY = "iped.mplayer.args";

    private static final boolean IS_WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT)
            .startsWith("windows");

    private final String executable;
    private final File home;
    private final boolean windows;
    private final List<String> extraArgs;
    private final File codecs;

    /**
     * @param home
     *            folder of the configuration of MPlayer, or null for its default.
     */
    MPlayerSetup(String executable, File home, boolean windows, List<String> extraArgs) {
        this(executable, home, windows, extraArgs, null);
    }

    /**
     * @param codecs
     *            a list with more codecs than that of MPlayer, or null.
     */
    MPlayerSetup(String executable, File home, boolean windows, List<String> extraArgs, File codecs) {
        this.executable = executable;
        this.home = home;
        this.windows = windows;
        this.extraArgs = Collections.unmodifiableList(new ArrayList<>(extraArgs));
        this.codecs = codecs;
    }

    /**
     * Finds MPlayer: on Windows, the one distributed in the folder of the
     * application; elsewhere, the one installed in the system.
     *
     * @return null if it is not found.
     */
    public static MPlayerSetup find(File appRoot) {
        List<String> extraArgs = new ArrayList<>();
        String args = System.getProperty(ARGS_PROPERTY);
        if (args != null) {
            for (String arg : args.trim().split("\\s+")) {
                if (!arg.isEmpty()) {
                    extraArgs.add(arg);
                }
            }
        }
        File codecs = findCodecs(appRoot);
        if (IS_WINDOWS) {
            File exe = appRoot == null ? null : new File(appRoot, WINDOWS_PATH);
            if (exe == null || !exe.isFile()) {
                return null;
            }
            // Its configuration, as with HOME set it would use another one (#3233)
            File home = new File(exe.getParentFile(), "mplayer");
            return new MPlayerSetup(exe.getAbsolutePath(), home.isDirectory() ? home : null, true, extraArgs,
                    codecs);
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(File.pathSeparator)) {
                File exe = new File(dir, "mplayer");
                if (!dir.isEmpty() && exe.isFile() && exe.canExecute()) {
                    return new MPlayerSetup(exe.getAbsolutePath(), null, false, extraArgs, codecs);
                }
            }
        }
        return null;
    }

    static File findCodecs(File appRoot) {
        File codecs = appRoot == null ? null : new File(appRoot, CODECS_PATH);
        return codecs != null && codecs.isFile() ? codecs : null;
    }

    public String getExecutable() {
        return executable;
    }

    /**
     * @return the folder of its configuration, or null for the default one.
     */
    public File getHome() {
        return home;
    }

    public boolean isWindows() {
        return windows;
    }

    public List<String> getExtraArgs() {
        return extraArgs;
    }

    /**
     * @return the list with more codecs than that of MPlayer, or null.
     */
    public File getCodecs() {
        return codecs;
    }
}
