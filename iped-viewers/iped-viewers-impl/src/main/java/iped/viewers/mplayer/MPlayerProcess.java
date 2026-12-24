package iped.viewers.mplayer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * An MPlayer process in slave mode: it gets commands in its standard input and
 * tells what happens in its output.
 */
final class MPlayerProcess implements MPlayerClient.Instance {

    private static final Logger LOGGER = LoggerFactory.getLogger(MPlayerProcess.class);

    /**
     * The processes alive, ended with the application: MPlayer does not end when
     * its input is closed, and a paused one does not notice that the stream it
     * reads is gone. When the application does not end normally, the system ends
     * them ({@link ChildProcesses}).
     */
    private static final Set<MPlayerProcess> ALIVE = ConcurrentHashMap.newKeySet();

    // Once the application is ending, no MPlayer is started anymore
    private static volatile boolean ending;

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            ending = true;
            for (MPlayerProcess process : ALIVE) {
                process.kill();
            }
        }, "MPlayer-shutdown"));
    }

    private final Process process;
    private final OutputStream input;
    // Commands to be written, by a thread of its own: MPlayer does not read them
    // while it waits for its stream
    private final BlockingQueue<String> commands = new LinkedBlockingQueue<>();
    private final Thread writer;
    private volatile boolean quitting;

    /**
     * Starts MPlayer.
     */
    MPlayerProcess(MPlayerSetup setup, List<String> args, MPlayerClient.Handler handler) throws IOException {
        if (ending) {
            throw new IOException("The application is ending");
        }
        List<String> command = new ArrayList<>(ChildProcesses.getPrefix());
        command.add(setup.getExecutable());
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command);
        Map<String, String> env = builder.environment();
        // MPlayer would send the requests to the address of the item to a proxy
        env.remove("http_proxy");
        env.remove("HTTP_PROXY");
        if (setup.getHome() != null) {
            env.put("MPLAYER_HOME", setup.getHome().getAbsolutePath());
        }
        // Each message on its own line, in the language parsed here
        env.remove("MPLAYER_VERBOSE");
        env.put("LC_ALL", "C");
        builder.redirectErrorStream(true);
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("Starting {}", String.join(" ", command));
        }
        process = builder.start();
        ChildProcesses.adopt(process);
        ALIVE.add(this);
        if (ending) {
            // Started while the others were ended
            kill();
        }
        input = process.getOutputStream();
        writer = new Thread(this::write, "MPlayer-in-" + process.pid());
        writer.setDaemon(true);
        writer.start();
        Thread reader = new Thread(() -> read(handler), "MPlayer-out-" + process.pid());
        reader.setDaemon(true);
        reader.start();
    }

    private void read(MPlayerClient.Handler handler) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Status lines end with a carriage return
                int cr = line.lastIndexOf('\r');
                if (cr >= 0) {
                    line = line.substring(cr + 1);
                }
                if (!line.isEmpty()) {
                    handler.line(line);
                }
            }
        } catch (IOException e) {
            LOGGER.debug("Output of MPlayer ended: {}", e.toString());
        }
        int exitCode = -1;
        try {
            exitCode = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        ALIVE.remove(this);
        writer.interrupt();
        handler.exited(exitCode);
    }

    private void write() {
        try {
            while (true) {
                String command = commands.take();
                input.write((command + "\n").getBytes(StandardCharsets.UTF_8));
                input.flush();
            }
        } catch (InterruptedException e) {
            // Ended
        } catch (IOException e) {
            LOGGER.debug("Input of MPlayer closed: {}", e.toString());
        }
    }

    @Override
    public void send(String command) {
        if (process.isAlive()) {
            commands.add(command);
        }
    }

    @Override
    public void quit() {
        quitting = true;
        send("quit");
        process.onExit().orTimeout(1, TimeUnit.SECONDS).whenComplete((p, e) -> {
            if (e != null) {
                kill();
            }
        });
    }

    @Override
    public void kill() {
        quitting = true;
        process.destroyForcibly();
    }

    @Override
    public boolean isQuitting() {
        return quitting;
    }
}
