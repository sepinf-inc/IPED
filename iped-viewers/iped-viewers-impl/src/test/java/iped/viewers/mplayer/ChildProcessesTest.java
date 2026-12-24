package iped.viewers.mplayer;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.ProcessBuilder.Redirect;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.sun.jna.Platform;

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
