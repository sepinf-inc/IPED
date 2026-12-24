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

    /**
     * @param home
     *            folder of the configuration of MPlayer, or null for its default.
     */
    MPlayerSetup(String executable, File home, boolean windows, List<String> extraArgs) {
        this.executable = executable;
        this.home = home;
        this.windows = windows;
        this.extraArgs = Collections.unmodifiableList(new ArrayList<>(extraArgs));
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
        if (IS_WINDOWS) {
            File exe = appRoot == null ? null : new File(appRoot, WINDOWS_PATH);
            if (exe == null || !exe.isFile()) {
                return null;
            }
            // Its configuration, as with HOME set it would use another one (#3233)
            File home = new File(exe.getParentFile(), "mplayer");
            return new MPlayerSetup(exe.getAbsolutePath(), home.isDirectory() ? home : null, true, extraArgs);
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(File.pathSeparator)) {
                File exe = new File(dir, "mplayer");
                if (!dir.isEmpty() && exe.isFile() && exe.canExecute()) {
                    return new MPlayerSetup(exe.getAbsolutePath(), null, false, extraArgs);
                }
            }
        }
        return null;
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
}
