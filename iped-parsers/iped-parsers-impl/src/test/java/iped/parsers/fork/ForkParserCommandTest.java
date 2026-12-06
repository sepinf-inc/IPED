package iped.parsers.fork;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;
import java.util.List;

import org.junit.Test;

import iped.utils.ChildProcessArgs;

public class ForkParserCommandTest {

    @SuppressWarnings("unchecked")
    private static List<String> getCommand() throws Exception {
        Method method = ForkParser.class.getDeclaredMethod("getCommand", String.class);
        method.setAccessible(true);
        return (List<String>) method.invoke(null, "512M");
    }

    @Test
    public void testSystemPropertiesReachTheForkIntact() throws Exception {
        // e.g. the custom signatures file in a temp folder with characters out of the
        // ANSI code page
        String key = "iped.test.forkparser";
        String value = "C:\\Users\\\u041f\u0440\u0438\u0432\u0435\u0442\\temp-\u4e2d\u6587\\iped-temp1"
                + "\\CustomSignatures.xml";
        System.setProperty(key, value);
        try {
            String prefix = "-D" + key + "=";
            String received = null;
            for (String arg : getCommand()) {
                assertTrue(arg, ChildProcessArgs.canPassOnCommandLine(arg));
                if (arg.startsWith(prefix)) {
                    received = arg.substring(prefix.length());
                }
            }
            // what ForkServer.main() does with what the fork receives
            System.setProperty(key, received);
            ChildProcessArgs.decodeAllSystemProperties();
            assertEquals(value, System.getProperty(key));
        } finally {
            System.clearProperty(key);
        }
    }

    @Test
    public void testTempDirIsGivenByForkClient() throws Exception {
        for (String arg : getCommand()) {
            assertFalse(arg, arg.startsWith("-Djava.io.tmpdir="));
        }
    }
}
