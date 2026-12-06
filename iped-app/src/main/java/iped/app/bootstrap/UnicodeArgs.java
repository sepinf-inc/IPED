package iped.app.bootstrap;

import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.function.Supplier;

import iped.utils.ChildProcessArgs;

/**
 * Keeps command line arguments with any Unicode character intact.
 * <p>
 * On Windows, java.exe converts the arguments to the ANSI code page: characters
 * it cannot represent become '?', and unquoted arguments with '?' or '*' are
 * then expanded as file name wildcards. IPED's native launchers (iped.exe,
 * IPED-SearchApp.exe) also convert their arguments before starting Java. So
 * evidence paths, output folders, passwords... with, for instance, Chinese or
 * Cyrillic characters in a western Windows would be lost.
 * <p>
 * {@link #recoverWindowsArgs} reads the original arguments from the operating
 * system. {@link Bootstrap} passes them to the processing JVM in an ASCII only
 * form with {@link ChildProcessArgs}, as the other launchers of child JVMs do.
 */
public final class UnicodeArgs {

    private static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
            .startsWith("windows");

    private UnicodeArgs() {
    }

    /**
     * On Windows, returns the arguments of this process as given by the user,
     * otherwise (or if they cannot be read) returns args unchanged. Wildcards
     * the java launcher expanded in them are kept expanded, see {@link #merge}.
     *
     * @param mainClassNames
     *            names of the main class this process may have been started with,
     *            to find where the application arguments start (after the JVM
     *            options), "-jar file" is recognized too
     */
    public static String[] recoverWindowsArgs(String[] args, Collection<String> mainClassNames) {
        if (!IS_WINDOWS) {
            return args;
        }
        try {
            Supplier<String[]> launcherArgs = () -> ProcessHandle.current().parent()
                    .map(parent -> WindowsCommandLine.processArgs(parent.pid())).orElse(null);
            Charset ansi = ChildProcessArgs.commandLineCharset();
            String[] recovered = recover(WindowsCommandLine.currentProcessArgs(), mainClassNames, launcherArgs, ansi);
            return merge(args, recovered, ansi);
        } catch (Throwable t) {
            // JNA not available or an old Windows version: use the args as received
            return args;
        }
    }

    /**
     * @param ownArgv
     *            Unicode command line arguments of this process
     * @param launcherArgv
     *            Unicode arguments of the parent process, read only if needed
     * @param ansi
     *            charset the arguments may have been converted to
     * @return the application arguments, or null if they could not be found
     */
    static String[] recover(String[] ownArgv, Collection<String> mainClassNames, Supplier<String[]> launcherArgv,
            Charset ansi) {
        String[] ownArgs = applicationArgs(ownArgv, mainClassNames);
        if (ownArgs == null || !containsQuestionMark(ownArgs)) {
            return ownArgs;
        }
        // A launcher may have replaced characters by '?' before starting this process.
        // If the last arguments of the parent process convert to exactly what we
        // received, they are the originals.
        String[] parentArgv = launcherArgv.get();
        if (parentArgv != null && parentArgv.length - 1 >= ownArgs.length) {
            String[] candidate = Arrays.copyOfRange(parentArgv, parentArgv.length - ownArgs.length, parentArgv.length);
            if (matchesAfterConversion(candidate, ownArgs, ansi)) {
                return candidate;
            }
        }
        return ownArgs;
    }

    /**
     * The java launcher converts the arguments to the ANSI code page, then
     * expands their unquoted wildcards: -d E:\images\*.E01 reaches main() as the
     * file the pattern matched.
     *
     * @param received
     *            the arguments main() received
     * @param recovered
     *            the arguments before the conversion, or null if unknown
     * @return the arguments received, except those the conversion changed,
     *         which are replaced by their originals. If a wildcard matched
     *         several files, the arguments received can't be matched to the
     *         originals: then, if the conversion changed some argument, the
     *         originals are returned, with their wildcards not expanded.
     */
    static String[] merge(String[] received, String[] recovered, Charset ansi) {
        if (recovered == null) {
            return received;
        }
        CharsetEncoder encoder = ansi.newEncoder();
        boolean changed = false;
        for (String arg : recovered) {
            changed |= !encoder.canEncode(arg);
        }
        if (!changed) {
            return received;
        }
        // each argument expands to at least itself, so the same count means each
        // argument received comes from the original at the same position
        if (received.length != recovered.length) {
            return recovered;
        }
        String[] result = received.clone();
        for (int i = 0; i < result.length; i++) {
            if (!encoder.canEncode(recovered[i])) {
                result[i] = recovered[i];
            }
        }
        return result;
    }

    /** @return the arguments after the main class or "-jar file", or null */
    static String[] applicationArgs(String[] argv, Collection<String> mainClassNames) {
        if (argv == null) {
            return null;
        }
        for (int i = 1; i < argv.length; i++) {
            if (mainClassNames.contains(argv[i])) {
                return Arrays.copyOfRange(argv, i + 1, argv.length);
            }
            if ("-jar".equals(argv[i])) {
                return i + 1 < argv.length ? Arrays.copyOfRange(argv, i + 2, argv.length) : null;
            }
        }
        return null;
    }

    private static boolean containsQuestionMark(String[] args) {
        for (String arg : args) {
            if (arg.indexOf('?') >= 0) {
                return true;
            }
        }
        return false;
    }

    static boolean matchesAfterConversion(String[] originals, String[] converted, Charset ansi) {
        if (originals.length != converted.length) {
            return false;
        }
        CharsetEncoder encoder = ansi.newEncoder();
        for (int i = 0; i < originals.length; i++) {
            if (!matchesAfterConversion(originals[i], converted[i], encoder)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks if converted could result from converting original to the ANSI code
     * page: representable characters are kept, others become one replacement
     * character ('?' or a "best fit" one) per UTF-16 unit or per code point.
     */
    private static boolean matchesAfterConversion(String original, String converted, CharsetEncoder encoder) {
        int j = 0;
        for (int i = 0; i < original.length();) {
            int cp = original.codePointAt(i);
            int n = Character.charCount(cp);
            String chars = original.substring(i, i + n);
            if (j >= converted.length()) {
                return false;
            }
            if (encoder.canEncode(chars)) {
                if (!converted.startsWith(chars, j)) {
                    return false;
                }
                j += n;
            } else {
                j++;
                if (n == 2 && j < converted.length() && converted.charAt(j) == '?') {
                    j++;
                }
            }
            i += n;
        }
        return j == converted.length();
    }
}
