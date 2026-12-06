package iped.utils;

import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Passes arguments and system properties with any Unicode character to a child
 * JVM.
 * <p>
 * A child JVM decodes its command line with the charset of the platform
 * (sun.jnu.encoding): on Windows, the ANSI code page, so characters it can't
 * represent, e.g. Chinese or Cyrillic on a western Windows, reach the child as
 * '?'. Such values are passed encoded in ASCII, with {@link #ENCODED_PREFIX},
 * and the main method of the child decodes them with {@link #decodeArgs} or
 * {@link #decodeSystemProperties}. The JVM reads java.io.tmpdir when it starts,
 * so the temp folder is passed through the environment instead, see
 * {@link #tempDirArgs}.
 */
public final class ChildProcessArgs {

    public static final String ENCODED_PREFIX = "iped-b64:";

    private static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
            .startsWith("windows");

    private ChildProcessArgs() {
    }

    /** Charset used by the JVM to decode command line arguments. */
    public static Charset commandLineCharset() {
        String name = System.getProperty("sun.jnu.encoding");
        if (name != null) {
            try {
                return Charset.forName(name);
            } catch (IllegalArgumentException e) {
                // fall back to the default
            }
        }
        return Charset.defaultCharset();
    }

    /**
     * @return true if the text can be passed to a child process in the command line
     *         (e.g. as a -D system property) without being changed
     */
    public static boolean canPassOnCommandLine(String text) {
        return commandLineCharset().newEncoder().canEncode(text);
    }

    /**
     * @return if an argument must be encoded: it has characters the charset can't
     *         represent, wildcards on Windows (java.exe expands unquoted ones), or
     *         starts like an encoded argument
     */
    public static boolean needsEncoding(String arg, CharsetEncoder encoder, boolean windows) {
        return arg.startsWith(ENCODED_PREFIX) || !encoder.canEncode(arg)
                || (windows && (arg.indexOf('*') >= 0 || arg.indexOf('?') >= 0));
    }

    /** @return the text encoded, whatever it has */
    public static String encode(String text) {
        return ENCODED_PREFIX
                + Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** @return the argument, encoded if it would not reach a child JVM intact */
    public static String encodeArg(String arg) {
        return needsEncoding(arg, commandLineCharset().newEncoder(), IS_WINDOWS) ? encode(arg) : arg;
    }

    /** @see #encodeArg(String) */
    public static List<String> encodeArgs(List<String> args) {
        CharsetEncoder encoder = commandLineCharset().newEncoder();
        List<String> result = new ArrayList<>(args.size());
        for (String arg : args) {
            result.add(needsEncoding(arg, encoder, IS_WINDOWS) ? encode(arg) : arg);
        }
        return result;
    }

    /** @return the argument decoded, if it was encoded by {@link #encodeArg} */
    public static String decodeArg(String arg) {
        if (arg != null && arg.startsWith(ENCODED_PREFIX)) {
            try {
                byte[] bytes = Base64.getUrlDecoder().decode(arg.substring(ENCODED_PREFIX.length()));
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                // not encoded by us, keep it
            }
        }
        return arg;
    }

    /** @see #decodeArg(String) */
    public static String[] decodeArgs(String[] args) {
        String[] result = args.clone();
        for (int i = 0; i < result.length; i++) {
            result[i] = decodeArg(result[i]);
        }
        return result;
    }

    /**
     * @return a -D argument for a child JVM, with the value encoded if it would not
     *         reach the child intact, see {@link #decodeSystemProperties}
     */
    public static String systemPropertyArg(String key, String value) {
        if (value == null) {
            value = "";
        }
        return "-D" + key + "=" + (canPassOnCommandLine(value) ? value : encode(value));
    }

    /**
     * Decodes system properties passed by {@link #systemPropertyArg}. Must be
     * called at startup, before they are read.
     */
    public static void decodeSystemProperties(String... keys) {
        for (String key : keys) {
            String value = System.getProperty(key);
            if (value != null && value.startsWith(ENCODED_PREFIX)) {
                System.setProperty(key, decodeArg(value));
            }
        }
    }

    /** Decodes all system properties passed by {@link #systemPropertyArg}. */
    public static void decodeAllSystemProperties() {
        decodeSystemProperties(System.getProperties().stringPropertyNames().toArray(new String[0]));
    }

    /**
     * Makes a folder the java.io.tmpdir of a child JVM. It must be given at JVM
     * startup: since Java 21 the JVM reads java.io.tmpdir only then, changing it
     * later does not change where File.createTempFile() creates its files.
     *
     * @param childEnv
     *            environment of the child process
     * @return the JVM arguments to add: -Djava.io.tmpdir, or nothing on Windows if
     *         the command line would change the path, then TMP and TEMP are set in
     *         the environment of the child instead, from which the JVM computes
     *         java.io.tmpdir on Windows
     */
    public static List<String> tempDirArgs(String dir, Map<String, String> childEnv) {
        return tempDirArgs(dir, childEnv, IS_WINDOWS, commandLineCharset());
    }

    static List<String> tempDirArgs(String dir, Map<String, String> childEnv, boolean windows,
            Charset commandLineCharset) {
        List<String> args = new ArrayList<>();
        if (!windows || commandLineCharset.newEncoder().canEncode(dir)) {
            args.add("-Djava.io.tmpdir=" + dir);
        } else {
            childEnv.put("TMP", dir);
            childEnv.put("TEMP", dir);
        }
        return args;
    }
}
