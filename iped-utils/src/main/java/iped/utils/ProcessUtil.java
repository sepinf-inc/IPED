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
import java.util.StringTokenizer;

public class ProcessUtil {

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
        String[] command = { "netstat", "-on" };
        try {
            Process netstat = Runtime.getRuntime().exec(command);

            StringBuilder conectionList = new StringBuilder();
            Reader reader = new InputStreamReader(netstat.getInputStream(), CharsetUtil.NATIVE);
            char[] buffer = new char[1024];
            for (int n = reader.read(buffer); n != -1; n = reader.read(buffer))
                conectionList.append(buffer, 0, n);
            reader.close();
            String[] conections = conectionList.toString().split("\n");
            int portIdx = 10000;
            String pid = null;
            for (String conection : conections) {
                int idx = conection.indexOf(":" + port);
                if (idx == -1 || idx > portIdx)
                    continue;
                String state = "ESTABLISHED";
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
        String[] command = { "netstat", "-anp" };
        try {
            Process netstat = Runtime.getRuntime().exec(command);

            StringBuilder conectionList = new StringBuilder();
            Reader reader = new InputStreamReader(netstat.getInputStream(), CharsetUtil.NATIVE);
            char[] buffer = new char[1024];
            for (int n = reader.read(buffer); n != -1; n = reader.read(buffer))
                conectionList.append(buffer, 0, n);
            reader.close();
            String[] conections = conectionList.toString().split("\n");
            String pid = null;
            for (String conection : conections) {
                if (conection.contains(":" + port) && conection.contains("/soffice.bin")) {
                    int idx = conection.indexOf("/soffice.bin");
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
        if (System.getProperty("os.name").startsWith("Windows"))
            return getPidWin(port);
        else
            return getPidLinux(port);
    }

    @Deprecated
    public static void killProcess(int port) {

        int pid = getPid(port);
        if (pid == 0)
            return;

        String[] command = { "taskkill", "/F", "/T", "/PID", Integer.toString(pid) };
        if (System.getProperty("os.name").startsWith("Linux")) {
            String[] cmd = { "kill", "-9", Integer.toString(pid) };
            command = cmd;
        }

        try {
            Process killer = Runtime.getRuntime().exec(command);
            int result = killer.waitFor();
            System.out.println("Killed pid " + pid + " exitValue: " + result);

        } catch (IOException e1) {
            e1.printStackTrace();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }

    private static int getPidWin(String name, String arg) {
        String[] command = { "wmic", "process", "where", "caption=\"" + name + "\"", "get",
                "name,commandline,processid" };
        try {
            Process netstat = Runtime.getRuntime().exec(command);

            StringBuilder conectionList = new StringBuilder();
            Reader reader = new InputStreamReader(netstat.getInputStream(), CharsetUtil.NATIVE);
            char[] buffer = new char[1024];
            for (int n = reader.read(buffer); n != -1; n = reader.read(buffer))
                conectionList.append(buffer, 0, n);
            reader.close();
            String[] conections = conectionList.toString().split("\n");
            String pid = null;
            for (String conection : conections) {
                if (conection.contains(name) && conection.contains(arg)) {
                    String[] strs = conection.trim().split(" ");
                    pid = strs[strs.length - 1];
                    return Integer.valueOf(pid);
                }
            }

        } catch (Exception e) {
        }

        return 0;

    }

    private static int getPidLinux(String name, String arg) {
        String[] command = { "ps", "ax" };
        try {
            Process netstat = Runtime.getRuntime().exec(command);

            StringBuilder conectionList = new StringBuilder();
            Reader reader = new InputStreamReader(netstat.getInputStream(), CharsetUtil.NATIVE);
            char[] buffer = new char[1024];
            for (int n = reader.read(buffer); n != -1; n = reader.read(buffer))
                conectionList.append(buffer, 0, n);
            reader.close();
            String[] conections = conectionList.toString().split("\n");
            String pid = null;
            for (String conection : conections) {
                if (conection.contains(name) && conection.contains(arg)) {
                    String[] strs = conection.trim().split(" ");
                    pid = strs[0];
                    return Integer.valueOf(pid);
                }
            }

        } catch (Exception e) {
        }

        return 0;
    }

    private static int getPid(String name, String arg) {
        if (System.getProperty("os.name").toLowerCase().startsWith("windows"))
            return getPidWin(name, arg);
        else
            return getPidLinux(name, arg);
    }

    public static void killProcess(String name, String arg) {

        int pid = getPid(name, arg);
        if (pid == 0) {
            return;
        }

        String[] command = { "taskkill", "/F", "/T", "/PID", Integer.toString(pid) };
        if (!System.getProperty("os.name").startsWith("Windows")) {
            String[] cmd = { "kill", "-9", Integer.toString(pid) };
            command = cmd;
        }

        try {
            Process killer = Runtime.getRuntime().exec(command);
            int result = killer.waitFor();
            System.out.println("Killed pid " + pid + " exitValue: " + result);

        } catch (IOException e1) {
            e1.printStackTrace();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }
}
