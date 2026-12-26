package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Test;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.viewers.api.MediaPlayer;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;
import iped.viewers.localization.Messages;

public class WatchdogTest {

    // What is told to the watchdog, in milliseconds
    private long now = 5_000_000;
    private long waited;
    private long worked = 700;
    private final Watchdog watchdog = new Watchdog(() -> waited, () -> worked, 10_000, 60_000);

    /**
     * Checks every 100 ms.
     *
     * @return after how long it was taken as stuck, or -1 if it was not.
     */
    private long check(long time, double waiting, double working) {
        for (long t = 0; t <= time; t += 100) {
            if (watchdog.isStuck(now)) {
                return t;
            }
            now += 100;
            waited += Math.round(100 * waiting);
            worked += Math.round(100 * working);
        }
        return -1;
    }

    @Test
    public void testIdle() {
        assertEquals(10_000, check(20_000, 0, 0));
    }

    /**
     * E.g. searching the next key frame in a part of other data.
     */
    @Test
    public void testWorking() {
        assertEquals(60_000, check(100_000, 0, 0.1));
    }

    @Test
    public void testIdleAfterWorking() {
        assertEquals(-1, check(30_000, 0, 1));
        assertEquals(10_000, check(20_000, 0, 0), 200);
    }

    /**
     * The evidence is slow: it is not the fault of MPlayer.
     */
    @Test
    public void testWaitingForItem() {
        assertEquals(-1, check(3_600_000, 1, 0));
        // It got it, and does nothing with it
        assertEquals(10_000, check(20_000, 0, 0), 200);
    }

    @Test
    public void testWaitingForItemInPart() {
        // Half of the time is not explained by it
        assertEquals(20_000, check(100_000, 0.5, 0), 200);
    }

    @Test
    public void testAnswers() {
        for (int i = 0; i < 20; i++) {
            assertEquals(-1, check(9_000, 0, 0));
            watchdog.answered();
            now += 500_000;
        }
        assertEquals(10_000, check(20_000, 0, 0));
    }

    /**
     * Time without checks does not count: the computer slept.
     */
    @Test
    public void testSleep() {
        assertEquals(-1, check(3_000, 0, 0));
        now += 8 * 3_600_000;
        assertFalse(watchdog.isStuck(now));
        assertEquals(6_000, check(20_000, 0, 0), 200);
        // Nor does it if the clock is put back
        watchdog.answered();
        assertEquals(-1, check(3_000, 0, 0));
        now -= 8 * 3_600_000;
        assertFalse(watchdog.isStuck(now));
        assertEquals(7_000, check(20_000, 0, 0), 200);
    }

    // In the player, with an MPlayer that stops answering

    private final class SilentMPlayer implements MPlayerClient.Instance {
        final List<String> args;
        final MPlayerClient.Handler handler;
        final List<String> commands = Collections.synchronizedList(new ArrayList<>());
        volatile boolean answers = true;
        volatile boolean works;
        volatile boolean killed;
        private long work;

        SilentMPlayer(List<String> args, MPlayerClient.Handler handler) {
            this.args = args;
            this.handler = handler;
        }

        @Override
        public void send(String text) {
            for (String command : text.split("\n")) {
                commands.add(command);
                if (answers && command.endsWith("get_property time_pos")) {
                    handler.line("ANS_time_pos=33.000000");
                }
            }
        }

        @Override
        public void quit() {
            killed = true;
        }

        @Override
        public void kill() {
            killed = true;
        }

        @Override
        public boolean isQuitting() {
            return killed;
        }

        @Override
        public synchronized long getWorkTime() {
            work += works ? 50 : 0;
            return work;
        }

        String url() {
            for (String command : new ArrayList<>(commands)) {
                if (command.startsWith("loadfile ")) {
                    return command.substring("loadfile ".length());
                }
            }
            return null;
        }

        String start() {
            int i = args.indexOf("-ss");
            return i < 0 ? null : args.get(i + 1);
        }

        void startPlaying() {
            handler.line("ID_LENGTH=600.0");
            handler.line("ID_AUDIO_ID=0");
            handler.line("Video: no video");
            handler.line("Starting playback...");
        }
    }

    private static final class Events implements MediaPlayer.Listener {
        volatile State state;
        volatile boolean waiting;
        volatile String failed;

        @Override
        public void opened(Info info) {
            // Not used
        }

        @Override
        public void status(State state, double time, boolean waiting) {
            this.state = state;
            this.waiting = waiting;
        }

        @Override
        public void hidePicture(boolean hide) {
            // Not used
        }

        @Override
        public void failed(String message) {
            failed = message;
        }
    }

    /**
     * An item of which something may be read slowly, or with errors.
     */
    private static class Item implements IStreamSource {

        @Override
        public SeekableInputStream getSeekableInputStream() throws IOException {
            return getDirectInputStream();
        }

        @Override
        public SeekableInputStream getDirectInputStream() throws IOException {
            return new BytesStream(new byte[100_000]);
        }

        @Override
        public SeekableByteChannel getSeekableByteChannel() throws IOException {
            throw new IOException("Not used");
        }

        @Override
        public File getTempFile() throws IOException {
            throw new IOException("No temporary files");
        }
    }

    private volatile Error startError;
    private final List<SilentMPlayer> started = Collections.synchronizedList(new ArrayList<>());
    private final Events events = new Events();
    private final MPlayerClient player = new MPlayerClient(new MPlayerSetup("mplayer", null, true, List.of()), events,
            (args, handler) -> {
                if (startError != null) {
                    throw startError;
                }
                SilentMPlayer mplayer = new SilentMPlayer(args, handler);
                started.add(mplayer);
                return mplayer;
            });

    @After
    public void close() {
        player.close();
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                throw new AssertionError("Timeout");
            }
            Thread.sleep(5);
        }
    }

    private SilentMPlayer mplayer(int index) throws InterruptedException {
        waitFor(() -> started.size() > index);
        return started.get(index);
    }

    /**
     * It is started again there, then a bit later, and then it is given up.
     */
    @Test
    public void testStuckWhilePlaying() throws Exception {
        player.stuckTime = 300;
        player.open(new Item(), "a.mp3", 0, true, null);
        SilentMPlayer mplayer = mplayer(0);
        mplayer.startPlaying();
        Thread.sleep(1500);
        assertFalse(mplayer.killed);
        String[] starts = { null, "33.000", "35.000" };
        for (int i = 0; i < starts.length; i++) {
            SilentMPlayer m = mplayer(i);
            assertEquals(starts[i], m.start());
            if (i > 0) {
                assertNull(events.failed);
                m.startPlaying();
                waitFor(() -> events.state == State.PLAYING && !events.waiting);
            }
            m.answers = false;
            waitFor(() -> m.killed);
        }
        waitFor(() -> events.failed != null);
        assertEquals(Messages.getString("MediaPlayer.NotAnswering"), events.failed);
        assertEquals(3, started.size());
    }

    /**
     * One that answers late, again and again, is not stuck.
     */
    @Test
    public void testLateAnswers() throws Exception {
        player.stuckTime = 1500;
        player.open(new Item(), "a.mp3", 0, true, null);
        SilentMPlayer mplayer = mplayer(0);
        mplayer.startPlaying();
        for (int i = 0; i < 4; i++) {
            mplayer.answers = false;
            waitFor(() -> events.waiting);
            Thread.sleep(700);
            mplayer.answers = true;
            mplayer.handler.line("ANS_time_pos=33.000000");
            waitFor(() -> !events.waiting);
        }
        assertFalse(mplayer.killed);
    }

    /**
     * One that works has more time.
     */
    @Test
    public void testWorkingWhilePlaying() throws Exception {
        player.stuckTime = 300;
        player.open(new Item(), "a.mp3", 0, true, null);
        SilentMPlayer mplayer = mplayer(0);
        mplayer.works = true;
        mplayer.startPlaying();
        mplayer.answers = false;
        waitFor(() -> events.waiting);
        Thread.sleep(1500);
        assertFalse(mplayer.killed);
        mplayer.works = false;
        waitFor(() -> mplayer.killed);
    }

    /**
     * While the evidence is read, MPlayer is waited for, also to start.
     */
    @Test
    public void testSlowEvidence() throws Exception {
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch wanted = new CountDownLatch(1);
        player.startTimeout = 300;
        player.open(new Item() {
            @Override
            public SeekableInputStream getDirectInputStream() throws IOException {
                return new BytesStream(new byte[100_000]) {
                    @Override
                    public int read(byte[] b, int off, int len) throws IOException {
                        // Not its start, read before MPlayer is started
                        if (position() + len > 80_000) {
                            wanted.countDown();
                            try {
                                read.await();
                            } catch (InterruptedException e) {
                                throw new IOException(e);
                            }
                        }
                        return super.read(b, off, len);
                    }
                };
            }
        }, "a.mp3", 0, true, null);
        SilentMPlayer mplayer = mplayer(0);
        waitFor(() -> mplayer.url() != null);
        Thread reader = new Thread(() -> {
            try (var in = URI.create(mplayer.url()).toURL().openStream()) {
                in.readAllBytes();
            } catch (IOException e) {
                // Seen below
            }
        });
        reader.start();
        wanted.await();
        Thread.sleep(2500);
        assertFalse(mplayer.killed);
        assertNull(events.failed);
        // It got the data, and does not start
        read.countDown();
        waitFor(() -> mplayer.killed);
        waitFor(() -> events.failed != null);
        reader.join();
    }

    /**
     * Any error of the evidence is told, and the next file plays.
     */
    @Test
    public void testErrorsOfEvidence() throws Exception {
        for (Throwable error : new Throwable[] { new IOException("Lost"), new IllegalStateException("Closed"),
                new OutOfMemoryError("For a test") }) {
            events.failed = null;
            player.open(new Item() {
                @Override
                public SeekableInputStream getDirectInputStream() throws IOException {
                    if (error instanceof Error) {
                        throw (Error) error;
                    }
                    if (error instanceof RuntimeException) {
                        throw (RuntimeException) error;
                    }
                    throw (IOException) error;
                }
            }, "a.mp3", 0, true, null);
            waitFor(() -> events.failed != null);
            assertTrue(events.failed, events.failed.contains(error.getMessage()));
        }
        // Any error of MPlayer itself too
        events.failed = null;
        startError = new OutOfMemoryError("unable to create native thread");
        player.open(new Item(), "a.mp3", 0, true, null);
        waitFor(() -> events.failed != null);
        assertTrue(events.failed, events.failed.contains(startError.getMessage()));
        startError = null;
        assertEquals(0, started.size());
        player.open(new Item(), "a.mp3", 0, true, null);
        mplayer(0).startPlaying();
        waitFor(() -> events.state == State.PLAYING && !events.waiting);
    }
}
