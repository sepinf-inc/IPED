package iped.app.ui.splash;

import java.io.File;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.ManagementFactory;

public class StartUpControl {
    public static final String ipedChildProcessPID = "iped.childProcessPID";

    public static int getCurrentProcessSize() {
        try {
            ClassLoadingMXBean cl = ManagementFactory.getClassLoadingMXBean();
            return (int) cl.getTotalLoadedClassCount();
        } catch (Exception e) {
            e.printStackTrace();
        }
        return 0;
    }

    public static File getTempFolder(File base) {
        return new File(base, "iped-start");
    }

    public static File getStartUpFile(File tmpFolder, long pid) {
        return new File(tmpFolder, pid + ".tmp");
    }
}
