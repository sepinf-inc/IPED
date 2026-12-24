package iped.viewers.mplayer;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.win32.W32APIOptions;

/**
 * Makes processes end with this application, also when it does not end
 * normally (killed, crashed): MPlayer does not end when the application that
 * controls it is gone, and keeps its memory.
 * <p>
 * On Windows they are put in a job object that ends them when it is closed,
 * which the system does when the application ends. On Linux they are started
 * by setpriv, which asks the system to kill them when the thread that started
 * them ends, as when the application ends.
 */
final class ChildProcesses {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChildProcesses.class);

    private static final List<String> SETPRIV = List.of("setpriv", "--pdeathsig", "KILL", "--");

    private ChildProcesses() {
    }

    /**
     * Functions of jobs, not in JNA's Kernel32.
     */
    private interface Jobs extends StdCallLibrary {

        Jobs INSTANCE = Native.load("kernel32", Jobs.class, W32APIOptions.DEFAULT_OPTIONS);

        WinNT.HANDLE CreateJobObject(Pointer attributes, String name);

        boolean SetInformationJobObject(WinNT.HANDLE job, int infoClass, Pointer info, int length);

        boolean AssignProcessToJobObject(WinNT.HANDLE job, WinNT.HANDLE process);
    }

    private static final int JOB_OBJECT_EXTENDED_LIMIT_INFORMATION = 9;

    private static final int JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x2000;

    /**
     * The job of this application on Windows, created when first needed: its
     * handle is never closed, the system does it when the application ends.
     */
    private static final class Job {

        static final WinNT.HANDLE HANDLE = create();

        private static WinNT.HANDLE create() {
            try {
                WinNT.HANDLE job = Jobs.INSTANCE.CreateJobObject(null, null);
                if (job == null) {
                    LOGGER.warn("Could not create a job for MPlayer: error {}", Kernel32.INSTANCE.GetLastError());
                    return null;
                }
                // JOBOBJECT_EXTENDED_LIMIT_INFORMATION, of which just LimitFlags is set: it
                // follows two 64-bit times, and the structure has 144 bytes in a 64-bit
                // process (112 in a 32-bit one)
                Memory info = new Memory(Native.POINTER_SIZE == 8 ? 144 : 112);
                info.clear();
                info.setInt(16, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE);
                if (!Jobs.INSTANCE.SetInformationJobObject(job, JOB_OBJECT_EXTENDED_LIMIT_INFORMATION, info,
                        (int) info.size())) {
                    LOGGER.warn("Could not set the job of MPlayer: error {}", Kernel32.INSTANCE.GetLastError());
                    Kernel32.INSTANCE.CloseHandle(job);
                    return null;
                }
                return job;
            } catch (LinkageError e) {
                LOGGER.warn("Could not create a job for MPlayer", e);
                return null;
            }
        }
    }

    /**
     * Whether setpriv can ask the system to kill a process when its parent ends
     * (util-linux 2.33 or later), found when first needed.
     */
    private static final class Setpriv {

        static final boolean WORKS = check();

        private static boolean check() {
            try {
                Process p = new ProcessBuilder(SETPRIV.get(0), SETPRIV.get(1), SETPRIV.get(2), SETPRIV.get(3), "true")
                        .redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                boolean works = p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
                if (!works) {
                    LOGGER.info("setpriv --pdeathsig does not work: MPlayer may outlive the application if it is killed");
                }
                return works;
            } catch (Exception e) {
                LOGGER.info("No setpriv: MPlayer may outlive the application if it is killed ({})", e.toString());
                return false;
            }
        }
    }

    /**
     * @return what must come before the command of a process for it to end with
     *         this application.
     */
    static List<String> getPrefix() {
        return Platform.isLinux() && Setpriv.WORKS ? SETPRIV : List.of();
    }

    /**
     * Makes a process just started end with this application.
     */
    static void adopt(Process process) {
        if (!Platform.isWindows() || Job.HANDLE == null) {
            return;
        }
        WinNT.HANDLE handle = Kernel32.INSTANCE.OpenProcess(WinNT.PROCESS_SET_QUOTA | WinNT.PROCESS_TERMINATE, false,
                (int) process.pid());
        if (handle == null) {
            LOGGER.warn("Could not open MPlayer {} to put it in its job: error {}", process.pid(),
                    Kernel32.INSTANCE.GetLastError());
            return;
        }
        try {
            if (!Jobs.INSTANCE.AssignProcessToJobObject(Job.HANDLE, handle)) {
                LOGGER.warn("Could not put MPlayer {} in its job: error {}", process.pid(),
                        Kernel32.INSTANCE.GetLastError());
            }
        } finally {
            Kernel32.INSTANCE.CloseHandle(handle);
        }
    }
}
