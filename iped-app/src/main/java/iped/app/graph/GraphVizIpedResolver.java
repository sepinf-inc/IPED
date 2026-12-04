package iped.app.graph;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.swing.JOptionPane;

import org.kharon.layout.graphviz.GraphVizAlgorithm;
import org.kharon.layout.graphviz.GraphVizResolver;

import iped.app.ui.App;
import iped.app.ui.Messages;
import iped.engine.config.Configuration;

public class GraphVizIpedResolver implements GraphVizResolver {

    // a layout of this graph is computed to check each engine
    private static final String TEST_GRAPH = "graph { a -- b }";

    private static final long TEST_TIMEOUT_SECONDS = 30;

    // engines that already computed the test layout
    private static final Set<String> workingEngines = ConcurrentHashMap.newKeySet();

    @Override
    public String resolveBinaryPath(GraphVizAlgorithm algo) {
        String path;
        if (isWindows()) {
            path = Configuration.getInstance().appRoot + "/tools/graphviz/" + algo.getCmd() + ".exe";
        } else {
            path = algo.getCmd();
        }
        checkGraphViz(path);
        return path;
    }

    private boolean isWindows() {
        String os = System.getProperty("os.name");
        if (os == null) {
            throw new IllegalStateException("os.name");
        }
        os = os.toLowerCase();
        return os.startsWith("windows");
    }

    private void checkGraphViz(String cmd) {
        if (workingEngines.contains(cmd)) {
            return;
        }
        String message;
        try {
            String error = testLayout(cmd);
            if (error == null) {
                workingEngines.add(cmd);
                return;
            }
            message = Messages.getString("GraphAnalysis.GraphvizLayoutError", cmd, error);

        } catch (IOException | InterruptedException e) {
            message = Messages.getString("GraphAnalysis.GraphvizError", cmd);
        }
        JOptionPane.showMessageDialog(App.get(), message, "Error", JOptionPane.ERROR_MESSAGE);
        throw new RuntimeException("Error testing graphviz: " + message);
    }

    /**
     * Computes the layout of a minimal graph with this Graphviz engine. Checking
     * just if the program runs (e.g. with -V) is not enough: on some systems the
     * layout engines are in a separate package (on Ubuntu 26.04, all but dot are in
     * libgvplugin-neato-layout8), and without it the program runs but every layout
     * fails.
     *
     * @return null if the layout was computed, otherwise the output of the engine.
     * @throws IOException
     *             if the program could not be run, e.g. it is not installed.
     */
    static String testLayout(String cmd) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd, "-Tplain");
        pb.redirectErrorStream(true);
        Process p = pb.start();
        try (OutputStream in = p.getOutputStream()) {
            in.write(TEST_GRAPH.getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            // the process may have finished before reading the graph, its output says why
        }
        String output;
        try (InputStream out = p.getInputStream()) {
            output = new String(out.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
        if (!p.waitFor(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return "timeout";
        }
        if (p.exitValue() != 0 || !output.startsWith("graph")) {
            return output.isEmpty() ? "exit code " + p.exitValue() : output;
        }
        return null;
    }

}
