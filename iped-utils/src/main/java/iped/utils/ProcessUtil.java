/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 * 
 * This file is part of Indexador e Processador de Evidências Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.utils;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.List;
import java.util.StringTokenizer;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ProcessUtil {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProcessUtil.class);

    private static final int KILL_TIMEOUT_SECONDS = 10;

    /**
     * Timeout of quick commands whose result is just an exit code or a small
     * output, like the ones testing if an external tool is installed or reading its
     * version. Not for commands processing evidence content.
     * <p>
     * Long on purpose: these commands end in less than a second, but a tool taken
     * as missing is not used in the whole processing, so a slow start of a loaded
     * machine must not be confused with a command that never ends.
     */
    public static final long CHECK_TIMEOUT_MILLIS = 300_000;

    /**
     * Maximum number of characters kept from the output of those quick commands.
     */
    public static final int CHECK_MAX_OUTPUT = 1 << 20;

    /**
     * Splits a command line exactly like the deprecated
     * {@link Runtime#exec(String)} does: on whitespace (space, tab, new line,
     * carriage return and form feed), with no quoting support. Useful to replace
     * that method keeping the same behavior.
     */
    public static String[] splitCommand(String command) {
        StringTokenizer st = new StringTokenizer(command);
        String[] cmd = new String[st.countTokens()];
        for (int i = 0; st.hasMoreTokens(); i++) {
            cmd[i] = st.nextToken();
        }
        return cmd;
    }

    @Deprecated
    public static int getPidWin(int port) {
        String[] command = { "netstat", "-on" }; //$NON-NLS-1$ //$NON-NLS-2$
        try {
            Process netstat = Runtime.getRuntime().exec(command);

            StringBuilder conectionList = new StringBuilder();
            Reader reader = new InputStreamReader(netstat.getInputStream(), CharsetUtil.NATIVE);
            char[] buffer = new char[1024];
            for (int n = reader.read(buffer); n != -1; n = reader.read(buffer))
                conectionList.append(buffer, 0, n);
            reader.close();
            String[] conections = conectionList.toString().split("\n"); //$NON-NLS-1$
            int portIdx = 10000;
            String pid = null;
            for (String conection : conections) {
                int idx = conection.indexOf(":" + port); //$NON-NLS-1$
                if (idx == -1 || idx > portIdx)
                    continue;
                String state = "ESTABLISHED"; //$NON-NLS-1$
                int stateIdx = conection.indexOf(state);
                if (stateIdx == -1)
                    continue;
                portIdx = idx;
                idx = stateIdx + state.length();
                pid = conection.substring(idx).trim();
            }
            if (pid != null)
                return Integer.valueOf(pid);

        } catch (Exception e) {
        }

        return 0;

    }

    @Deprecated
    public static int getPidLinux(int port) {
        String[] command = { "netstat", "-anp" }; //$NON-NLS-1$ //$NON-NLS-2$
        try {
            Process netstat = Runtime.getRuntime().exec(command);

            StringBuilder conectionList = new StringBuilder();
            Reader reader = new InputStreamReader(netstat.getInputStream(), CharsetUtil.NATIVE);
            char[] buffer = new char[1024];
            for (int n = reader.read(buffer); n != -1; n = reader.read(buffer))
                conectionList.append(buffer, 0, n);
            reader.close();
            String[] conections = conectionList.toString().split("\n"); //$NON-NLS-1$
            String pid = null;
            for (String conection : conections) {
                if (conection.contains(":" + port) && conection.contains("/soffice.bin")) { //$NON-NLS-1$ //$NON-NLS-2$
                    int idx = conection.indexOf("/soffice.bin"); //$NON-NLS-1$
                    int idx2 = idx;
                    while (Character.isDigit(conection.charAt(--idx2)))
                        ;
                    pid = conection.substring(idx2 + 1, idx);
                }
            }
            if (pid != null)
                return Integer.valueOf(pid);

        } catch (Exception e) {
        }

        return 0;
    }

    @Deprecated
    public static int getPid(int port) {
        if (System.getProperty("os.name").startsWith("Windows")) //$NON-NLS-1$ //$NON-NLS-2$
            return getPidWin(port);
        else
            return getPidLinux(port);
    }

    @Deprecated
    public static void killProcess(int port) {

        int pid = getPid(port);
        if (pid == 0)
            return;

        String[] command = { "taskkill", "/F", "/T", "/PID", Integer.toString(pid) }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        if (System.getProperty("os.name").startsWith("Linux")) { //$NON-NLS-1$ //$NON-NLS-2$
            String[] cmd = { "kill", "-9", Integer.toString(pid) }; //$NON-NLS-1$ //$NON-NLS-2$
            command = cmd;
        }

        try {
            Process killer = Runtime.getRuntime().exec(command);
            int result = killer.waitFor();
            System.out.println("Killed pid " + pid + " exitValue: " + result); //$NON-NLS-1$ //$NON-NLS-2$

        } catch (IOException e1) {
            e1.printStackTrace();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }

    /**
     * Forcibly kills the processes started, directly or indirectly, by this JVM
     * whose executable file has the given name (e.g. "soffice.bin"), together with
     * their own descendants, and waits for them to exit.
     * <p>
     * It relies only on {@link ProcessHandle}, without external tools (like wmic,
     * which is no longer available in recent Windows 11 releases), and it never
     * touches processes started by other applications or other IPED instances.
     *
     * @param executableName
     *            Name of the executable file, without its path. It is compared
     *            ignoring case.
     * @return the number of matching processes found.
     */
    public static int killDescendants(String executableName) {
        List<ProcessHandle> targets = ProcessHandle.current().descendants()
                .filter(p -> p.info().command().map(c -> isExecutable(c, executableName)).orElse(false))
                .collect(Collectors.toList());
        for (ProcessHandle p : targets) {
            // Kill the whole process tree, as "taskkill /T" did before
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
        }
        for (ProcessHandle p : targets) {
            try {
                p.onExit().get(KILL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                LOGGER.info("Killed process {} (pid {})", executableName, p.pid());
            } catch (TimeoutException e) {
                LOGGER.warn("Process {} (pid {}) did not exit after being killed", executableName, p.pid());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException e) {
                LOGGER.warn("Error waiting for process {} (pid {}) to exit", executableName, p.pid(), e);
            }
        }
        return targets.size();
    }

    private static boolean isExecutable(String command, String executableName) {
        int pos = Math.max(command.lastIndexOf('/'), command.lastIndexOf('\\'));
        return command.substring(pos + 1).equalsIgnoreCase(executableName);
    }
}
