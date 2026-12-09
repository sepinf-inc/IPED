package iped.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class ChildProcessArgsTest {

    private static final String UNICODE_PATH = "C:\\Users\\\u041f\u0440\u0438\u0432\u0435\u0442\\case-\u4e2d\u6587"
            + "\\sleuth.db";

    private static final Charset WINDOWS_1252 = Charset.forName("windows-1252");

    @Test
    public void testNeedsEncoding() {
        CharsetEncoder encoder = WINDOWS_1252.newEncoder();
        assertFalse(ChildProcessArgs.needsEncoding("C:\\temp\\a\u00e7\u00e3o\\sleuth.db", encoder, true));
        assertTrue(ChildProcessArgs.needsEncoding(UNICODE_PATH, encoder, true));
        // java.exe would expand wildcards of unquoted arguments
        assertTrue(ChildProcessArgs.needsEncoding("*.txt", encoder, true));
        assertFalse(ChildProcessArgs.needsEncoding("*.txt", encoder, false));
        // something that looks encoded is encoded again, so it is decoded to itself
        assertTrue(ChildProcessArgs.needsEncoding(ChildProcessArgs.ENCODED_PREFIX + "x", encoder, false));
    }

    @Test
    public void testArgsRoundTrip() {
        List<String> args = Arrays.asList(UNICODE_PATH, "C:\\temp\\plain", "a*b?",
                ChildProcessArgs.ENCODED_PREFIX + "%%%", "");
        List<String> encoded = ChildProcessArgs.encodeArgs(args);
        for (String arg : encoded) {
            assertTrue(arg, ChildProcessArgs.canPassOnCommandLine(arg));
        }
        assertEquals(args, Arrays.asList(ChildProcessArgs.decodeArgs(encoded.toArray(new String[0]))));
        for (String arg : args) {
            assertEquals(arg, ChildProcessArgs.decodeArg(ChildProcessArgs.encodeArg(arg)));
        }
        // not encoded, or not encoded by us
        assertEquals("plain", ChildProcessArgs.decodeArg("plain"));
        assertEquals(ChildProcessArgs.ENCODED_PREFIX + "%%%",
                ChildProcessArgs.decodeArg(ChildProcessArgs.ENCODED_PREFIX + "%%%"));
    }

    @Test
    public void testSystemPropertiesRoundTrip() {
        String[] keys = { "iped.test.childprocessargs.a", "iped.test.childprocessargs.b" };
        String[] values = { UNICODE_PATH, "C:\\temp\\plain" };
        try {
            for (int i = 0; i < keys.length; i++) {
                String arg = ChildProcessArgs.systemPropertyArg(keys[i], values[i]);
                String prefix = "-D" + keys[i] + "=";
                assertTrue(arg.startsWith(prefix));
                // what the child JVM receives
                String received = arg.substring(prefix.length());
                assertTrue(ChildProcessArgs.canPassOnCommandLine(received));
                System.setProperty(keys[i], received);
            }
            ChildProcessArgs.decodeAllSystemProperties();
            for (int i = 0; i < keys.length; i++) {
                assertEquals(values[i], System.getProperty(keys[i]));
            }
        } finally {
            for (String key : keys) {
                System.clearProperty(key);
            }
        }
    }

    @Test
    public void testTempDirThroughTheEnvironmentOnWindows() {
        Map<String, String> env = new HashMap<>();
        // a path the command line keeps: a JVM option, as on other systems
        assertEquals(Collections.singletonList("-Djava.io.tmpdir=C:\\temp\\iped"),
                ChildProcessArgs.tempDirArgs("C:\\temp\\iped", env, true, WINDOWS_1252));
        assertTrue(env.isEmpty());
        assertEquals(Collections.singletonList("-Djava.io.tmpdir=" + UNICODE_PATH),
                ChildProcessArgs.tempDirArgs(UNICODE_PATH, env, false, WINDOWS_1252));
        assertTrue(env.isEmpty());
        // a path it would change: the Windows JVM computes java.io.tmpdir from TMP/TEMP
        assertTrue(ChildProcessArgs.tempDirArgs(UNICODE_PATH, env, true, WINDOWS_1252).isEmpty());
        assertEquals(UNICODE_PATH, env.get("TMP"));
        assertEquals(UNICODE_PATH, env.get("TEMP"));
    }

    @Test
    public void testArgsForTheWindowsCommandLine() {
        CharsetEncoder encoder = WINDOWS_1252.newEncoder();
        String[] original = { "-d", "C:\\\u8bc1\u636e\\\u041f\u0440\u0438\u0432\u0435\u0442 \ud83c\udf89.E01", "-p",
                "a?b*", ChildProcessArgs.ENCODED_PREFIX + "x" };
        String[] encoded = new String[original.length];
        for (int i = 0; i < original.length; i++) {
            encoded[i] = ChildProcessArgs.needsEncoding(original[i], encoder, true)
                    ? ChildProcessArgs.encode(original[i])
                    : original[i];
            for (char c : encoded[i].toCharArray()) {
                // the Windows java launcher would expand wildcards
                assertTrue("encoded args must be plain ASCII without wildcards", c < 128 && c != '?' && c != '*');
            }
        }
        assertEquals("-d", encoded[0]);
        assertArrayEquals(original, ChildProcessArgs.decodeArgs(encoded));
    }
}
