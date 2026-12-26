package iped.viewers.mplayer;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Advapi32;
import com.sun.jna.platform.win32.BaseTSD.ULONG_PTRByReference;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.win32.W32APIOptions;
import com.sun.management.OperatingSystemMXBean;

/**
 * Keeps the processes of MPlayer under control:
 * <ul>
 * <li>they end with this application, also when it does not end normally
 * (killed, crashed): MPlayer does not end when the application that controls it
 * is gone, and keeps its memory;
 * <li>their memory is limited: a few bytes of a damaged or crafted file can
 * make the FFmpeg inside MPlayer ask for more than the computer has. From the
 * limit on its allocations fail, so just that file is lost;
 * <li>they can't start other processes, which MPlayer never needs (Windows);
 * <li>they can't change files, settings and other programs of the user
 * (Windows), as the parts of web browsers that read what comes from the
 * network: what a crafted file could do if it took over a decoder. Files on
 * other computers are not protected by this.
 * </ul>
 * On Windows each one is put in a job object of its own, with those limits,
 * which ends it when it is closed: the system does it when the application
 * ends. On Linux they are started by setpriv, which asks the system to kill
 * them when the thread that started them ends, as when the application ends,
 * and by prlimit, which limits their memory. What is missing is not used.
 */
final class ChildProcesses {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChildProcesses.class);

    /**
     * System property with the most memory that each MPlayer may use, in MB, or 0
     * for no limit.
     */
    static final String MAX_MEMORY_PROPERTY = "iped.mplayer.maxMemory";

    /**
     * System property that lets MPlayer have all the rights of the user if it is
     * "false", in case it does not work without them in a computer.
     */
    static final String LOW_RIGHTS_PROPERTY = "iped.mplayer.lowRights";

    /**
     * Most memory of each MPlayer, in MB, if the property is not set and the
     * computer has at least twice as much. 8K videos of 10 bits take up to 4.2 GB
     * with 16 decoding threads.
     */
    private static final long DEFAULT_MAX_MEMORY = 6144;

    /**
     * Least of the default limit, in MB, for computers with little memory.
     */
    private static final long MIN_DEFAULT_MEMORY = 1024;

    /**
     * Most memory of an MPlayer that is opening a file, in MB. Most of the files
     * made to take the memory do it then, with the tables that they say to have:
     * those of healthy ones take at most 200 MB, and the first pictures of an 8K
     * video, which are read to know it, as much.
     */
    static final long OPENING_MAX_MEMORY = 1536;

    private ChildProcesses() {
    }

    /**
     * @return the most memory that each MPlayer may use, in MB, or 0 for no limit.
     */
    static long getMaxMemory() {
        Long value = Long.getLong(MAX_MEMORY_PROPERTY);
        if (value != null) {
            return Math.max(0, value);
        }
        long total = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class).getTotalMemorySize() >> 20;
        return getDefaultMaxMemory(total);
    }

    /**
     * @param total
     *            memory of the computer, in MB.
     */
    static long getDefaultMaxMemory(long total) {
        return Math.max(MIN_DEFAULT_MEMORY, Math.min(DEFAULT_MAX_MEMORY, total / 2));
    }

    /**
     * What controls a process while it runs.
     */
    interface Child {

        /**
         * To be called once the process started, and before it gets a file: from now on
         * it can't change anything (Windows). While it is loaded it needs all its rights
         * to connect to the desktop.
         */
        void started();

        /**
         * Tells that a file is being opened, for which less memory is allowed, or that
         * it was.
         */
        void setOpening(boolean opening);

        /**
         * @return the limit, in MB, for which the process was refused memory since the
         *         last file started to be opened, or 0 if it was not. It may have gone
         *         on without that memory.
         */
        long getMemoryLimitReached();

        /**
         * Frees what controls it, after it ended: before, it would be ended.
         */
        void close();
    }

    private static final Child NOT_CONTROLLED = new Child() {

        @Override
        public void started() {
            // Nothing
        }

        @Override
        public void setOpening(boolean opening) {
            // Nothing
        }

        @Override
        public long getMemoryLimitReached() {
            return 0;
        }

        @Override
        public void close() {
            // Nothing
        }
    };

    /**
     * Functions of jobs, not in JNA's Kernel32.
     */
    private interface Jobs extends StdCallLibrary {

        Jobs INSTANCE = Native.load("kernel32", Jobs.class, W32APIOptions.DEFAULT_OPTIONS);

        WinNT.HANDLE CreateJobObject(Pointer attributes, String name);

        boolean SetInformationJobObject(WinNT.HANDLE job, int infoClass, Pointer info, int length);

        boolean AssignProcessToJobObject(WinNT.HANDLE job, WinNT.HANDLE process);
    }

    /**
     * Functions of access tokens, not in JNA's Advapi32 or not with these types.
     */
    private interface Tokens extends StdCallLibrary {

        Tokens INSTANCE = Native.load("advapi32", Tokens.class, W32APIOptions.DEFAULT_OPTIONS);

        boolean GetTokenInformation(WinNT.HANDLE token, int infoClass, Pointer info, int length, IntByReference size);

        boolean SetTokenInformation(WinNT.HANDLE token, int infoClass, Pointer info, int length);

        boolean AdjustTokenPrivileges(WinNT.HANDLE token, boolean disableAll, Pointer privileges, int length,
                Pointer previous, Pointer previousLength);

        boolean ConvertStringSecurityDescriptorToSecurityDescriptor(String text, int revision,
                PointerByReference descriptor, IntByReference size);
    }

    /**
     * Who may use a pipe in which MPlayer writes, and its low level: with the usual
     * one MPlayer, which has low rights, could not open it. Kept while the
     * application runs.
     */
    private static final class PipeSecurity {

        // The user, as its owner, and the system
        private static final String TEXT = "D:(A;;GA;;;OW)(A;;GA;;;SY)S:(ML;;NW;;;LW)";

        static final WinBase.SECURITY_ATTRIBUTES ATTRIBUTES = create();

        private static WinBase.SECURITY_ATTRIBUTES create() {
            PointerByReference descriptor = new PointerByReference();
            check(Tokens.INSTANCE.ConvertStringSecurityDescriptorToSecurityDescriptor(TEXT, 1, descriptor, null),
                    "create the security of a pipe");
            WinBase.SECURITY_ATTRIBUTES attributes = new WinBase.SECURITY_ATTRIBUTES();
            attributes.lpSecurityDescriptor = descriptor.getValue();
            attributes.write();
            return attributes;
        }
    }

    /**
     * @return with what a pipe of Windows must be created for MPlayer to write in
     * it.
     */
    static WinBase.SECURITY_ATTRIBUTES getPipeSecurity() {
        return PipeSecurity.ATTRIBUTES;
    }

    /**
     * The access token of a process of Windows, which has its rights.
     */
    private static final class Token implements AutoCloseable {

        private static final int TOKEN_PRIVILEGES = 3;
        private static final int TOKEN_INTEGRITY_LEVEL = 25;
        private static final int SE_GROUP_INTEGRITY = 0x20;

        // S-1-16-4096: what has the usual level (medium) can't be changed from it
        private static final byte[] LOW_LEVEL = { 1, 1, 0, 0, 0, 0, 0, 16, 0, 16, 0, 0 };

        // The one to pass through folders that the user can't list, which all have
        private static final long SE_CHANGE_NOTIFY = 23;

        private final WinNT.HANDLE handle;

        Token(long pid) {
            WinNT.HANDLE process = check(
                    Kernel32.INSTANCE.OpenProcess(WinNT.PROCESS_QUERY_INFORMATION, false, (int) pid), "open MPlayer");
            try {
                WinNT.HANDLEByReference token = new WinNT.HANDLEByReference();
                check(Advapi32.INSTANCE.OpenProcessToken(process,
                        WinNT.TOKEN_QUERY | WinNT.TOKEN_ADJUST_DEFAULT | WinNT.TOKEN_ADJUST_PRIVILEGES, token),
                        "open the token of MPlayer");
                handle = token.getValue();
            } finally {
                Kernel32.INSTANCE.CloseHandle(process);
            }
        }

        void setLowLevel() {
            // TOKEN_MANDATORY_LABEL: address of the level, and attributes
            Memory label = new Memory(2L * Native.POINTER_SIZE + LOW_LEVEL.length);
            label.clear();
            label.write(2L * Native.POINTER_SIZE, LOW_LEVEL, 0, LOW_LEVEL.length);
            label.setPointer(0, label.share(2L * Native.POINTER_SIZE));
            label.setInt(Native.POINTER_SIZE, SE_GROUP_INTEGRITY);
            check(Tokens.INSTANCE.SetTokenInformation(handle, TOKEN_INTEGRITY_LEVEL, label, (int) label.size()),
                    "lower the integrity level of MPlayer");
        }

        /**
         * Those of an administrator would let it change what it wants.
         */
        void removePrivileges() {
            // TOKEN_PRIVILEGES: how many, and 12 bytes for each one: its number and
            // attributes
            Memory privileges = new Memory(4 + 12 * 100);
            check(Tokens.INSTANCE.GetTokenInformation(handle, TOKEN_PRIVILEGES, privileges, (int) privileges.size(),
                    new IntByReference()), "read the privileges of MPlayer");
            for (int i = 0; i < privileges.getInt(0); i++) {
                long at = 4 + 12L * i;
                long number = privileges.getInt(at) & 0xFFFFFFFFL | (long) privileges.getInt(at + 4) << 32;
                if (number != SE_CHANGE_NOTIFY) {
                    privileges.setInt(at + 8, WinNT.SE_PRIVILEGE_REMOVED);
                }
            }
            check(Tokens.INSTANCE.AdjustTokenPrivileges(handle, false, privileges, 0, null, null),
                    "remove the privileges of MPlayer");
        }

        @Override
        public void close() {
            Kernel32.INSTANCE.CloseHandle(handle);
        }
    }

    private static <T> T check(T result, String what) {
        if (result == null || Boolean.FALSE.equals(result)) {
            throw new IllegalStateException("Could not " + what + ": error " + Kernel32.INSTANCE.GetLastError());
        }
        return result;
    }

    /**
     * A job object of Windows with a process.
     */
    private static final class Job implements Child {

        private static final int JOB_OBJECT_ASSOCIATE_COMPLETION_PORT_INFORMATION = 7;
        private static final int JOB_OBJECT_EXTENDED_LIMIT_INFORMATION = 9;

        private static final int JOB_OBJECT_LIMIT_ACTIVE_PROCESS = 0x8;
        private static final int JOB_OBJECT_LIMIT_PROCESS_MEMORY = 0x100;
        // It ends at once if it crashes, without a dialog nor a report of Windows
        private static final int JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION = 0x400;
        private static final int JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x2000;

        private static final int JOB_OBJECT_MSG_PROCESS_MEMORY_LIMIT = 9;

        private final long maxMemory;
        private WinNT.HANDLE job;
        // Where the system tells what happens in the job, asked when it is needed
        private WinNT.HANDLE port;
        private long pid;
        // The limit now, in MB, and the one for which memory was refused
        private long limit;
        private long limitReached;

        /**
         * @param maxMemory
         *            in MB, or 0.
         */
        Job(long maxMemory) {
            this.maxMemory = maxMemory;
            job = check(Jobs.INSTANCE.CreateJobObject(null, null), "create a job");
            try {
                setLimits(maxMemory);
                port = check(Kernel32.INSTANCE.CreateIoCompletionPort(WinBase.INVALID_HANDLE_VALUE, null, null, 1),
                        "create a completion port");
                // JOBOBJECT_ASSOCIATE_COMPLETION_PORT: a key, not used, and the port
                Memory association = new Memory(2L * Native.POINTER_SIZE);
                association.clear();
                association.setPointer(Native.POINTER_SIZE, port.getPointer());
                check(Jobs.INSTANCE.SetInformationJobObject(job, JOB_OBJECT_ASSOCIATE_COMPLETION_PORT_INFORMATION,
                        association, (int) association.size()), "set the port of a job");
            } catch (IllegalStateException e) {
                close();
                throw e;
            }
        }

        private void setLimits(long memory) {
            // JOBOBJECT_EXTENDED_LIMIT_INFORMATION: two 64-bit times, the flags, two sizes
            // of the working set, the number of processes, ..., 48 bytes of counters, and
            // the limit of memory of a process. It has 144 bytes in a 64-bit process and
            // 112 in a 32-bit one
            boolean is64 = Native.POINTER_SIZE == 8;
            Memory info = new Memory(is64 ? 144 : 112);
            info.clear();
            int flags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION
                    | JOB_OBJECT_LIMIT_ACTIVE_PROCESS;
            info.setInt(is64 ? 40 : 28, 1);
            if (memory > 0 && (is64 || memory < 4096)) {
                flags |= JOB_OBJECT_LIMIT_PROCESS_MEMORY;
                if (is64) {
                    info.setLong(112, memory << 20);
                } else {
                    info.setInt(96, (int) (memory << 20));
                }
            }
            info.setInt(16, flags);
            check(Jobs.INSTANCE.SetInformationJobObject(job, JOB_OBJECT_EXTENDED_LIMIT_INFORMATION, info,
                    (int) info.size()), "set the limits of a job");
            limit = memory;
        }

        @Override
        public void started() {
            if ("false".equals(System.getProperty(LOW_RIGHTS_PROPERTY))) {
                return;
            }
            try (Token token = new Token(pid)) {
                token.removePrivileges();
                token.setLowLevel();
            } catch (IllegalStateException | LinkageError e) {
                LOGGER.warn("MPlayer {} has the rights of the user: {}", pid, e.toString());
            }
        }

        @Override
        public synchronized void setOpening(boolean opening) {
            // What was refused until now was so with the limit until now
            getMemoryLimitReached();
            if (opening) {
                limitReached = 0;
            }
            if (job != null && maxMemory > 0) {
                try {
                    setLimits(opening ? Math.min(OPENING_MAX_MEMORY, maxMemory) : maxMemory);
                } catch (IllegalStateException e) {
                    LOGGER.warn("The memory limit of MPlayer was not changed: {}", e.toString());
                }
            }
        }

        void add(long pid) {
            WinNT.HANDLE process = check(Kernel32.INSTANCE
                    .OpenProcess(WinNT.PROCESS_SET_QUOTA | WinNT.PROCESS_TERMINATE, false, (int) pid), "open MPlayer");
            try {
                check(Jobs.INSTANCE.AssignProcessToJobObject(job, process), "put MPlayer in its job");
            } finally {
                Kernel32.INSTANCE.CloseHandle(process);
            }
        }

        @Override
        public synchronized long getMemoryLimitReached() {
            IntByReference message = new IntByReference();
            ULONG_PTRByReference key = new ULONG_PTRByReference();
            PointerByReference process = new PointerByReference();
            while (port != null && Kernel32.INSTANCE.GetQueuedCompletionStatus(port, message, key, process, 0)) {
                if (message.getValue() == JOB_OBJECT_MSG_PROCESS_MEMORY_LIMIT) {
                    limitReached = limit;
                }
            }
            return limitReached;
        }

        @Override
        public synchronized void close() {
            if (port != null) {
                getMemoryLimitReached();
                Kernel32.INSTANCE.CloseHandle(port);
                port = null;
            }
            if (job != null) {
                Kernel32.INSTANCE.CloseHandle(job);
                job = null;
            }
        }
    }

    /**
     * The programs of util-linux that control a process on Linux, those that work,
     * found when first needed.
     */
    private static final class LinuxTools {

        // Kill it when its parent ends (since util-linux 2.33), and never give it more
        // privileges than it has
        static final List<String> SETPRIV = findWorking(
                List.of("setpriv", "--no-new-privs", "--pdeathsig", "KILL", "--"),
                List.of("setpriv", "--pdeathsig", "KILL", "--"));

        // The private memory it may write, not the libraries and the memory of the
        // video card that it maps; and no core dump
        static final List<String> PRLIMIT = getMaxMemory() == 0 ? List.of()
                : findWorking(List.of("prlimit", "--data=" + (getMaxMemory() << 20), "--core=0"));

        static {
            if (SETPRIV.isEmpty()) {
                LOGGER.info("No setpriv --pdeathsig: MPlayer may outlive the application if it is killed");
            }
            if (PRLIMIT.isEmpty() && getMaxMemory() > 0) {
                LOGGER.info("No prlimit: the memory of MPlayer is not limited");
            }
        }

        /**
         * @return the first of the commands that starts another one, or an empty one.
         */
        @SafeVarargs
        private static List<String> findWorking(List<String>... commands) {
            for (List<String> command : commands) {
                try {
                    List<String> test = new ArrayList<>(command);
                    test.add("true");
                    Process p = new ProcessBuilder(test).redirectErrorStream(true).start();
                    p.getInputStream().readAllBytes();
                    if (p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0) {
                        return command;
                    }
                } catch (Exception e) {
                    LOGGER.debug("{} does not work: {}", command.get(0), e.toString());
                }
            }
            return List.of();
        }
    }

    /**
     * Functions of the C library of Linux, not in JNA.
     */
    private interface LibC extends Library {

        LibC INSTANCE = Native.load("c", LibC.class);

        int prlimit(int pid, int resource, long[] limits, long[] previous);
    }

    /**
     * A process of Linux started by prlimit, whose limit of memory is changed while
     * it runs. That it was reached is not told by the system.
     */
    private static final class Limited implements Child {

        private static final int RLIMIT_DATA = 2;

        private final int pid;
        private final long maxMemory;
        private boolean opening;
        private boolean closed;

        Limited(int pid, long maxMemory) {
            this.pid = pid;
            this.maxMemory = maxMemory;
        }

        @Override
        public synchronized void started() {
            // Before, prlimit could still set its own one
            setLimit();
        }

        @Override
        public synchronized void setOpening(boolean value) {
            opening = value;
            setLimit();
        }

        private void setLimit() {
            if (closed) {
                return;
            }
            long memory = opening ? Math.min(OPENING_MAX_MEMORY, maxMemory) : maxMemory;
            try {
                // The one that counts, and up to where it may be raised
                if (LibC.INSTANCE.prlimit(pid, RLIMIT_DATA, new long[] { memory << 20, maxMemory << 20 }, null) != 0) {
                    LOGGER.debug("The memory limit of MPlayer {} was not changed", pid);
                }
            } catch (LinkageError e) {
                LOGGER.debug("The memory limit of MPlayer can't be changed: {}", e.toString());
            }
        }

        @Override
        public long getMemoryLimitReached() {
            return 0;
        }

        @Override
        public synchronized void close() {
            // Its number may be given to another process
            closed = true;
        }
    }

    /**
     * @return what must come before the command of a process for it to end with
     *         this application, and to have its memory limited.
     */
    static List<String> getPrefix() {
        if (!Platform.isLinux()) {
            return List.of();
        }
        List<String> prefix = new ArrayList<>(LinuxTools.SETPRIV);
        prefix.addAll(LinuxTools.PRLIMIT);
        return prefix;
    }

    /**
     * Makes a process just started end with this application, and limits it.
     *
     * @return what controls it, to be closed when it ends.
     */
    static Child adopt(Process process) {
        if (Platform.isLinux() && Platform.is64Bit() && !LinuxTools.PRLIMIT.isEmpty()) {
            return new Limited((int) process.pid(), getMaxMemory());
        }
        if (!Platform.isWindows()) {
            return NOT_CONTROLLED;
        }
        Job job = null;
        try {
            job = new Job(getMaxMemory());
            job.add(process.pid());
            job.pid = process.pid();
            return job;
        } catch (IllegalStateException | LinkageError e) {
            LOGGER.warn("MPlayer {} is not limited, and may outlive the application: {}", process.pid(), e.toString());
            if (job != null) {
                job.close();
            }
            return NOT_CONTROLLED;
        }
    }
}
