package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.BufferedReader;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.ProcessBuilder.Redirect;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Test;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Advapi32;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;

public class ChildProcessesTest {

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", Platform.isWindows() ? "java.exe" : "java").toString();
    }

    /**
     * Starts a process as MPlayer is started, tells its id and waits.
     */
    public static final class Parent {
        public static void main(String[] args) throws Exception {
            List<String> command = new ArrayList<>(ChildProcesses.getPrefix());
            command.addAll(List.of(java(), "-cp", System.getProperty("java.class.path"), Sleeper.class.getName()));
            Process child = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(Redirect.DISCARD)
                    .start();
            ChildProcesses.adopt(child);
            System.out.println(child.pid());
            System.out.flush();
            Thread.sleep(120_000);
        }
    }

    public static final class Sleeper {
        public static void main(String[] args) throws Exception {
            Thread.sleep(120_000);
        }
    }

    /**
     * Once told to go on, takes the MB given, 16 at a time, and tells how many it
     * got.
     */
    public static final class Hog {
        public static void main(String[] args) throws Exception {
            System.out.println("ready");
            System.in.read();
            List<ByteBuffer> taken = new ArrayList<>();
            int most = Integer.parseInt(args[0]);
            try {
                while (taken.size() * 16 < most) {
                    ByteBuffer block = ByteBuffer.allocateDirect(16 << 20);
                    for (int i = 0; i < block.capacity(); i += 4096) {
                        block.put(i, (byte) 1);
                    }
                    taken.add(block);
                    // Written at once: without memory it may end in any moment
                    System.out.println(taken.size() * 16);
                }
            } catch (OutOfMemoryError e) {
                Runtime.getRuntime().halt(1);
            }
        }
    }

    /**
     * Once told to go on, starts another process, and tells if it could.
     */
    public static final class Starter {
        public static void main(String[] args) throws Exception {
            System.out.println("ready");
            System.in.read();
            try {
                new ProcessBuilder(java(), "-version").redirectErrorStream(true).redirectOutput(Redirect.DISCARD)
                        .start().waitFor();
                System.out.println("started");
            } catch (IOException e) {
                System.out.println("refused");
            }
        }
    }

    /**
     * Once told to go on, tries to change a file and to write another one in its
     * folder, and tells what it could do.
     */
    public static final class Writer {
        public static void main(String[] args) throws Exception {
            System.out.println("ready");
            System.in.read();
            Path file = Path.of(args[0]);
            StringBuilder done = new StringBuilder(Files.readString(file));
            try {
                Files.writeString(file, "changed");
                done.append(", changed");
            } catch (IOException e) {
                done.append(", not changed");
            }
            try {
                Files.writeString(file.resolveSibling("new"), "new");
                done.append(", written");
            } catch (IOException e) {
                done.append(", not written");
            }
            System.out.println(done);
        }
    }

    /**
     * Once told to go on, writes in a pipe, and tells if it could.
     */
    public static final class PipeWriter {
        public static void main(String[] args) throws Exception {
            System.out.println("ready");
            System.in.read();
            try (FileOutputStream out = new FileOutputStream(args[0])) {
                out.write("frame".getBytes(StandardCharsets.UTF_8));
                System.out.println("written");
            } catch (IOException e) {
                System.out.println("refused");
            }
        }
    }

    @After
    public void restoreProperties() {
        System.clearProperty(ChildProcesses.MAX_MEMORY_PROPERTY);
        System.clearProperty(ChildProcesses.LOW_RIGHTS_PROPERTY);
    }

    /**
     * Starts a class as MPlayer is started, and tells it to go on when it is under
     * control.
     *
     * @return the last line it printed, or null.
     */
    private static String run(long[] reachedLimit, Class<?> main, String... args) throws Exception {
        return run(new boolean[0], reachedLimit, main, args);
    }

    /**
     * @param opening
     *            what is told about a file being opened before it goes on.
     */
    private static String run(boolean[] opening, long[] reachedLimit, Class<?> main, String... args) throws Exception {
        List<String> command = new ArrayList<>(ChildProcesses.getPrefix());
        command.addAll(List.of(java(), "-Xmx32m", "-XX:MaxDirectMemorySize=2g", "-XX:+UseSerialGC", "-cp",
                System.getProperty("java.class.path"), main.getName()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectError(Redirect.DISCARD).start();
        ChildProcesses.Child child = ChildProcesses.adopt(process);
        try {
            assertEquals(0, child.getMemoryLimitReached());
            String last = null;
            try (BufferedReader out = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                assertEquals("ready", out.readLine());
                for (boolean value : opening) {
                    child.setOpening(value);
                }
                process.getOutputStream().write('\n');
                process.getOutputStream().close();
                String line;
                while ((line = out.readLine()) != null) {
                    last = line;
                }
            }
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            reachedLimit[0] = child.getMemoryLimitReached();
            child.close();
            // Known after it is closed too, but not taken as of another file
            assertEquals(reachedLimit[0], child.getMemoryLimitReached());
            child.setOpening(true);
            assertEquals(0, child.getMemoryLimitReached());
            return last;
        } finally {
            process.destroyForcibly();
            child.close();
        }
    }

    @Test
    public void testMemoryLimit() throws Exception {
        assumeTrue(Platform.isWindows() || Platform.isLinux() && String.join(" ", ChildProcesses.getPrefix())
                .contains("prlimit"));
        long[] reached = new long[1];
        // The limit is read once on Linux, where it is given in the command
        long limit = Platform.isWindows() ? 400 : ChildProcesses.getMaxMemory();
        System.setProperty(ChildProcesses.MAX_MEMORY_PROPERTY, String.valueOf(limit));
        assertEquals("160", run(reached, Hog.class, "160"));
        assertEquals(0, reached[0]);
        if (Platform.isWindows()) {
            int taken = Integer.parseInt(run(reached, Hog.class, "1600"));
            assertTrue("Took " + taken + " MB", taken < limit);
            assertEquals(limit, reached[0]);
        }
    }

    /**
     * Less memory is allowed while a file is opened.
     */
    @Test
    public void testMemoryLimitOpening() throws Exception {
        assumeTrue(Platform.isWindows() || Platform.isLinux() && String.join(" ", ChildProcesses.getPrefix())
                .contains("prlimit"));
        if (Platform.isWindows()) {
            System.setProperty(ChildProcesses.MAX_MEMORY_PROPERTY, "4000");
        }
        long[] reached = new long[1];
        assertEquals("1920", run(reached, Hog.class, "1920"));
        assertEquals(0, reached[0]);
        int taken = Integer.parseInt(run(new boolean[] { true }, reached, Hog.class, "1920"));
        assertTrue("Took " + taken + " MB", taken < ChildProcesses.OPENING_MAX_MEMORY);
        // Not told by Linux
        assertEquals(Platform.isWindows() ? ChildProcesses.OPENING_MAX_MEMORY : 0, reached[0]);
        // It was opened
        assertEquals("1920", run(new boolean[] { true, false }, reached, Hog.class, "1920"));
        assertEquals(0, reached[0]);
    }

    @Test
    public void testNoMemoryLimit() throws Exception {
        assumeTrue(Platform.isWindows());
        System.setProperty(ChildProcesses.MAX_MEMORY_PROPERTY, "0");
        long[] reached = new long[1];
        assertEquals("480", run(reached, Hog.class, "480"));
        assertEquals(0, reached[0]);
    }

    @Test
    public void testDefaultMemoryLimit() {
        // In MB: half of the memory of the computer, but not too little nor too much
        assertEquals(1024, ChildProcesses.getDefaultMaxMemory(1000));
        assertEquals(4000, ChildProcesses.getDefaultMaxMemory(8000));
        assertEquals(6144, ChildProcesses.getDefaultMaxMemory(64000));
        long limit = ChildProcesses.getMaxMemory();
        assertTrue(String.valueOf(limit), limit >= 1024 && limit <= 6144);
    }

    @Test
    public void testStartsNoProcess() throws Exception {
        assumeTrue(Platform.isWindows());
        assertEquals("refused", run(new long[1], Starter.class));
    }

    /**
     * What a file that takes over a decoder could do.
     */
    @Test
    public void testChangesNothing() throws Exception {
        assumeTrue(Platform.isWindows());
        Path folder = Files.createTempDirectory("iped-rights");
        Path file = Files.writeString(folder.resolve("file"), "read");
        try {
            int[] privileges = new int[1];
            assertEquals("read, not changed, not written", runWithLowRights(Writer.class, file.toString(), privileges));
            // Those of an administrator would let it change what it wants
            assertEquals(1, privileges[0]);
            assertEquals("read", Files.readString(file));
            // The test works: with the rights of the user it can
            System.setProperty(ChildProcesses.LOW_RIGHTS_PROPERTY, "false");
            assertEquals("read, changed, written", runWithLowRights(Writer.class, file.toString(), privileges));
            assertTrue(String.valueOf(privileges[0]), privileges[0] > 1);
        } finally {
            Files.deleteIfExists(folder.resolve("new"));
            Files.deleteIfExists(file);
            Files.deleteIfExists(folder);
        }
    }

    /**
     * MPlayer gives a frame through a pipe.
     */
    @Test
    public void testPipe() throws Exception {
        assumeTrue(Platform.isWindows());
        assertEquals("written frame", writeInPipe(ChildProcesses.getPipeSecurity()));
        assertEquals("written frame", writeInPipe(ChildProcesses.getPipeSecurity()));
        // The test works: it can't in a usual one
        assertEquals("refused ", writeInPipe(null));
    }

    private static String writeInPipe(WinBase.SECURITY_ATTRIBUTES security) throws Exception {
        String path = "\\\\.\\pipe\\iped-test-" + UUID.randomUUID();
        WinNT.HANDLE pipe = Kernel32.INSTANCE.CreateNamedPipe(path, WinBase.PIPE_ACCESS_INBOUND,
                WinBase.PIPE_TYPE_BYTE | WinBase.PIPE_READMODE_BYTE | WinBase.PIPE_WAIT, 1, 0, 4096, 0, security);
        assertFalse(WinBase.INVALID_HANDLE_VALUE.equals(pipe));
        try {
            String told = runWithLowRights(PipeWriter.class, path, new int[1]);
            byte[] data = new byte[100];
            IntByReference count = new IntByReference();
            Kernel32.INSTANCE.ReadFile(pipe, data, data.length, count, null);
            return told + " " + new String(data, 0, count.getValue(), StandardCharsets.UTF_8);
        } finally {
            Kernel32.INSTANCE.CloseHandle(pipe);
        }
    }

    /**
     * Starts a class as MPlayer is started.
     */
    private static String runWithLowRights(Class<?> main, String arg, int[] privileges) throws Exception {
        Process process = new ProcessBuilder(java(), "-cp", System.getProperty("java.class.path"), main.getName(), arg)
                .redirectError(Redirect.DISCARD).start();
        ChildProcesses.Child child = ChildProcesses.adopt(process);
        try (BufferedReader out = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            assertEquals("ready", out.readLine());
            child.started();
            privileges[0] = countPrivileges(process.pid());
            process.getOutputStream().write('\n');
            process.getOutputStream().close();
            return out.readLine();
        } finally {
            process.destroyForcibly();
            child.close();
        }
    }

    private static int countPrivileges(long pid) {
        WinNT.HANDLE handle = Kernel32.INSTANCE.OpenProcess(WinNT.PROCESS_QUERY_INFORMATION, false, (int) pid);
        WinNT.HANDLEByReference token = new WinNT.HANDLEByReference();
        try {
            assertTrue(Advapi32.INSTANCE.OpenProcessToken(handle, WinNT.TOKEN_QUERY, token));
            WinNT.TOKEN_PRIVILEGES privileges = new WinNT.TOKEN_PRIVILEGES(100);
            assertTrue(Advapi32.INSTANCE.GetTokenInformation(token.getValue(),
                    WinNT.TOKEN_INFORMATION_CLASS.TokenPrivileges, privileges, privileges.size(),
                    new IntByReference()));
            return privileges.PrivilegeCount.intValue();
        } finally {
            Kernel32.INSTANCE.CloseHandle(token.getValue());
            Kernel32.INSTANCE.CloseHandle(handle);
        }
    }

    private static boolean isAlive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    /**
     * The application is killed, so it can't end its processes itself: the system
     * must.
     */
    @Test
    public void testChildEndsWithKilledParent() throws Exception {
        assumeTrue(Platform.isWindows() || Platform.isLinux() && !ChildProcesses.getPrefix().isEmpty());
        Process parent = new ProcessBuilder(java(), "-cp", System.getProperty("java.class.path"),
                Parent.class.getName()).redirectError(Redirect.DISCARD).start();
        long pid = -1;
        try {
            BufferedReader out = new BufferedReader(
                    new InputStreamReader(parent.getInputStream(), StandardCharsets.UTF_8));
            pid = Long.parseLong(out.readLine().trim());
            assertTrue(isAlive(pid));
            // As the task manager or kill -9 do: no shutdown hook runs
            parent.destroyForcibly().waitFor();
            long end = System.nanoTime() + 10_000_000_000L;
            while (isAlive(pid) && System.nanoTime() < end) {
                Thread.sleep(50);
            }
            assertFalse("The child outlived its killed parent", isAlive(pid));
        } finally {
            parent.destroyForcibly();
            if (pid > 0) {
                ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
            }
        }
    }
}
