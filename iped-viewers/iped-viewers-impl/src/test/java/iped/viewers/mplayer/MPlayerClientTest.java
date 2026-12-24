package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Test;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.viewers.api.MediaPlayer;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;

/**
 * Tests what is given to and taken from MPlayer, with fake MPlayer processes.
 */
public class MPlayerClientTest {

    private static final MPlayerSetup SETUP = new MPlayerSetup("mplayer", null, true, List.of());

    /**
     * A fake MPlayer: it keeps the commands, answers the queries of the time and
     * tells what the test makes it tell.
     */
    private final class FakeMPlayer implements MPlayerClient.Instance {
        final List<String> args;
        final MPlayerClient.Handler handler;
        final List<String> commands = new ArrayList<>();
        volatile double time;
        volatile boolean answerTime = true;
        boolean quitting;
        boolean killed;

        FakeMPlayer(List<String> args, MPlayerClient.Handler handler) {
            this.args = args;
            this.handler = handler;
        }

        @Override
        public synchronized void send(String command) {
            commands.add(command);
            if (answerTime && command.endsWith("get_property time_pos")) {
                handler.line("ANS_time_pos=" + time);
            }
        }

        @Override
        public synchronized void quit() {
            quitting = true;
            commands.add("quit");
        }

        @Override
        public synchronized void kill() {
            quitting = true;
            killed = true;
        }

        @Override
        public synchronized boolean isQuitting() {
            return quitting;
        }

        synchronized List<String> commands() {
            return new ArrayList<>(commands);
        }

        synchronized boolean sent(String command) {
            return commands.contains(command);
        }

        void tell(String... lines) {
            for (String line : lines) {
                handler.line(line);
            }
        }

        String url() {
            for (String command : commands()) {
                if (command.startsWith("loadfile ")) {
                    return command.substring("loadfile ".length());
                }
            }
            return null;
        }
    }

    /**
     * What the player told.
     */
    private static final class Events implements MediaPlayer.Listener {
        volatile Info info;
        volatile State state;
        volatile double time = -1;
        volatile boolean waiting;
        volatile String failed;
        final List<String> all = new ArrayList<>();

        @Override
        public synchronized void opened(Info info) {
            this.info = info;
            all.add("opened");
        }

        @Override
        public synchronized void status(State state, double time, boolean waiting) {
            this.state = state;
            this.time = time;
            this.waiting = waiting;
            all.add(state + " " + time + (waiting ? " waiting" : ""));
        }

        @Override
        public synchronized void failed(String message) {
            failed = message == null ? "" : message;
            all.add("failed " + message);
        }
    }

    // The start of an MP4
    private static final byte[] MEDIA = { 0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0, 'i', 's',
            'o', 'm', 'i', 's', 'o', '2' };

    private static final IStreamSource SOURCE = source(MEDIA, Integer.MAX_VALUE);

    /**
     * @param failAt
     *            position from which reads fail.
     */
    private static IStreamSource source(byte[] data, int failAt) {
        return new IStreamSource() {
            @Override
            public SeekableInputStream getSeekableInputStream() throws IOException {
                throw new AssertionError("Must be read directly");
            }

            @Override
            public SeekableInputStream getDirectInputStream() throws IOException {
                return new BytesStream(data, failAt);
            }

            @Override
            public SeekableByteChannel getSeekableByteChannel() throws IOException {
                throw new IOException("Not read in these tests");
            }

            @Override
            public File getTempFile() throws IOException {
                throw new IOException("No temporary files");
            }
        };
    }

    private final List<FakeMPlayer> started = new ArrayList<>();
    private final Events events = new Events();
    private final MPlayerClient player = new MPlayerClient(SETUP, events, (args, handler) -> {
        FakeMPlayer fake = new FakeMPlayer(args, handler);
        synchronized (started) {
            started.add(fake);
        }
        return fake;
    });

    @After
    public void close() {
        player.close();
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                throw new AssertionError("Timeout");
            }
            Thread.sleep(5);
        }
    }

    private FakeMPlayer process(int index) throws InterruptedException {
        waitFor(() -> {
            synchronized (started) {
                return started.size() > index;
            }
        });
        synchronized (started) {
            return started.get(index);
        }
    }

    private int processes() {
        synchronized (started) {
            return started.size();
        }
    }

    /**
     * Opens a file and makes MPlayer start playing it.
     */
    private FakeMPlayer start(boolean play, long window) throws InterruptedException {
        player.open(SOURCE, "a.mp4", 0, play, window == 0 ? null : () -> window);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_AID_0_LANG=eng", "ID_LENGTH=58.00",
                "ID_VIDEO_CODEC=ffh264", "Starting playback...");
        waitFor(() -> events.info != null);
        return mplayer;
    }

    @Test
    public void testPlay() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        // The address of the file is not in the command line
        assertTrue(mplayer.args.contains("-idle"));
        assertTrue(mplayer.args.contains("-wid"));
        assertFalse(String.join(" ", mplayer.args).contains("http"));
        assertTrue(mplayer.url(), mplayer.url().matches("http://127\\.0\\.0\\.1:[0-9]+/[0-9a-f]{32}/media\\.mp4"));
        assertEquals(List.of("loadfile " + mplayer.url(), "get_property filename"), mplayer.commands().subList(0, 2));
        assertEquals(58, events.info.duration(), 0);
        assertTrue(events.info.hasVideo());
        assertEquals("eng", events.info.audioTracks().get(0).language());
        mplayer.time = 2.5;
        waitFor(() -> events.time == 2.5);
        assertEquals(State.PLAYING, events.state);
        assertFalse(mplayer.sent("pause"));
        player.pause();
        waitFor(() -> mplayer.sent("pause"));
        player.seek(30, true);
        // While paused, the seek keeps it paused
        waitFor(() -> mplayer.sent("pausing_keep seek 30.000 2"));
    }

    @Test
    public void testAudioOnly() throws Exception {
        FakeMPlayer mplayer = start(true, 0);
        assertTrue(mplayer.args.contains("-novideo"));
        assertFalse(mplayer.args.contains("-wid"));
    }

    /**
     * Opened paused: silent until it is paused.
     */
    @Test
    public void testStartPaused() throws Exception {
        player.open(SOURCE, "a.mp4", 20, false, () -> 7);
        FakeMPlayer mplayer = process(0);
        int volume = mplayer.args.indexOf("-volume");
        assertEquals("0.000", mplayer.args.get(volume + 1));
        assertEquals("20.000", mplayer.args.get(mplayer.args.indexOf("-ss") + 1));
        mplayer.tell("ID_LENGTH=58.00", "Starting playback...");
        waitFor(() -> mplayer.sent("pausing_keep_force volume 50.000 1"));
        List<String> commands = mplayer.commands();
        assertTrue(commands.indexOf("pause") < commands.indexOf("pausing_keep_force volume 50.000 1"));
        waitFor(() -> events.state == State.PAUSED && !events.waiting);
    }

    /**
     * Just the demuxers of FFmpeg, which may not open anything else: the
     * demuxers of MPlayer are not tried, as the one of QuickTime plays what
     * reference movies name.
     */
    @Test
    public void testLoadFailed() throws Exception {
        player.open(SOURCE, "a.mov", 0, true, null);
        FakeMPlayer mplayer = process(0);
        int demuxer = mplayer.args.indexOf("-demuxer");
        assertEquals("lavf", mplayer.args.get(demuxer + 1));
        assertEquals("o=protocol_whitelist=none", mplayer.args.get(mplayer.args.indexOf("-lavfdopts") + 1));
        mplayer.tell("[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff6]moov atom not found",
                "LAVF: no audio or video headers found - broken file?", "Failed to get value of property 'filename'.",
                "ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertTrue(mplayer.killed);
        assertEquals("[mov,mp4,m4a,3gp,3g2,mj2] moov atom not found", events.failed);
        Thread.sleep(300);
        assertEquals(1, processes());
    }

    @Test
    public void testStartTimeout() throws Exception {
        player.startTimeout = 300;
        player.open(SOURCE, "a.mp4", 0, true, null);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.killed);
        // As MPlayer ends when killed
        mplayer.handler.exited(1);
        waitFor(() -> events.failed != null);
        assertTrue(events.failed, events.failed.contains("did not start"));
        assertEquals(1, processes());
    }

    /**
     * Without colors from the first frame, if asked while it starts.
     */
    @Test
    public void testGrayWhileStarting() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        assertEquals("eq2", mplayer.args.get(mplayer.args.indexOf("-vf") + 1));
        player.setView(0, true, false);
        mplayer.tell("Starting playback...");
        waitFor(() -> mplayer.sent("saturation -100 1"));
        player.setView(0, false, false);
        waitFor(() -> mplayer.sent("saturation 0 1"));
        // Blur needs MPlayer to be started again, where it was
        mplayer.time = 3;
        waitFor(() -> events.time == 3);
        player.setView(0, false, true);
        FakeMPlayer blurred = process(1);
        assertTrue(mplayer.killed);
        assertEquals("eq2,scale=64:-2,boxblur=1:1", blurred.args.get(blurred.args.indexOf("-vf") + 1));
        assertEquals("3.000", blurred.args.get(blurred.args.indexOf("-ss") + 1));
    }

    /**
     * The answer to a query of the pause sent before the user paused does not
     * undo it.
     */
    @Test
    public void testOldPauseAnswer() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 1;
        // The 10th poll asks the pause
        waitFor(() -> mplayer.sent("pausing_keep_force get_property pause"));
        player.pause();
        waitFor(() -> mplayer.sent("pause"));
        mplayer.tell("ANS_pause=no");
        Thread.sleep(300);
        assertEquals(State.PAUSED, events.state);
    }

    /**
     * MPlayer stuck after a seek to a key frame after the end of the audio.
     */
    @Test
    public void testStall() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 0;
        player.seek(56, true);
        waitFor(() -> mplayer.sent("seek 56.000 2"));
        // Stuck at 0 for a while: sought again earlier
        waitFor(() -> mplayer.sent("seek 53.000 2"));
        mplayer.time = 53.4;
        waitFor(() -> events.time == 53.4);
        assertFalse(events.waiting);
    }

    @Test
    public void testEnd() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.tell("EOF code: 1  ");
        waitFor(() -> events.state == State.ENDED);
        assertEquals(58, events.time, 0);
        assertTrue(mplayer.sent("quit"));
        // Played again from the start
        player.play();
        FakeMPlayer again = process(1);
        assertEquals(-1, again.args.indexOf("-ss"));
    }

    /**
     * Repeated: started again at 0, as -loop would go back to the time given with
     * -ss.
     */
    @Test
    public void testRepeat() throws Exception {
        player.setLoop(true);
        FakeMPlayer mplayer = start(true, 7);
        player.seek(50, true);
        mplayer.tell("EOF code: 1");
        FakeMPlayer again = process(1);
        assertEquals(-1, again.args.indexOf("-ss"));
        assertTrue(mplayer.sent("quit"));
        assertNull(events.failed);
    }

    /**
     * MPEG-TS tells its times from its first timestamp, but seeks from 0.
     */
    @Test
    public void testStartTime() throws Exception {
        player.open(SOURCE, "a.ts", 0, true, null);
        FakeMPlayer mplayer = process(0);
        mplayer.tell("ID_START_TIME=30001.40", "ID_LENGTH=58.00", "Starting playback...");
        mplayer.time = 30021.40;
        waitFor(() -> Math.abs(events.time - 20) < 1e-6);
        player.seek(30, true);
        waitFor(() -> mplayer.sent("seek 30.000 2"));
    }

    /**
     * Turned as the file tells: MPlayer started again before showing anything.
     */
    @Test
    public void testRotation() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        assertEquals("eq2", mplayer.args.get(mplayer.args.indexOf("-vf") + 1));
        mplayer.tell("ID_VIDEO_ID=0", "ID_VID_0_ROTATE=90.000000");
        FakeMPlayer turned = process(1);
        assertTrue(mplayer.killed);
        assertEquals("rotate=2,eq2", turned.args.get(turned.args.indexOf("-vf") + 1));
        turned.tell("ID_VIDEO_ID=0", "ID_VID_0_ROTATE=90.000000", "Starting playback...");
        waitFor(() -> events.info != null);
        Thread.sleep(200);
        assertEquals(2, processes());
    }

    /**
     * Nothing is told about a file after another one is asked.
     */
    @Test
    public void testOtherFile() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, null);
        FakeMPlayer first = process(0);
        player.open(SOURCE, "b.mp4", 0, true, null);
        first.tell("ID_LENGTH=10", "Starting playback...");
        FakeMPlayer second = process(1);
        Thread.sleep(200);
        assertNull(events.info);
        second.tell("ID_LENGTH=20", "Starting playback...");
        waitFor(() -> events.info != null);
        assertEquals(20, events.info.duration(), 0);
        player.stop();
        second.tell("EOF code: 1");
        Thread.sleep(200);
        assertTrue(events.state != State.ENDED);
    }

    /**
     * Part of the item could not be read: not told as its end.
     */
    @Test
    public void testReadError() throws Exception {
        // Its start is read, not what comes after
        IStreamSource broken = source(MEDIA, 16);
        player.open(broken, "a.mp4", 0, true, null);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        // As MPlayer does
        try (InputStream in = URI.create(mplayer.url()).toURL().openStream()) {
            in.readAllBytes();
        } catch (IOException e) {
            // 500
        }
        mplayer.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertTrue(events.failed, events.failed.contains("Bad sector"));
        // Not tried with other demuxers: the item can't be read
        assertEquals(1, processes());
    }

    /**
     * Playlists and stream descriptions are not given to MPlayer: some FFmpeg
     * builds would open what they name despite the protocol whitelist.
     */
    @Test
    public void testManifest() throws Exception {
        byte[] dash = ("<?xml version=\"1.0\"?><MPD profiles=\"urn:mpeg:dash:profile:isoff-live:2011\">"
                + "<BaseURL>http://example.com/</BaseURL></MPD>").getBytes(StandardCharsets.US_ASCII);
        player.open(source(dash, Integer.MAX_VALUE), "a.mp4", 0, true, null);
        waitFor(() -> events.failed != null);
        assertTrue(events.failed, events.failed.startsWith("DASH manifest"));
        Thread.sleep(300);
        assertEquals(0, processes());
    }

    @Test
    public void testStartNotRead() throws Exception {
        player.open(source(MEDIA, 0), "a.mp4", 0, true, null);
        waitFor(() -> events.failed != null);
        assertTrue(events.failed, events.failed.contains("Bad sector"));
        Thread.sleep(300);
        assertEquals(0, processes());
    }

    @Test
    public void testVideoFilters() {
        assertEquals("eq2", MPlayerClient.getVideoFilters(0, false, false));
        assertEquals("rotate=1,eq2", MPlayerClient.getVideoFilters(90, false, false));
        assertEquals("flip,mirror,eq2=1:1:0:0", MPlayerClient.getVideoFilters(180, true, false));
        assertEquals("rotate=2,eq2,scale=64:-2,boxblur=1:1", MPlayerClient.getVideoFilters(-90, false, true));
        assertEquals("eq2", MPlayerClient.getVideoFilters(360, false, false));
    }

    @Test
    public void testMessage() {
        assertNull(MPlayerClient.getMessage(List.of()));
        assertEquals("[mov,mp4,m4a,3gp,3g2,mj2] moov atom not found\nLAVF_header: av_open_input_stream() failed",
                MPlayerClient.getMessage(List.of("[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff633b22460]moov atom not found",
                        "LAVF_header: av_open_input_stream() failed",
                        "[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff633b23000]moov atom not found")));
    }

    @Test
    public void testFormat() {
        assertEquals("12.500", MPlayerClient.format(12.5));
        assertEquals("0.333", MPlayerClient.format(1 / 3.0));
    }
}
