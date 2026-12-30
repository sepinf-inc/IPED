package iped.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.Test;

public class JvmFlagsTest {

    /**
     * The tests run with iped.jvm.flags of the root pom.xml, which must have the
     * same flags given to the processing and analysis process.
     */
    @Test
    public void testPomFlagsMatchAll() {
        List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
        // not started by maven with the flags of the pom, e.g. run from an IDE
        assumeTrue(args.contains(JvmFlags.DELETE_READ_ONLY_FILES));

        List<String> expected = JvmFlags.all();
        List<String> actual = args.stream().filter(expected::contains).distinct().collect(Collectors.toList());
        assertEquals(expected.stream().sorted().collect(Collectors.toList()),
                actual.stream().sorted().collect(Collectors.toList()));
    }
}
