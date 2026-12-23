package iped.app.graph;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;

import org.junit.Test;

public class GraphVizIpedResolverTest {

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().startsWith("windows");
    }

    @Test
    public void testMissingProgram() throws InterruptedException {
        try {
            GraphVizIpedResolver.testLayout("missing-graphviz-engine");
            fail("the program does not exist");
        } catch (IOException e) {
            // expected
        }
    }

    @Test
    public void testFailingEngine() throws IOException, InterruptedException {
        assumeFalse(isWindows());
        // a program that runs but fails, as an engine without its layout plugin
        assertNotNull(GraphVizIpedResolver.testLayout("false"));
    }

    @Test
    public void testWorkingEngine() throws IOException, InterruptedException {
        assumeFalse(isWindows());
        String error;
        try {
            error = GraphVizIpedResolver.testLayout("dot");
        } catch (IOException e) {
            error = null;
            assumeTrue("graphviz is not installed", false);
        }
        assertNull(error);
    }

}
