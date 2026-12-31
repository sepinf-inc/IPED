package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.viewers.api.MediaPlayer;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;
import iped.viewers.localization.Messages;

/**
 * Tests what is given to and taken from MPlayer, with fake MPlayer processes.
 */
public class MPlayerClientTest {

    static final MPlayerSetup SETUP = new MPlayerSetup("mplayer", null, true, List.of(),
            new File("codecs.conf"));

    /**
     * A fake MPlayer: it keeps the commands, answers the queries and tells what the
     * test makes it tell. It has a video of 25 frames per second, with a key frame
     * each 2 seconds, and seeks in it as MPlayer does.
     */
    private final class FakeMPlayer implements MPlayerClient.Instance {
        static final double FRAME = 0.04;
        static final double KEY = 2;
        // Audio read ahead by the device
        static final double AUDIO_BUFFER = 1;

        final List<String> args;
        final MPlayerClient.Handler handler;
        final List<String> commands = new ArrayList<>();
        // As they were sent: some at once
        final List<String> texts = new ArrayList<>();
        private List<String> waiting;
        volatile double time;
        volatile boolean paused;
        volatile boolean answerTime = true;
        // If it does not take what is asked about the picture
        volatile boolean busy;
        // Of its last frame, and if the file ends when another one is asked
        volatile double end = 1000;
        volatile boolean endsFile = true;
        // If nothing is shown anymore after a seek
        final boolean lostBySeeks = seeksLost;
        private boolean lost;
        // The first time to which it was sought
        volatile double earliest = 1000;
        // Time from which the audio is heard since it plays, NaN if it is off
        volatile double heardFrom = Double.NaN;
        private double audioFrom;
        private boolean audioOn = true;
        private boolean audioReadSilent;
        private double volume;
        // How far the decoder reads after the frame shown: each thread holds one
        final double ahead;
        volatile long memoryLimit;
        // Where the frames are written, if they are, when the first one is, and the
        // last one
        private final long framesFrom = System.currentTimeMillis() + framesDelay;
        private OutputStream frames;
        private double written = -1;
        // What precedes them
        private final String header = framesHeader;
        // If it shows pictures when it starts to play
        volatile boolean pictures = true;
        // That the processors worked for it
        volatile long workTime;
        boolean quitting;
        boolean killed;

        FakeMPlayer(List<String> args, MPlayerClient.Handler handler) {
            this.args = args;
            this.handler = handler;
            volume = Double.parseDouble(args.get(args.indexOf("-volume") + 1));
            String options = args.get(args.indexOf("-lavdopts") + 1);
            ahead = (Integer.parseInt(options.replaceAll("threads=([0-9]+).*", "$1")) - 1) * FRAME;
        }

        /**
         * What is sent waits until it is released.
         */
        synchronized void hold() {
            waiting = new ArrayList<>();
        }

        synchronized void release() {
            List<String> sent = waiting;
            waiting = null;
            sent.forEach(this::send);
        }

        @Override
        public synchronized void send(String text) {
            if (waiting != null) {
                waiting.add(text);
                return;
            }
            texts.add(text);
            for (String command : text.split("\n")) {
                commands.add(command);
                run(command);
                writeFrame();
            }
        }

        /**
         * Writes the frame shown now to the file of the output yuv4mpeg, if it is used:
         * 4x2 pixels with the number of the frame as their brightness, but the first
         * one, which is white.
         */
        private void writeFrame() {
            if (System.currentTimeMillis() < framesFrom) {
                return;
            }
            String prefix = "yuv4mpeg:file=";
            String path = args.stream().filter(arg -> arg.startsWith(prefix)).findFirst().orElse(null);
            if (path == null || !paused || time == written) {
                return;
            }
            written = time;
            try {
                if (frames == null) {
                    frames = new FileOutputStream(path.substring(prefix.length()));
                    frames.write(header.getBytes(StandardCharsets.US_ASCII));
                }
                byte number = (byte) (16 + Math.round(time / FRAME) % 200);
                byte[] frame = { (byte) 235, number, number, number, number, number, number, number, (byte) 128,
                        (byte) 128, (byte) 128, (byte) 128 };
                frames.write("FRAME\n".getBytes(StandardCharsets.US_ASCII));
                frames.write(frame);
            } catch (IOException e) {
                if (header.equals(FRAMES_HEADER)) {
                    throw new AssertionError(e);
                }
            }
        }

        private void closeFrames() {
            try {
                if (frames != null) {
                    frames.close();
                }
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }

        private void readAudio(double from) {
            audioFrom = from;
            audioReadSilent = volume == 0;
        }

        private void run(String command) {
            if (command.contains("loadfile ")) {
                paused = command.startsWith("pausing ");
                readAudio(time);
                hear();
            } else if (command.startsWith("pausing_keep_force volume ")) {
                volume = Double.parseDouble(command.split(" ")[2]);
            } else if (command.startsWith("pausing_keep_force switch_audio ")) {
                audioOn = !command.endsWith(" -2");
                audioFrom = time + ahead;
                audioReadSilent = false;
            } else if (command.endsWith("get_property time_pos")) {
                if (answerTime) {
                    handler.line("ANS_time_pos=" + time);
                }
            } else if (command.endsWith("get_property pause")) {
                if (!command.startsWith("pausing")) {
                    if (paused) {
                        // Known before it is seen that it plays
                        setHeard();
                        paused = false;
                    }
                }
                handler.line("ANS_pause=" + (paused ? "yes" : "no"));
            } else if (command.endsWith("get_property osdlevel")) {
                handler.line("ANS_osdlevel=0");
            } else if (command.endsWith("get_property panscan")) {
                if (!busy) {
                    handler.line("ANS_panscan=1.000000");
                }
            } else if (command.equals("frame_step") || command.startsWith("pausing_keep saturation")) {
                if (lost) {
                    // Nothing else is shown
                } else if (paused && time < end - 0.001) {
                    time = Math.round((time + FRAME) * 1000) / 1000.0;
                    tellPicture();
                } else if (paused && endsFile) {
                    handler.line("EOF code: 1");
                }
                paused = true;
            } else if (command.startsWith("pausing_keep seek ")) {
                String[] parts = command.split(" ");
                double to = Double.parseDouble(parts[2]);
                double last = Math.floor((end + 0.001) / KEY) * KEY;
                lost = lostBySeeks;
                if (lost) {
                    time = 0;
                } else if (parts[3].equals("2")) {
                    time = Math.max(0, Math.min(last, Math.ceil(to / KEY - 1e-9) * KEY));
                } else {
                    // From the last packet read
                    time = Math.max(0, Math.min(last, Math.floor((time + 0.3 + to) / KEY) * KEY));
                }
                if (!lost) {
                    tellPicture();
                }
                earliest = Math.min(earliest, time);
                if (audioOn) {
                    readAudio(time);
                    hear();
                }
            }
        }

        private void tellPicture() {
            handler.line("PTS: " + time);
        }

        private void hear() {
            if (!paused) {
                setHeard();
            }
        }

        private void setHeard() {
            heardFrom = !audioOn ? Double.NaN : audioReadSilent ? audioFrom + AUDIO_BUFFER : audioFrom;
        }

        @Override
        public synchronized void quit() {
            quitting = true;
            commands.add("quit");
            closeFrames();
        }

        @Override
        public synchronized void kill() {
            quitting = true;
            killed = true;
            closeFrames();
        }

        @Override
        public synchronized boolean isQuitting() {
            return quitting;
        }

        @Override
        public long getMemoryLimitReached() {
            return memoryLimit;
        }

        @Override
        public long getWorkTime() {
            return workTime;
        }

        synchronized List<String> commands() {
            return new ArrayList<>(commands);
        }

        synchronized boolean sent(String command) {
            return commands.contains(command);
        }

        synchronized boolean sentAtOnce(String text) {
            return texts.contains(text);
        }

        synchronized int count(String command) {
            return (int) commands.stream().filter(command::equals).count();
        }

        void tell(String... lines) {
            for (String line : lines) {
                handler.line(line);
                if (pictures && line.contains("Starting playback")) {
                    handler.line("PTS: 0.000000");
                }
            }
        }

        /**
         * @return the value of an option it was started with, or null.
         */
        String arg(String option) {
            int index = args.indexOf(option);
            return index < 0 ? null : args.get(index + 1);
        }

        String url() {
            for (String command : commands()) {
                int load = command.indexOf("loadfile ");
                if (load >= 0) {
                    return command.substring(load + "loadfile ".length());
                }
            }
            return null;
        }
    }

    /**
     * What the player told.
     */
    static final class Events implements MediaPlayer.Listener {
        volatile Info info;
        volatile State state;
        volatile double time = -1;
        volatile boolean waiting;
        volatile String failed;
        // If the picture must not be seen, and since when
        volatile boolean hidden;
        volatile long hiddenAt;
        // Done when it is told
        volatile Runnable onFailed;
        final List<String> all = new ArrayList<>();
        final List<String> unreadable = new CopyOnWriteArrayList<>();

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
        public void unreadable(String message) {
            unreadable.add(message);
        }

        @Override
        public void hidePicture(boolean hide) {
            assertTrue(hidden != hide);
            hidden = hide;
            hiddenAt = System.currentTimeMillis();
        }

        @Override
        public synchronized void failed(String message) {
            failed = message == null ? "" : message;
            all.add("failed " + message);
            Runnable then = onFailed;
            if (then != null) {
                then.run();
            }
        }
    }

    // The start of an MP4
    private static final byte[] MEDIA = { 0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0, 'i', 's',
            'o', 'm', 'i', 's', 'o', '2' };

    static final IStreamSource SOURCE = source(MEDIA, Integer.MAX_VALUE);

    // One whose header tells nothing
    private static final byte[] MEDIA_WITH_MOVIE = Arrays.copyOf(MEDIA, MEDIA.length + 100);
    static {
        ByteBuffer.wrap(MEDIA_WITH_MOVIE, MEDIA.length, 8).putInt(100).put("moov".getBytes(StandardCharsets.US_ASCII));
    }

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

    private static final String FRAMES_HEADER = "YUV4MPEG2 W4 H2 F25:1 Ip A1:1\n";

    // Of the next ones started. The frames are not read if it is not a right one
    private volatile String framesHeader = FRAMES_HEADER;
    private final List<FakeMPlayer> started = new ArrayList<>();
    // How long the next ones take to write their first frame, in milliseconds
    private volatile long framesDelay;
    // If they show nothing after a seek
    private volatile boolean seeksLost;
    private final Events events = new Events();
    private final MPlayerClient player = new MPlayerClient(SETUP, events, (args, handler) -> {
        FakeMPlayer fake = new FakeMPlayer(args, handler);
        synchronized (started) {
            started.add(fake);
        }
        return fake;
    });

    @Before
    public void reset() {
        OpenGlOutput.reset(true);
    }

    @After
    public void close() {
        player.close();
        OpenGlOutput.reset(true);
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
    private FakeMPlayer start(boolean play, long window, String... more) throws InterruptedException {
        player.open(SOURCE, "a.mp4", 0, play, window == 0 ? null : () -> window);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell(more);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_AID_0_LANG=eng", "ID_LENGTH=58.00",
                "ID_VIDEO_CODEC=ffh264", "Starting playback...");
        waitFor(() -> events.info != null);
        return mplayer;
    }

    /**
     * @return what red, green and blue of a gray pixel are.
     */
    private static int getGray(BufferedImage image, int x, int y) {
        int rgb = image.getRGB(x, y);
        assertEquals(rgb & 0xFF, rgb >> 8 & 0xFF);
        assertEquals(rgb & 0xFF, rgb >> 16 & 0xFF);
        return rgb & 0xFF;
    }

    /**
     * Another MPlayer searches the frame and gives it instead of showing it.
     */
    @Test
    public void testCopyFrame() throws Exception {
        List<MediaPlayer.Frame> copied = Collections.synchronizedList(new ArrayList<>());
        FakeMPlayer mplayer = start(true, 7, "ID_START_TIME=1.40", "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        // Not while it plays
        player.copyFrame(copied::add);
        waitFor(() -> copied.size() == 1);
        assertNull(copied.get(0));
        player.setView(1, true, false);
        player.pause();
        player.seek(5.05, true);
        // Asked while it is still searched
        player.copyFrame(copied::add);
        FakeMPlayer copier = process(1);
        waitFor(() -> copier.url() != null);
        assertFalse(copier.args.contains("-wid"));
        assertEquals("null", copier.args.get(copier.args.indexOf("-ao") + 1));
        copier.tell("ID_VIDEO_ID=0", "ID_START_TIME=1.40", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                "VO: [yuv4mpeg] 4x2 => 4x2 Planar YV12", "Starting playback...");
        waitFor(() -> copied.size() == 2);
        assertEquals(5.04, events.time, 1e-6);
        assertEquals(6.44, copier.time, 1e-6);
        BufferedImage image = copied.get(1).getImage();
        // Turned: the pixel that was at the left and top is at the right and top
        assertEquals(2, image.getWidth());
        assertEquals(4, image.getHeight());
        assertEquals(255, getGray(image, 1, 0));
        assertEquals(161 * 255 / 219.0, getGray(image, 0, 0), 1);
        assertEquals(161 * 255 / 219.0, getGray(image, 1, 3), 1);
        waitFor(() -> copier.isQuitting());
        assertFalse(mplayer.isQuitting());
        // Blurred: it can't be given
        player.setView(0, false, true);
        player.copyFrame(copied::add);
        waitFor(() -> copied.size() == 3);
        assertNull(copied.get(2));
        assertEquals(2, processes());
    }

    /**
     * Asked while MPlayer is started again, e.g. to search a frame from the
     * beginning: it is copied when it is shown.
     */
    @Test
    public void testCopyWhileStarting() throws Exception {
        List<MediaPlayer.Frame> copied = Collections.synchronizedList(new ArrayList<>());
        player.open(SOURCE, "a.mp4", 0, false, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        player.copyFrame(copied::add);
        Thread.sleep(500);
        assertEquals(1, processes());
        assertTrue(copied.isEmpty());
        mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                "VO: [gl_nosw] 4x2 => 4x2 Planar YV12", "Starting playback...");
        FakeMPlayer copier = process(1);
        waitFor(() -> copier.url() != null);
        copier.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                "VO: [yuv4mpeg] 4x2 => 4x2 Planar YV12", "Starting playback...");
        waitFor(() -> copied.size() == 1);
        assertNotNull(copied.get(0));
    }

    /**
     * Another copy ends the one that is being made, and so does another file: no
     * MPlayer is left for them.
     */
    @Test
    public void testOneCopyAtATime() throws Exception {
        List<MediaPlayer.Frame> copied = Collections.synchronizedList(new ArrayList<>());
        FakeMPlayer mplayer = start(false, 7, "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        player.seek(5.05, true);
        player.copyFrame(copied::add);
        FakeMPlayer first = process(1);
        waitFor(() -> first.url() != null);
        assertFalse(first.killed);
        List<MediaPlayer.Frame> again = Collections.synchronizedList(new ArrayList<>());
        player.copyFrame(again::add);
        FakeMPlayer second = process(2);
        waitFor(() -> first.killed);
        waitFor(() -> copied.size() == 1);
        assertNull(copied.get(0));
        waitFor(() -> second.url() != null);
        second.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                "VO: [yuv4mpeg] 4x2 => 4x2 Planar YV12", "Starting playback...");
        waitFor(() -> again.size() == 1);
        assertNotNull(again.get(0));
        // Asked, but another file is opened: one that is started, and one still waiting
        // for the frame to be found
        player.copyFrame(copied::add);
        FakeMPlayer third = process(3);
        waitFor(() -> third.url() != null);
        mplayer.answerTime = false;
        player.seek(20, true);
        player.copyFrame(copied::add);
        player.open(SOURCE, "b.mp4", 0, false, () -> 7);
        FakeMPlayer other = process(4);
        waitFor(() -> third.killed);
        waitFor(() -> copied.size() == 3);
        assertNull(copied.get(1));
        assertNull(copied.get(2));
        waitFor(() -> other.url() != null);
        assertTrue(other.args.contains("-wid"));
        other.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                "VO: [gl_nosw] 4x2 => 4x2 Planar YV12", "Starting playback...");
        Thread.sleep(500);
        assertEquals(5, processes());
    }

    /**
     * The frame wanted is still searched: it is not waited for forever.
     */
    @Test
    public void testCopyFrameNotFound() throws Exception {
        List<MediaPlayer.Frame> copied = Collections.synchronizedList(new ArrayList<>());
        FakeMPlayer mplayer = start(false, 7, "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        waitFor(() -> events.state == State.PAUSED && !events.waiting);
        mplayer.answerTime = false;
        player.copyWait = 400;
        player.seek(30, true);
        player.copyFrame(copied::add);
        Thread.sleep(150);
        assertTrue(copied.isEmpty());
        waitFor(() -> copied.size() == 1);
        assertNull(copied.get(0));
        assertEquals(1, processes());
    }

    /**
     * MPlayer shows it when it starts, without a search. It is waited for: it is
     * written after MPlayer tells that it plays the file.
     */
    @Test
    public void testCopyFirstFrame() throws Exception {
        List<MediaPlayer.Frame> copied = Collections.synchronizedList(new ArrayList<>());
        FakeMPlayer mplayer = start(false, 7, "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        waitFor(() -> events.state == State.PAUSED && !events.waiting);
        assertEquals(0, events.time, 0);
        framesDelay = 300;
        player.copyFrame(copied::add);
        FakeMPlayer copier = process(1);
        waitFor(() -> copier.url() != null);
        copier.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                "VO: [yuv4mpeg] 4x2 => 4x2 Planar YV12", "Starting playback...");
        waitFor(() -> copied.size() == 1);
        assertNotNull(copied.get(0));
        assertEquals(0, getGray(copied.get(0).getImage(), 3, 1));
        assertFalse(copier.commands().toString(), copier.commands().toString().contains("seek"));
        assertFalse(mplayer.isQuitting());
    }

    /**
     * It has the colors that the video is shown with, whatever is read again of it.
     */
    @Test
    public void testCopyColors() throws Exception {
        VideoColors hdr = new VideoColors(9, VideoColors.PQ, VideoColors.BT2020, VideoColors.LIMITED);
        FrameOutput output = new FrameOutput(VideoShader.View.NORMAL, new VideoShader.Picture(4, 2, 2, 10, false), hdr,
                null, ended -> {
                });
        try {
            output.setColors(VideoColors.UNKNOWN);
            assertEquals(hdr, output.getColors());
        } finally {
            output.close();
        }
    }

    @Test
    public void testCopyFrameFailed() throws Exception {
        List<MediaPlayer.Frame> copied = Collections.synchronizedList(new ArrayList<>());
        FakeMPlayer mplayer = start(true, 7, "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        player.pause();
        player.seek(5.05, true);
        waitFor(() -> mplayer.time == 5.04);
        // It could not be opened
        player.copyFrame(copied::add);
        FakeMPlayer first = process(1);
        waitFor(() -> first.url() != null);
        first.tell("Error", "ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> copied.size() == 1);
        assertNull(copied.get(0));
        waitFor(() -> first.isQuitting());
        // It ended while it searched it, each time that it was started again
        player.copyFrame(copied::add);
        int started = 2;
        while (copied.size() < 2) {
            int index = started;
            waitFor(() -> processes() > index || copied.size() == 2);
            if (copied.size() == 2) {
                break;
            }
            started++;
            FakeMPlayer next = process(index);
            waitFor(() -> next.url() != null);
            next.answerTime = false;
            next.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                    "VO: [yuv4mpeg] 4x2 => 4x2 Planar YV12", "Starting playback...");
            waitFor(() -> next.sent(FrameSeek.QUERY));
            next.closeFrames();
            next.handler.exited(1);
        }
        assertNull(copied.get(1));
        assertTrue(started > 3);
        // The same time from another start is another frame
        player.copyFrame(copied::add);
        FakeMPlayer other = process(started);
        waitFor(() -> other.url() != null);
        other.tell("ID_VIDEO_ID=0", "ID_START_TIME=0.40", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                "VO: [yuv4mpeg] 4x2 => 4x2 Planar YV12", "Starting playback...");
        waitFor(() -> copied.size() == 3);
        assertNull(copied.get(2));
        assertEquals(5.44, other.time, 1e-6);
        // Another one was found: it is not given as the one asked
        player.copyFrame(copied::add);
        FakeMPlayer last = process(started + 1);
        waitFor(() -> last.url() != null);
        last.end = 4;
        last.tell("ID_VIDEO_ID=0", "ID_LENGTH=4.00", "ID_VIDEO_CODEC=ffh264",
                "VO: [yuv4mpeg] 4x2 => 4x2 Planar YV12", "Starting playback...");
        waitFor(() -> copied.size() == 4);
        assertNull(copied.get(3));
        assertEquals(State.PAUSED, events.state);
        assertNull(events.failed);
    }

    /**
     * Its frames can't be read, and it finds the one asked: it is told that there is
     * none, not nothing.
     */
    @Test
    public void testCopyFrameNotRead() throws Exception {
        List<MediaPlayer.Frame> copied = Collections.synchronizedList(new ArrayList<>());
        FakeMPlayer mplayer = start(true, 7, "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        player.pause();
        player.seek(5.05, true);
        waitFor(() -> mplayer.time == 5.04);
        int count = 0;
        for (String header : new String[] { "YUV4MPEG2 W99998 H99998 F25:1 Ip A1:1\n",
                "YUV4MPEG2 W99999999999 H2 F25:1 Ip A1:1\n", "Something else\n", "x".repeat(1000) }) {
            framesHeader = header;
            player.copyFrame(copied::add);
            FakeMPlayer copier = process(++count);
            waitFor(() -> copier.url() != null);
            copier.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                    "VO: [yuv4mpeg] 4x2 => 4x2 Planar YV12", "Starting playback...");
            int expected = count;
            waitFor(() -> copied.size() == expected);
            assertNull(header, copied.get(count - 1));
            waitFor(() -> copier.isQuitting());
        }
    }

    @Test
    public void testPlay() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        // The address of the file is not in the command line
        assertTrue(mplayer.args.contains("-idle"));
        assertTrue(mplayer.args.contains("-wid"));
        assertFalse(String.join(" ", mplayer.args).contains("http"));
        assertTrue(mplayer.url(), mplayer.url().matches("http://127\\.0\\.0\\.1:[0-9]+/[0-9a-f]{32}/media\\.mp4"));
        assertEquals(List.of("loadfile " + mplayer.url(), "pausing_keep_force get_property filename"),
                mplayer.commands().subList(0, 2));
        assertEquals(58, events.info.duration(), 0);
        assertTrue(events.info.hasVideo());
        assertEquals("eng", events.info.audioTracks().get(0).language());
        mplayer.time = 2.5;
        waitFor(() -> events.time == 2.5);
        assertEquals(State.PLAYING, events.state);
        assertFalse(mplayer.paused);
        player.pause();
        waitFor(() -> mplayer.paused);
        waitFor(() -> events.state == State.PAUSED);
        // While paused, the seek keeps it paused, at the frame of that time
        player.seek(30.99, true);
        waitFor(() -> Math.abs(events.time - 30.96) < 1e-6);
        assertEquals(State.PAUSED, events.state);
        assertTrue(mplayer.paused);
        assertEquals(30.96, mplayer.time, 1e-6);
        // Silent: the audio is off until it plays
        assertTrue(mplayer.sent("pausing_keep_force switch_audio -2"));
        assertFalse(mplayer.sent("pausing_keep_force switch_audio 0"));
        player.play();
        waitFor(() -> !mplayer.paused);
        List<String> commands = mplayer.commands();
        int on = commands.lastIndexOf("pausing_keep_force switch_audio 0");
        assertTrue(on > commands.lastIndexOf("pausing_keep_force speed_set 100"));
        assertTrue(on > commands.lastIndexOf("frame_step"));
        assertEquals("pausing_keep_force speed_set 1.000", commands.get(on - 1));
        assertEquals(List.of("pausing_keep_force volume 50.000 1", "get_property pause"),
                commands.subList(on + 1, on + 3));
        assertEquals(1, processes());
    }

    /**
     * It goes on playing from the time wanted, with all its audio from there: the
     * video starts a bit before it.
     */
    @Test
    public void testSeekWhilePlaying() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 2.5;
        waitFor(() -> events.time == 2.5);
        for (double to : new double[] { 41.5, 7.3, 7.8, 0, 57.96 }) {
            int before = mplayer.count("get_property pause");
            player.seek(to, true);
            waitFor(() -> mplayer.count("get_property pause") > before);
            double frame = Math.max(0, Math.floor((to - mplayer.ahead) / 0.04 + 0.01) * 0.04);
            assertEquals("Seek to " + to, frame, mplayer.time, 1e-6);
            assertEquals("Heard after a seek to " + to, to, mplayer.heardFrom, 0.0401);
            assertTrue(mplayer.heardFrom <= to + 1e-6);
            waitFor(() -> Math.abs(events.time - frame) < 1e-6 && !events.waiting);
            assertEquals(State.PLAYING, events.state);
            assertFalse(mplayer.paused);
        }
        assertEquals(mplayer.count("pausing_keep_force switch_audio -2"),
                mplayer.count("pausing_keep_force switch_audio 0"));
    }

    @Test
    public void testSteps() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 10.4;
        waitFor(() -> events.time == 10.4);
        // Pauses
        player.step(false);
        waitFor(() -> events.state == State.PAUSED && Math.abs(events.time - 10.36) < 1e-6);
        assertTrue(mplayer.paused);
        player.step(false);
        waitFor(() -> Math.abs(events.time - 10.32) < 1e-6);
        player.step(true);
        waitFor(() -> Math.abs(events.time - 10.36) < 1e-6);
        // Asked faster than they are shown, e.g. with the key pressed: none is lost
        for (int i = 0; i < 20; i++) {
            player.step(false);
        }
        waitFor(() -> Math.abs(events.time - 9.56) < 1e-6);
        Thread.sleep(200);
        assertEquals(9.56, events.time, 1e-6);
        assertEquals(State.PAUSED, events.state);
        // There is nothing before the first one
        player.seek(0.04, true);
        waitFor(() -> Math.abs(events.time - 0.04) < 1e-6);
        for (int i = 0; i < 5; i++) {
            player.step(false);
        }
        waitFor(() -> events.time == 0);
        assertEquals(State.PAUSED, events.state);
        assertNull(events.failed);
    }

    /**
     * Key frames are shown while the position is dragged, without audio, and the
     * exact frame at the end.
     */
    @Test
    public void testDrag() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        waitFor(() -> events.time == 0);
        for (int i = 0; i < 40; i++) {
            player.seek(10 + i * 0.5, false);
            Thread.sleep(10);
        }
        waitFor(() -> mplayer.paused);
        assertTrue(mplayer.sent("pausing_keep_force switch_audio -2"));
        assertFalse(mplayer.sent("pausing_keep_force switch_audio 0"));
        // Not each of them
        assertTrue(mplayer.commands().stream().filter(c -> c.contains(" seek ")).count() < 10);
        player.seek(29.5, true);
        waitFor(() -> mplayer.sent("pausing_keep_force switch_audio 0"));
        assertEquals(29.48, mplayer.time + mplayer.ahead, 1e-6);
        assertEquals(State.PLAYING, events.state);
        // If its end is not told, the last position is the one wanted
        player.dragTimeout = 300;
        player.seek(5.5, false);
        waitFor(() -> mplayer.count("pausing_keep_force switch_audio 0") == 2);
        waitFor(() -> !mplayer.paused);
        assertEquals(State.PLAYING, events.state);
    }

    /**
     * Playing ends the drag, from the last position: it is not sought again later.
     */
    @Test
    public void testPlayWhileDragging() throws Exception {
        player.dragTimeout = 300;
        FakeMPlayer mplayer = start(false, 7);
        waitFor(() -> mplayer.paused);
        player.seek(20.5, false);
        waitFor(() -> mplayer.time == 22);
        player.play();
        waitFor(() -> !mplayer.paused);
        assertEquals(20.48, mplayer.time + mplayer.ahead, 1e-6);
        long seeks = mplayer.commands().stream().filter(c -> c.contains(" seek ")).count();
        Thread.sleep(600);
        assertFalse(mplayer.paused);
        assertEquals(seeks, mplayer.commands().stream().filter(c -> c.contains(" seek ")).count());
        assertEquals(1, mplayer.count("pausing_keep_force switch_audio -2"));
        assertEquals(State.PLAYING, events.state);
    }

    /**
     * MPlayer was started at a time, and meanwhile the beginning was asked: its time
     * 0 is right, not that of an MPlayer that is stuck.
     */
    @Test
    public void testBeginningAskedWhileStarting() throws Exception {
        player.open(SOURCE, "a.mp4", 30.5, false, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.time = 32;
        player.seek(0, true);
        startAgain(0);
        waitFor(() -> events.time == 0 && events.info != null && !events.waiting);
        Thread.sleep(1200);
        assertEquals(0, events.time, 0);
        assertEquals(0, mplayer.time, 0);
        assertFalse(events.waiting);
    }

    /**
     * Another time is asked while the first one is searched: where MPlayer is then
     * is not where it was before, and a seek backward counts from there.
     */
    @Test
    public void testSeeksBackwardInARow() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 50.4;
        waitFor(() -> events.time == 50.4);
        for (int i = 0; i < 6; i++) {
            player.seek(30.5 + i / 10.0, true);
            Thread.sleep(3);
        }
        waitFor(() -> mplayer.sent("get_property pause") && !mplayer.paused);
        assertEquals(31, mplayer.time + mplayer.ahead, 0.0401);
        // While it did not answer
        mplayer.time = 50.4;
        waitFor(() -> events.time == 50.4);
        mplayer.hold();
        player.seek(30.5, true);
        player.seek(31, true);
        Thread.sleep(50);
        mplayer.release();
        waitFor(() -> !mplayer.paused);
        assertEquals(31, mplayer.time + mplayer.ahead, 0.0401);
        assertTrue("Went back to " + mplayer.earliest, mplayer.earliest > 24);
    }

    /**
     * Paused while the frame is searched: it goes to one a bit before it, to play with all
     * its audio, but then the one of the time asked is shown.
     */
    @Test
    public void testPauseWhileSearching() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 10;
        waitFor(() -> events.time == 10);
        mplayer.hold();
        player.seek(30.5, true);
        player.pause();
        Thread.sleep(50);
        mplayer.release();
        waitFor(() -> mplayer.time == 30.48 && Math.abs(events.time - 30.48) < 1e-6 && !events.waiting);
        assertEquals(State.PAUSED, events.state);
        assertTrue(mplayer.paused);
    }

    /**
     * MPlayer ends when it gets to a damaged part: that is not the end of the video, so
     * what comes after it is shown, not just heard.
     */
    @Test
    public void testSeekAfterDamagedPart() throws Exception {
        FakeMPlayer mplayer = start(false, 7);
        mplayer.end = 12.4;
        waitFor(() -> mplayer.paused);
        player.seek(12.8, true);
        FakeMPlayer next = process(1);
        next.end = 12.4;
        startAgain(1);
        waitFor(() -> events.time == 12.4 && !events.waiting);
        next.end = 1000;
        player.seek(40, true);
        waitFor(() -> next.time == 40 && events.time == 40 && !events.waiting);
        assertEquals(2, processes());
    }

    /**
     * Chosen while MPlayer starts again: it was started with the other track.
     */
    @Test
    public void testTrackChosenWhileStarting() throws Exception {
        FakeMPlayer mplayer = start(true, 7, "ID_AUDIO_ID=1");
        assertEquals(2, events.info.audioTracks().size());
        mplayer.time = 57.96;
        waitFor(() -> events.time == 57.96);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        player.play();
        process(1);
        int other = 1 - events.info.audioTrack();
        player.setAudioTrack(other);
        assertEquals(String.valueOf(events.info.audioTracks().get(other).id()), process(2).arg("-aid"));
    }

    /**
     * MPlayer can't seek in the file, as in some without an index: each frame before
     * the one shown is reached from the beginning, by an MPlayer started again.
     */
    @Test
    public void testStepsBackWithoutSeeks() throws Exception {
        seeksLost = true;
        player.open(SOURCE, "a.avi", 0, false, () -> 7);
        double[] expected = { 1.2, 1.16, 1.12, 0.52 };
        int count = 0;
        for (int i = 0; i < expected.length; i++) {
            if (i > 0 && i < 3) {
                player.step(false);
            } else {
                player.seek(expected[i], true);
            }
            double wanted = expected[i];
            long end = System.currentTimeMillis() + 5000;
            while (Math.abs(events.time - wanted) > 1e-6 || events.waiting || started.isEmpty()
                    || process(processes() - 1).time != wanted) {
                assertTrue("Not at " + wanted + ": " + events.all, System.currentTimeMillis() < end);
                if (processes() > count) {
                    startAgain(count++);
                }
                Thread.sleep(5);
            }
        }
        // The first one, as it is not known yet, and then one for each
        assertEquals(5, processes());
    }

    /**
     * The frame wanted is already the one shown, e.g. after two clicks on the same
     * position: nothing is asked to MPlayer, and it goes on as before.
     */
    @Test
    public void testSeekToTheFrameShown() throws Exception {
        FakeMPlayer mplayer = start(false, 7);
        waitFor(() -> events.state == State.PAUSED && !events.waiting);
        for (double to : new double[] { 5, 5, 5.01, 0, 0 }) {
            player.seek(to, true);
            waitFor(() -> Math.abs(events.time - Math.floor(to)) < 1e-6 && !events.waiting);
            Thread.sleep(50);
        }
        player.seek(8.5, true);
        waitFor(() -> Math.abs(events.time - 8.48) < 1e-6 && !events.waiting);
        assertFalse(mplayer.sent(""));
        // It plays from there without another search if there is no audio to read again
        player.setSpeed(8);
        player.play();
        waitFor(() -> !mplayer.paused);
        assertEquals(8.48, mplayer.time, 1e-6);
        assertEquals(1, processes());
    }

    /**
     * The same if it is found out when it plays: a decoder that holds no frames.
     */
    @Test
    public void testPlayFromTheFrameShown() throws Exception {
        player.open(SOURCE, "a.dv", 0, true, () -> 7);
        FakeMPlayer first = process(0);
        waitFor(() -> first.url() != null);
        first.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffdv");
        FakeMPlayer mplayer = process(1);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffdv",
                "Starting playback...");
        waitFor(() -> events.info != null && !events.waiting);
        player.pause();
        player.seek(8.5, true);
        waitFor(() -> events.state == State.PAUSED && Math.abs(events.time - 8.48) < 1e-6 && !events.waiting);
        player.play();
        waitFor(() -> !mplayer.paused);
        assertEquals(8.48, mplayer.time, 1e-6);
        waitFor(() -> events.state == State.PLAYING && !events.waiting);
    }

    /**
     * Just the last of the times asked while a frame is searched is shown.
     */
    @Test
    public void testSeeksInARow() throws Exception {
        FakeMPlayer mplayer = start(false, 7);
        waitFor(() -> mplayer.paused);
        for (int i = 1; i <= 50; i++) {
            player.seek(i + 0.5, true);
        }
        waitFor(() -> Math.abs(events.time - 50.48) < 1e-6);
        Thread.sleep(200);
        assertEquals(50.48, mplayer.time, 1e-6);
        assertEquals(50.48, events.time, 1e-6);
        assertEquals(State.PAUSED, events.state);
    }

    /**
     * The video is shorter than the file tells: MPlayer ends while a frame after its
     * end is searched. It is started again, and its last frame is shown.
     */
    @Test
    public void testEndPassedInSearch() throws Exception {
        player.open(SOURCE, "a.mp4", 0, false, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Starting playback...");
        mplayer.end = 49.2;
        waitFor(() -> mplayer.paused);
        player.seek(55, true);
        FakeMPlayer again = process(1);
        again.end = 49.2;
        // Where MPlayer starts, near the end
        again.time = 48;
        waitFor(() -> again.url() != null);
        again.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Starting playback...");
        waitFor(() -> Math.abs(events.time - 49.2) < 1e-6 && !events.waiting);
        assertEquals(State.PAUSED, events.state);
        assertTrue(again.paused);
        assertEquals(2, processes());
        assertNull(events.failed);
        // Showed the last frame until then
        assertTrue(mplayer.killed);
    }

    /**
     * A file with the type of a video but just audio: nothing to search, and the
     * audio is never off.
     */
    @Test
    public void testVideoWithoutPictures() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video", "Starting playback...");
        mplayer.time = 3;
        waitFor(() -> events.time == 3);
        player.pause();
        waitFor(() -> mplayer.paused);
        player.seek(30.5, true);
        waitFor(() -> mplayer.sent("pausing_keep seek 30.500 2"));
        player.play();
        waitFor(() -> !mplayer.paused);
        assertFalse(mplayer.sent("pausing_keep_force switch_audio -2"));
        assertEquals(1, processes());
    }

    /**
     * The audio goes on after the end of the video: MPlayer can only go there
     * without the video.
     */
    @Test
    public void testAudioAfterVideo() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.end = 12;
        waitFor(() -> events.time == 0);
        player.seek(40, true);
        FakeMPlayer audio = process(1);
        assertTrue(audio.args.contains("-novideo"));
        assertEquals("40.000", audio.args.get(audio.args.indexOf("-ss") + 1));
        waitFor(() -> audio.url() != null);
        audio.tell("ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video", "Starting playback...");
        // It finds the time and plays
        waitFor(() -> audio.sent("pausing_keep_force volume 50.000 1") && !audio.paused);
        assertEquals(40, audio.heardFrom, 1e-6);
        assertFalse(mplayer.killed);
        audio.time = 40.5;
        waitFor(() -> events.time == 40.5);
        assertEquals(State.PLAYING, events.state);
        player.seek(50, true);
        waitFor(() -> audio.sent("pausing_keep seek 50.000 2"));
        waitFor(() -> !audio.paused);
        // Back to the video
        player.seek(5, true);
        FakeMPlayer video = process(2);
        assertTrue(video.args.contains("-wid"));
        assertEquals("5.000", video.args.get(video.args.indexOf("-ss") + 1));
        // Showed the last frame until now
        assertFalse(mplayer.killed);
        startAgain(2);
        waitFor(() -> mplayer.killed);
        waitFor(() -> !events.waiting && !video.paused);
        // Now it is known where the video ends: it goes there, without audio, to show
        // the last frame while just the audio is played
        player.seek(50, true);
        FakeMPlayer after = process(3);
        assertTrue(after.args.contains("-novideo"));
        List<String> commands = video.commands();
        assertEquals("get_property pause", commands.get(commands.size() - 1));
        assertTrue(commands.get(commands.size() - 2).matches("pausing_keep seek 1[12]\\.[0-9]+ 2"));
        assertTrue(Double.isNaN(video.heardFrom));
        video.tell("EOF code: 1");
        startAgain(3, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
        waitFor(() -> after.heardFrom == 50);
        waitFor(() -> events.state == State.PLAYING && !events.waiting);
        assertFalse(video.killed);
        assertEquals(4, processes());
    }

    /**
     * Asked to go back to the video while the MPlayer of just the audio, after its
     * end, starts: its pictures are seen, not its last frame.
     */
    @Test
    public void testBackToVideoWhileAudioStarts() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.end = 12;
        waitFor(() -> events.time == 0);
        player.seek(40, true);
        assertTrue(process(1).args.contains("-novideo"));
        player.seek(5, true);
        startAgain(1, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
        assertTrue(process(2).args.contains("-wid"));
        assertEquals("5.000", process(2).arg("-ss"));
    }

    /**
     * The search tells that the video ends before the time asked: the audio is
     * played from there, not from the end of the video. Then a step back shows its
     * last frame.
     */
    @Test
    public void testAudioFromAfterVideo() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.end = 12;
        // As at the end of some files: no other frame, but the file does not end
        mplayer.endsFile = false;
        waitFor(() -> events.time == 0);
        player.seek(40, true);
        FakeMPlayer audio = startAgain(1, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
        assertTrue(audio.args.contains("-novideo"));
        assertEquals("39.720", format(Double.parseDouble(audio.args.get(audio.args.indexOf("-ss") + 1))));
        waitFor(() -> !audio.paused && !Double.isNaN(audio.heardFrom));
        assertFalse(mplayer.killed);
        player.step(false);
        FakeMPlayer video = process(2);
        assertTrue(video.args.contains("-wid"));
        video.end = 12;
        video.time = 12;
        startAgain(2);
        waitFor(() -> events.state == State.PAUSED && events.time == 12 && !events.waiting);
        assertTrue(video.paused);
    }

    /**
     * The header tells an end of the video that is a bit after its last frame: a
     * step back from the audio after it shows that frame, and not the audio again.
     */
    @Test
    public void testStepBackToEndOfHeader() throws Exception {
        // 12 s, and 0.25 more
        byte[] file = VideoHeaderReaderTest.getMovie(new int[] { 300, 40 }, null);
        player.open(source(file, Integer.MAX_VALUE), "a.mp4", 0, true, () -> 7);
        String[] streams = { "ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_VIDEO_CODEC=ffh264", "ID_LENGTH=58.00" };
        startAgain(0, streams);
        waitFor(() -> events.info != null);
        Thread.sleep(300);
        player.seek(40, true);
        FakeMPlayer audio = startAgain(1, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
        assertTrue(audio.args.contains("-novideo"));
        player.step(false);
        FakeMPlayer video = process(2);
        assertEquals("12.250", video.arg("-ss"));
        video.end = 11.96;
        video.time = 11.96;
        startAgain(2, streams);
        FakeMPlayer again = process(3);
        assertTrue(again.args.contains("-wid"));
        assertEquals(11.96, Double.parseDouble(again.arg("-ss")), 0.041);
        again.end = 11.96;
        again.time = 11.96;
        startAgain(3, streams);
        waitFor(() -> events.state == State.PAUSED && Math.abs(events.time - 11.96) < 0.041 && !events.waiting);
        assertEquals(4, processes());
    }

    private static String format(double value) {
        return MPlayerClient.format(value);
    }

    /**
     * MPlayer does not answer, as it waits for a part of the item that can't be read
     * or its decoder does not end: if the user goes somewhere else, another MPlayer
     * does.
     */
    @Test
    public void testSeekWhileMPlayerDoesNotAnswer() throws Exception {
        player.silenceTime = 300;
        FakeMPlayer mplayer = start(true, 7);
        mplayer.answerTime = false;
        Thread.sleep(600);
        // Not by itself: it may just be slow
        assertEquals(1, processes());
        player.seek(10.5, true);
        FakeMPlayer other = process(1);
        assertTrue(mplayer.killed);
        assertEquals("10.500", other.arg("-ss"));
    }

    /**
     * What was asked was given up, as it was not answered in time, but the answers
     * come later: they are not those of the next search.
     */
    @Test
    public void testLateAnswers() throws Exception {
        player.lostQueryTime = 200;
        FakeMPlayer mplayer = start(false, 7);
        player.seek(5.05, true);
        waitFor(() -> mplayer.time == 5.04 && !events.waiting);
        for (double to : new double[] { 36.8, 12.4, 50 }) {
            mplayer.hold();
            player.seek(to / 2, true);
            Thread.sleep(500);
            player.seek(to, true);
            Thread.sleep(50);
            mplayer.release();
            waitFor(() -> Math.abs(mplayer.time - to) < 1e-6 && Math.abs(events.time - to) < 1e-6 && !events.waiting);
            Thread.sleep(300);
            assertEquals(to, mplayer.time, 1e-6);
            assertEquals(to, events.time, 1e-6);
        }
        assertEquals(1, processes());
    }

    /**
     * The end of a drag is not told: the frame of the last position is shown, not
     * the key frame seen meanwhile.
     */
    @Test
    public void testDragWithoutEnd() throws Exception {
        player.dragTimeout = 300;
        FakeMPlayer mplayer = start(false, 7);
        player.seek(20.5, false);
        waitFor(() -> mplayer.time == 22);
        waitFor(() -> mplayer.time == 20.48 && Math.abs(events.time - 20.48) < 1e-6);
    }

    /**
     * Asked to play while the place asked in the pause is still searched: the audio
     * from there was read silent, or not yet, so it is searched again to be heard.
     */
    @Test
    public void testPlayWhileSearchedInPause() throws Exception {
        for (boolean video : new boolean[] { false, true }) {
            synchronized (started) {
                started.clear();
            }
            events.info = null;
            player.open(SOURCE, video ? "a.mp4" : "a.opus", 0, false, video ? () -> 7 : null);
            FakeMPlayer mplayer = process(0);
            if (video) {
                startAgain(0, "ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_VIDEO_CODEC=ffh264", "ID_LENGTH=58.00");
            } else {
                startAgain(0, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
            }
            waitFor(() -> events.info != null && events.state == State.PAUSED && !events.waiting);
            mplayer.hold();
            player.seek(20.9, true);
            waitFor(() -> events.time == 20.9);
            player.play();
            waitFor(() -> events.state == State.PLAYING);
            assertTrue(mplayer.paused);
            mplayer.release();
            waitFor(() -> !mplayer.paused);
            // Just audio: from the page before that time
            assertEquals(video ? 20.9 : 20, mplayer.heardFrom, video ? 0.0401 : 1e-6);
            assertTrue(String.valueOf(mplayer.heardFrom), mplayer.heardFrom <= 20.9 + 1e-6);
        }
    }

    /**
     * The same after a step, though what was searched before it was to be played.
     */
    @Test
    public void testPlayWhileStepIsSearched() throws Exception {
        FakeMPlayer mplayer = startAt(20.9);
        waitFor(() -> !mplayer.paused);
        double shown = mplayer.time;
        mplayer.hold();
        player.step(false);
        waitFor(() -> events.state == State.PAUSED);
        player.play();
        waitFor(() -> events.state == State.PLAYING);
        int before = mplayer.count("get_property pause");
        mplayer.release();
        waitFor(() -> mplayer.count("get_property pause") > before);
        assertFalse(mplayer.paused);
        assertEquals(shown - 0.04, mplayer.heardFrom, 0.0401);
    }

    /**
     * The same while the frame is shown again, without its colors.
     */
    @Test
    public void testPlayWhileShownAgain() throws Exception {
        OpenGlOutput.reset(false);
        FakeMPlayer mplayer = startAt(20.9);
        player.pause();
        waitFor(() -> mplayer.paused && events.state == State.PAUSED);
        double shown = mplayer.time;
        mplayer.hold();
        player.setView(0, true, false);
        player.play();
        waitFor(() -> events.state == State.PLAYING);
        int before = mplayer.count("get_property pause");
        mplayer.release();
        waitFor(() -> mplayer.count("get_property pause") > before);
        assertFalse(mplayer.paused);
        assertTrue(mplayer.sent("pausing_keep saturation -100 1"));
        assertEquals(shown, mplayer.heardFrom, 0.0401);
    }

    /**
     * Audio sought while paused is found a bit before the time: when it is played,
     * not even earlier.
     */
    @Test
    public void testPlayAudioAfterPausedSeek() throws Exception {
        player.open(SOURCE, "a.opus", 0, false, null);
        FakeMPlayer mplayer = process(0);
        startAgain(0, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
        waitFor(() -> events.state == State.PAUSED && !events.waiting);
        player.seek(20.9, true);
        waitFor(() -> events.time == 20 && !events.waiting);
        player.play();
        waitFor(() -> !mplayer.paused);
        assertEquals(20, mplayer.heardFrom, 1e-6);
        assertEquals(20, events.time, 1e-6);
    }

    /**
     * The last frame of the video is not to be seen anymore as it is, and it can't
     * be shown in another way while just the audio is played.
     */
    @Test
    public void testGrayWhileAudioAfterVideo() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.end = 12;
        waitFor(() -> events.time == 0);
        player.seek(40, true);
        startAgain(1, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
        waitFor(() -> events.state == State.PLAYING && !events.waiting);
        assertFalse(mplayer.killed);
        player.setView(0, false, true);
        waitFor(() -> mplayer.killed);
        assertEquals(2, processes());
        assertEquals(State.PLAYING, events.state);
    }

    /**
     * To the end of the audio after the video, e.g. with the End key.
     */
    @Test
    public void testEndOfAudioAfterVideo() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.end = 12;
        waitFor(() -> events.time == 0);
        player.seek(58, true);
        FakeMPlayer audio = startAgain(1, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
        audio.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        assertEquals(58, events.time, 0);
        Thread.sleep(200);
        assertEquals(2, processes());
        // It shows the last frame
        assertFalse(mplayer.killed);
    }

    /**
     * The file was cut: there is nothing at the time asked, so the last frame is
     * shown.
     */
    @Test
    public void testCutFile() throws Exception {
        FakeMPlayer mplayer = start(false, 7);
        mplayer.end = 12;
        waitFor(() -> mplayer.paused);
        player.seek(40, true);
        FakeMPlayer audio = process(1);
        assertTrue(audio.args.contains("-novideo"));
        waitFor(() -> audio.url() != null);
        audio.tell("ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video", "Starting playback...", "EOF code: 1");
        FakeMPlayer video = process(2);
        assertTrue(video.args.contains("-wid"));
        video.end = 12;
        video.time = 12;
        waitFor(() -> video.url() != null);
        video.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Starting playback...");
        waitFor(() -> events.time == 12 && !events.waiting);
        assertEquals(State.PAUSED, events.state);
        // It is known now
        player.seek(30, true);
        waitFor(() -> events.time == 12);
        Thread.sleep(200);
        assertEquals(3, processes());
    }

    /**
     * Opens a file again after MPlayer ended or was replaced.
     */
    private FakeMPlayer startAgain(int index, String... lines) throws InterruptedException {
        FakeMPlayer mplayer = process(index);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell(lines.length > 0 ? lines
                : new String[] { "ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_LENGTH=58.00" });
        mplayer.tell("Starting playback...");
        return mplayer;
    }

    /**
     * MPlayer ends at a damaged part: it goes on after it.
     */
    @Test
    public void testGoOnAfterDamage() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 20;
        waitFor(() -> events.time == 20);
        mplayer.tell("EOF code: 1");
        FakeMPlayer second = process(1);
        assertEquals("20.300", second.args.get(second.args.indexOf("-ss") + 1));
        // With its audio at once: the exact frame is not needed
        assertEquals("50.000", second.args.get(second.args.indexOf("-volume") + 1));
        startAgain(1);
        // The damage is longer
        second.tell("EOF code: 1");
        FakeMPlayer third = process(2);
        assertEquals("22.000", third.args.get(third.args.indexOf("-ss") + 1));
        // The computer is slow: its time is known a bit later
        Thread.sleep(800);
        startAgain(2);
        waitFor(() -> third.sent(FrameSeek.QUERY));
        third.time = 22.4;
        waitFor(() -> events.time == 22.4);
        assertEquals(State.PLAYING, events.state);
        // When it is played again, it goes on from the same place
        third.time = 20;
        waitFor(() -> events.time == 20);
        third.tell("EOF code: 1");
        FakeMPlayer fourth = process(3);
        assertEquals("22.000", fourth.arg("-ss"));
        fourth.time = 22.4;
        startAgain(3);
        waitFor(() -> events.time == 22.4);
        // Another one just after it
        fourth.time = 23.1;
        waitFor(() -> events.time == 23.1);
        fourth.tell("EOF code: 1");
        FakeMPlayer fifth = process(4);
        assertEquals("23.400", fifth.arg("-ss"));
        assertNull(events.failed);
        // Asked to go back while it starts
        player.seek(5, true);
        startAgain(4);
        waitFor(() -> fifth.time > 4 && !fifth.paused);
        Thread.sleep(250);
        assertEquals(5, events.time, 0.3);
        assertEquals(5, processes());
    }

    /**
     * Just audio, dragged back as soon as it goes on after a damaged part: that is not
     * taken for a file that was cut.
     */
    @Test
    public void testDragAfterDamage() throws Exception {
        String[] audio = { "ID_AUDIO_ID=0", "ID_LENGTH=58.00" };
        player.open(SOURCE, "a.mp3", 0, true, null);
        FakeMPlayer mplayer = startAgain(0, audio);
        mplayer.time = 20;
        waitFor(() -> events.time == 20);
        mplayer.tell("EOF code: 1");
        FakeMPlayer second = process(1);
        second.time = 20.4;
        startAgain(1, audio);
        player.seek(7, false);
        waitFor(() -> second.sent("seek 7.000 2"));
        second.time = 7.1;
        waitFor(() -> events.time == 7.1);
        Thread.sleep(200);
        assertEquals(1, second.commands().stream().filter(c -> c.contains("seek")).count());
    }

    /**
     * The file was cut at 21 s, so there is no key frame to go on from, and MPlayer
     * goes back to the last one: the seconds after it are not played again.
     */
    @Test
    public void testEndOfCutFile() throws Exception {
        checkEndOfCutFile(18);
    }

    /**
     * Each frame is a key frame, so it goes back to the last one.
     */
    @Test
    public void testEndOfCutFileOfKeyFrames() throws Exception {
        checkEndOfCutFile(21);
    }

    /**
     * As its audio ended before, MPlayer waits for it at 0, forever.
     */
    @Test
    public void testStall() throws Exception {
        checkEndOfCutFile(0);
    }

    private void checkEndOfCutFile(double shown) throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 21;
        waitFor(() -> events.time == 21);
        mplayer.tell("EOF code: 1");
        FakeMPlayer second = process(1);
        second.time = shown;
        startAgain(1);
        // The last frame is searched, and played from a bit before it
        waitFor(() -> second.earliest < 21 && second.time > 20.6 && !second.paused);
        assertTrue(events.time > 20.6);
        second.time = 21;
        second.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        assertEquals(2, processes());
    }

    /**
     * Plays from a frame, near a time.
     */
    private FakeMPlayer startAt(double time) throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        int before = mplayer.count("get_property pause");
        player.seek(time, true);
        waitFor(() -> mplayer.count("get_property pause") > before);
        waitFor(() -> Math.abs(events.time - mplayer.time) < 1e-6);
        return mplayer;
    }

    /**
     * After the last picture just the sound goes on, and so does the time shown,
     * though MPlayer tells that of the picture. Its end is not taken for a damaged
     * part, or the sound would be played again.
     */
    @Test
    public void testSoundAfterVideo() throws Exception {
        FakeMPlayer mplayer = startAt(54.96);
        double last = mplayer.time;
        Thread.sleep(1000);
        assertEquals("It may be a damaged part", last, events.time, 1e-6);
        mplayer.tell("Possibly bad interleaving detected.");
        waitFor(() -> events.time > last + 1);
        assertEquals(State.PLAYING, events.state);
        player.pause();
        waitFor(() -> events.state == State.PAUSED);
        double paused = events.time;
        Thread.sleep(1200);
        assertEquals(paused, events.time, 0);
        player.play();
        waitFor(() -> events.time > paused + 0.2);
        assertTrue(events.time < paused + 1);
        // Not after the duration, if that is wrong
        waitFor(() -> events.time == 58);
        Thread.sleep(200);
        assertEquals(58, events.time, 0);
        assertEquals(State.PLAYING, events.state);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        Thread.sleep(200);
        assertEquals(1, processes());
        assertFalse(mplayer.isQuitting());
    }

    /**
     * With slides, MPlayer reads as far as needed, and it does not tell that there
     * are no pictures in what comes next.
     */
    @Test
    public void testSoundAfterSlides() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer first = process(0);
        waitFor(() -> first.url() != null);
        first.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_VIDEO_CODEC=ffh264", "ID_VIDEO_FPS=0.250");
        FakeMPlayer mplayer = process(1);
        assertTrue(mplayer.args.contains("-ni"));
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                "ID_VIDEO_FPS=0.250", "Starting playback...");
        waitFor(() -> events.time > 1);
        assertEquals(State.PLAYING, events.state);
    }

    /**
     * The end is also recognized if MPlayer did not tell that there are no more
     * pictures: then the time shown stands still.
     */
    @Test
    public void testEndAfterStillTime() throws Exception {
        FakeMPlayer mplayer = startAt(55.96);
        double last = mplayer.time;
        Thread.sleep(2000);
        assertEquals(last, events.time, 1e-6);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        Thread.sleep(200);
        assertEquals(1, processes());
    }

    /**
     * The steps are from the last picture, not from the time played after it.
     */
    @Test
    public void testStepWhileSoundGoesOn() throws Exception {
        FakeMPlayer mplayer = startAt(20);
        double last = mplayer.time;
        mplayer.tell("Possibly bad interleaving detected.");
        waitFor(() -> events.time > last + 1);
        player.step(false);
        waitFor(() -> Math.abs(events.time - (last - 0.04)) < 1e-6);
        assertEquals(State.PAUSED, events.state);
        // From there, and not from where the sound was
        player.play();
        waitFor(() -> !mplayer.paused);
        Thread.sleep(300);
        assertTrue(String.valueOf(events.time), events.time < last + 0.1);
    }

    /**
     * If MPlayer ends long before the end of the file, it goes on from the last
     * picture also after some sound without pictures.
     */
    @Test
    public void testDamageAfterSound() throws Exception {
        FakeMPlayer mplayer = startAt(20);
        double last = mplayer.time;
        mplayer.tell("Possibly bad interleaving detected.");
        waitFor(() -> events.time > last + 1);
        mplayer.tell("EOF code: 1");
        FakeMPlayer second = process(1);
        assertEquals(last + 0.3, Double.parseDouble(second.arg("-ss")), 0.001);
    }

    /**
     * Without sound, e.g. as it is played too fast for it, the time that stands
     * still is right.
     */
    @Test
    public void testStillWithoutSound() throws Exception {
        FakeMPlayer mplayer = startAt(20);
        mplayer.tell("Possibly bad interleaving detected.");
        player.setSpeed(16);
        double last = mplayer.time;
        Thread.sleep(1500);
        assertEquals(last, events.time, 1e-6);
    }

    /**
     * The file was cut: after some tries it is taken as the end.
     */
    @Test
    public void testCutFileWhilePlaying() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 20;
        waitFor(() -> events.time == 20);
        mplayer.tell("EOF code: 1");
        int tries = MPlayerClient.SKIPS.length;
        for (int i = 1; i <= tries; i++) {
            startAgain(i).tell("EOF code: 1");
        }
        waitFor(() -> events.state == State.ENDED);
        Thread.sleep(200);
        assertEquals("40.000", process(tries).arg("-ss"));
        assertEquals(1 + tries, processes());
        assertNull(events.failed);
    }

    /**
     * A timestamp after the end of the file, for which MPlayer would wait: the
     * frames are shown by their rate from there.
     */
    @Test
    public void testWrongTimestamp() throws Exception {
        player.stillTime = 300;
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 3.2;
        waitFor(() -> events.time == 3.2);
        mplayer.time = 50362;
        FakeMPlayer again = process(1);
        assertTrue(mplayer.killed);
        assertTrue(again.args.contains("-nocorrect-pts"));
        assertEquals("3.200", again.args.get(again.args.indexOf("-ss") + 1));
        waitFor(() -> events.time == 3.2);
        again.time = 3.3;
        startAgain(1);
        waitFor(() -> events.time == 3.3);
        assertEquals(State.PLAYING, events.state);
        assertEquals(2, processes());
    }

    /**
     * A still picture, e.g. in the recording of a screen: it is waited for the next
     * one, as the audio goes on.
     */
    @Test
    public void testStillPicture() throws Exception {
        player.stillTime = 200;
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 3.2;
        waitFor(() -> events.time == 3.2);
        mplayer.time = 27.2;
        waitFor(() -> events.time == 27.2);
        Thread.sleep(700);
        assertEquals(1, processes());
        assertFalse(mplayer.commands().stream().anyMatch(c -> c.contains("seek")));
    }

    /**
     * A pause of a recording without audio is skipped.
     */
    @Test
    public void testPauseOfRecording() throws Exception {
        player.stillTime = 200;
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = startAgain(0, "ID_VIDEO_ID=0", "ID_LENGTH=4000.00");
        mplayer.time = 3.2;
        waitFor(() -> events.time == 3.2);
        mplayer.time = 3603.2;
        waitFor(() -> mplayer.sent("seek 3603.200 2"));
        // The next frames come at once
        for (int i = 0; i < 8; i++) {
            mplayer.time = 3603.2 + i * 0.1;
            Thread.sleep(100);
        }
        waitFor(() -> events.time > 3603.8);
        assertEquals(1, processes());
        assertEquals(1, mplayer.commands().stream().filter(c -> c.contains("seek")).count());
    }

    /**
     * It does not go on after skipping it, so it is a wrong timestamp.
     */
    @Test
    public void testWrongTimestampWithoutAudio() throws Exception {
        player.stillTime = 200;
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = startAgain(0, "ID_VIDEO_ID=0", "ID_LENGTH=4000.00");
        mplayer.time = 3.2;
        waitFor(() -> events.time == 3.2);
        mplayer.time = 3603.2;
        waitFor(() -> mplayer.sent("seek 3603.200 2"));
        FakeMPlayer again = process(1);
        assertTrue(again.args.contains("-nocorrect-pts"));
        assertEquals("3.200", again.args.get(again.args.indexOf("-ss") + 1));
        assertEquals(1, mplayer.commands().stream().filter(c -> c.contains("seek")).count());
    }

    /**
     * If MPlayer does not answer, the search does not go on for ever.
     */
    @Test
    public void testLostAnswer() throws Exception {
        player.lostQueryTime = 300;
        FakeMPlayer mplayer = start(true, 7);
        waitFor(() -> events.time == 0);
        mplayer.answerTime = false;
        player.seek(20, true);
        waitFor(() -> mplayer.sent("pausing_keep_force switch_audio 0"));
        waitFor(() -> !mplayer.paused);
        assertEquals(State.PLAYING, events.state);
    }

    /**
     * What MPlayer tells may come after the beginning of a message of the decoder,
     * written by another thread.
     */
    @Test
    public void testLinesAfterOtherMessages() throws Exception {
        player.open(SOURCE, "a.avi", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        mplayer.answerTime = false;
        mplayer.tell("[mpeg4 @ 00007ff733941360]ID_LENGTH=58.00", "[mpeg4 @ 00007ff733941360]Starting playback...");
        waitFor(() -> events.info != null);
        assertEquals(58, events.info.duration(), 0);
        waitFor(() -> mplayer.sent(FrameSeek.QUERY));
        mplayer.tell("[mpeg4 @ 00007ff733941360][avi @ 0x7ff7337c2460] ANS_time_pos=12.480000");
        waitFor(() -> events.time == 12.48);
        // But not in other texts, e.g. the metadata of the file
        assertEquals("[title] ANS_time_pos=5", MPlayerClient.withoutPrefix("[title] ANS_time_pos=5"));
        assertEquals("[mpeg4 @ 00007ff733941360]Error at MB: 60",
                MPlayerClient.withoutPrefix("[mpeg4 @ 00007ff733941360]Error at MB: 60"));
        mplayer.tell("ANS_time_pos=57.96", "[mpeg4 @ 00007ff733941360]EOF code: 1  ");
        waitFor(() -> events.state == State.ENDED);
    }

    @Test
    public void testAudioOnly() throws Exception {
        FakeMPlayer mplayer = start(true, 0);
        assertTrue(mplayer.args.contains("-novideo"));
        assertFalse(mplayer.args.contains("-wid"));
        mplayer.time = 3;
        waitFor(() -> events.time == 3);
        // Pages of 2 s, as in Ogg: MPlayer goes to the next one, but nothing after the
        // time wanted may be lost
        player.seek(20.9, true);
        waitFor(() -> mplayer.count("get_property pause") == 1);
        assertEquals(20, mplayer.time, 1e-6);
        waitFor(() -> events.time == 20 && !events.waiting);
        assertEquals(State.PLAYING, events.state);
        // Its audio is never off nor at another speed
        assertFalse(mplayer.sent("pausing_keep_force switch_audio -2"));
        assertFalse(mplayer.sent("pausing_keep_force speed_set 100"));
    }

    /**
     * Audio opened at a time: silent until it is searched, and nothing is lost from
     * there on.
     */
    @Test
    public void testAudioFromATime() throws Exception {
        player.open(SOURCE, "a.opus", 20.9, true, null);
        FakeMPlayer mplayer = process(0);
        assertEquals("0.000", mplayer.args.get(mplayer.args.indexOf("-volume") + 1));
        mplayer.time = 22;
        startAgain(0, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
        waitFor(() -> mplayer.count("get_property pause") == 1);
        assertEquals(20, mplayer.time, 1e-6);
        assertEquals(20, mplayer.heardFrom, 1e-6);
        assertEquals(1, mplayer.count("pausing_keep_force volume 50.000 1"));
    }

    /**
     * Opened paused: silent until it is played, at the frame of the time asked.
     */
    @Test
    public void testStartPaused() throws Exception {
        player.open(SOURCE, "a.mp4", 20.5, false, () -> 7);
        FakeMPlayer mplayer = process(0);
        int volume = mplayer.args.indexOf("-volume");
        assertEquals("0.000", mplayer.args.get(volume + 1));
        assertEquals("20.500", mplayer.args.get(mplayer.args.indexOf("-ss") + 1));
        mplayer.time = 22;
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Starting playback...");
        waitFor(() -> events.state == State.PAUSED && Math.abs(events.time - 20.48) < 1e-6 && !events.waiting);
        assertTrue(mplayer.paused);
        assertFalse(mplayer.sent("pausing_keep_force volume 50.000 1"));
        player.play();
        waitFor(() -> !mplayer.paused);
        assertTrue(mplayer.sent("pausing_keep_force volume 50.000 1"));
        assertEquals(20.48, mplayer.heardFrom, 1e-6);
    }

    /**
     * MPlayer pauses at the first frame by itself: when it is told to pause, it
     * shows another one before.
     */
    @Test
    public void testStartPausedAtFirstFrame() throws Exception {
        FakeMPlayer mplayer = start(false, 7);
        assertEquals("pausing loadfile " + mplayer.url(), mplayer.commands().get(0));
        assertEquals("0.000", mplayer.args.get(mplayer.args.indexOf("-volume") + 1));
        waitFor(() -> events.state == State.PAUSED && !events.waiting);
        Thread.sleep(200);
        assertTrue(mplayer.paused);
        assertEquals(0, mplayer.time, 0);
        assertEquals(0, events.time, 0);
        assertFalse(mplayer.sent("frame_step"));
        // What was read of the audio was silent: it is played from its beginning
        player.play();
        waitFor(() -> !mplayer.paused);
        assertEquals(0, mplayer.heardFrom, 0);
        assertEquals(0, mplayer.time, 0);
        // To 0 it would go after the first key frame in some files
        assertTrue(mplayer.sent("pausing_keep seek -100.000 2"));
        assertFalse(mplayer.sent("pausing_keep_force switch_audio -2"));
        // Not again after another pause
        player.pause();
        waitFor(() -> mplayer.paused);
        int seeks = (int) mplayer.commands().stream().filter(c -> c.contains(" seek ")).count();
        player.play();
        waitFor(() -> !mplayer.paused);
        assertEquals(seeks, mplayer.commands().stream().filter(c -> c.contains(" seek ")).count());
    }

    /**
     * Just the audio, opened paused: MPlayer already read its beginning, silent.
     */
    @Test
    public void testStartAudioPaused() throws Exception {
        for (double from : new double[] { 0, 21 }) {
            synchronized (started) {
                started.clear();
            }
            events.info = null;
            player.open(SOURCE, "a.opus", from, false, null);
            FakeMPlayer mplayer = process(0);
            startAgain(0, "ID_AUDIO_ID=0", "ID_LENGTH=58.00", "Video: no video");
            waitFor(() -> events.info != null && events.state == State.PAUSED && !events.waiting);
            assertTrue(mplayer.paused);
            assertTrue(Double.isNaN(mplayer.heardFrom));
            player.play();
            waitFor(() -> !mplayer.paused);
            assertEquals(from == 0 ? 0 : 20, mplayer.heardFrom, 1e-6);
            assertEquals(1, mplayer.count("pausing_keep_force volume 50.000 1"));
        }
    }

    /**
     * Asked to play, or to pause, while MPlayer starts.
     */
    @Test
    public void testChangedWhileStarting() throws Exception {
        player.open(SOURCE, "a.mp4", 0, false, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        player.play();
        startAgain(0);
        waitFor(() -> !mplayer.paused);
        assertEquals(0, mplayer.heardFrom, 0);
        waitFor(() -> events.state == State.PLAYING && !events.waiting);
        // Though its codec was not told
        assertTrue(events.info.hasVideo());
        player.open(SOURCE, "b.mp4", 0, true, () -> 7);
        FakeMPlayer other = process(1);
        waitFor(() -> other.url() != null);
        assertEquals("50.000", other.args.get(other.args.indexOf("-volume") + 1));
        player.pause();
        startAgain(1);
        waitFor(() -> other.paused);
        waitFor(() -> events.state == State.PAUSED && !events.waiting);
        assertEquals("loadfile " + other.url(), other.commands().get(0));
        // Heard as asked meanwhile
        player.open(SOURCE, "c.mp4", 0, true, () -> 7);
        FakeMPlayer third = process(2);
        player.seek(0, true);
        player.setSpeed(2);
        player.setVolume(0);
        startAgain(2);
        waitFor(() -> third.sent("pausing_keep_force speed_set 2.000"));
        waitFor(() -> third.sent("pausing_keep_force volume 0.000 1"));
        // The step was from another frame
        player.open(SOURCE, "d.mp4", 0, false, () -> 7);
        FakeMPlayer fourth = process(3);
        player.step(true);
        player.seek(20, true);
        startAgain(3);
        waitFor(() -> fourth.time == 20);
        Thread.sleep(200);
        assertEquals(20, fourth.time, 0);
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
        assertEquals(Messages.getString("MediaPlayer.NotMedia") + "\n[mov,mp4,m4a,3gp,3g2,mj2] moov atom not found",
                events.failed);
        Thread.sleep(300);
        assertEquals(1, processes());
    }

    /**
     * Of a file with its header and nothing else: it ends at once, also when it goes
     * on from later as if it was damaged.
     */
    @Test
    public void testOnlyHeader() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        int starts = 3 + MPlayerClient.SKIPS.length;
        for (int i = 0; i < starts; i++) {
            FakeMPlayer mplayer = process(i);
            waitFor(() -> mplayer.url() != null);
            mplayer.pictures = false;
            mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=1", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                    "Starting playback...", "EOF code: 1");
        }
        waitFor(() -> events.failed != null);
        assertEquals(Messages.getString("MediaPlayer.NothingDecoded"), events.failed);
        assertEquals(starts, processes());
    }

    /**
     * MPlayer does not answer the query sent after the file if its address can't be opened,
     * e.g. as the item can't be read anymore: it is told at once anyway.
     */
    @Test
    public void testAddressNotOpened() throws Exception {
        player.open(SOURCE, "a.mp3", 0, true, null);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        // In the name of a file
        mplayer.tell("Failed to open http://127.0.0.1/a.mp3.");
        Thread.sleep(100);
        assertNull(events.failed);
        mplayer.tell("Failed to open " + mplayer.url() + ".");
        waitFor(() -> events.failed != null);
        assertEquals(1, processes());
    }

    /**
     * It has nothing else to tell of some files, and that must not be shown.
     */
    @Test
    public void testNotMedia() throws Exception {
        player.open(SOURCE, "a.mov", 0, true, null);
        process(0).tell("LAVF_header: av_open_input_stream() failed", "nop_streaming_read error : No error",
                "ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertEquals(Messages.getString("MediaPlayer.NotMedia"), events.failed);
    }

    /**
     * The header is read with the stream that gives the file to MPlayer, opened just
     * once, and not anymore when another file is played.
     */
    @Test
    public void testHeaderReadWithTheFile() throws Exception {
        ByteBuffer file = ByteBuffer.allocate(3 << 20);
        int index = file.capacity() - 1000;
        file.put(MEDIA);
        file.putInt(index - MEDIA.length).put("mdat".getBytes(StandardCharsets.US_ASCII));
        file.position(index);
        file.putInt(1000).put("moov".getBytes(StandardCharsets.US_ASCII));
        TestSource item = new TestSource(file.array());
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        item.before = (position, length) -> {
            if (position + length > index) {
                reached.countDown();
                TestSource.await(goOn);
            }
        };
        player.open(item, "a.mp4", 0, true, () -> 7);
        assertTrue(reached.await(10, TimeUnit.SECONDS));
        assertTrue(isReadingHeader());
        player.open(SOURCE, "b.mp4", 0, true, null);
        // Also while what it waited for is being read
        waitFor(() -> !isReadingHeader());
        assertEquals(1, item.getOpen());
        goOn.countDown();
        waitFor(() -> item.getOpen() == 0);
        assertEquals(1, item.opened.get());
        assertEquals(0, item.misused.get());
    }

    private static boolean isReadingHeader() {
        return Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().equals("MPlayerClient-header"));
    }

    /**
     * FFmpeg refuses the whole file because of the table of its sound: MPlayer is
     * started again with the other tracks hidden. Just once.
     */
    @Test
    public void testRepairedHeader() throws Exception {
        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/video/colors_tones.mp4")) {
            bytes = in.readAllBytes();
        }
        int sound = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("smhd");
        bytes[new String(bytes, StandardCharsets.ISO_8859_1).indexOf("stsd", sound) + 8] = 0x40;
        // Its name is wrong, but its type was found
        player.open(MediaStreamServerTest.item(source(bytes, Integer.MAX_VALUE), "mp4"), "a.jpg", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        String url = mplayer.url();
        assertTrue(url, url.endsWith("/media.mp4"));
        mplayer.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        FakeMPlayer again = process(1);
        assertTrue(mplayer.killed);
        waitFor(() -> again.url() != null);
        assertFalse(url.equals(again.url()));
        assertTrue(again.url(), again.url().endsWith("/media.mp4"));
        byte[] seen;
        try (InputStream in = URI.create(again.url()).toURL().openStream()) {
            seen = in.readAllBytes();
        }
        assertEquals(bytes.length, seen.length);
        // The track of the sound has another type
        String text = new String(seen, StandardCharsets.ISO_8859_1);
        assertEquals(text.indexOf("trak"), text.lastIndexOf("trak"));
        assertNull(events.failed);
        again.tell("ID_VIDEO_ID=0", "ID_VIDEO_CODEC=ffh264", "ID_VIDEO_WIDTH=640", "ID_VIDEO_HEIGHT=360",
                "ID_LENGTH=8.00", "Starting playback...");
        waitFor(() -> events.info != null);
        // It is told that there is audio, and that it is not played
        assertEquals(1, events.info.audioTracks().size());
        assertEquals(-1, events.info.audioTrack());
    }

    /**
     * Files of audio, played without a window, are repaired too, but not if that would
     * leave just the pictures of a video, which are not seen.
     */
    @Test
    public void testRepairedHeaderOfSound() throws Exception {
        byte[] good = HeaderRepairTest.getAsf(false);
        byte[] bytes = good.clone();
        bytes[3] ^= 0x55;
        player.open(new TestSource(bytes), "a.wma", 0, true, null);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        FakeMPlayer again = process(1);
        waitFor(() -> again.url() != null);
        try (InputStream in = URI.create(again.url()).toURL().openStream()) {
            assertArrayEquals(good, in.readAllBytes());
        }
        assertNull(events.failed);

        byte[] video;
        try (InputStream in = getClass().getResourceAsStream("/video/colors_tones.mp4")) {
            video = in.readAllBytes();
        }
        int sound = new String(video, StandardCharsets.ISO_8859_1).indexOf("smhd");
        video[new String(video, StandardCharsets.ISO_8859_1).indexOf("stsd", sound) + 8] = 0x40;
        player.open(new TestSource(video), "a.mp4", 0, true, null);
        FakeMPlayer other = process(2);
        waitFor(() -> other.url() != null);
        other.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertEquals(3, processes());
    }

    /**
     * The table of the sound is in a bad sector: MPlayer gets zeros for it, and what
     * repairs the header must not give up there.
     */
    @Test
    public void testRepairedHeaderInBadSector() throws Exception {
        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/video/colors_tones.mp4")) {
            bytes = in.readAllBytes();
        }
        // The sector begins after the start of the track, with something before it
        int movie = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("moov") - 4;
        int sound = new String(bytes, StandardCharsets.ISO_8859_1).lastIndexOf("trak") - 4;
        int more = 8192 - 300 - sound;
        ByteBuffer file = ByteBuffer.allocate(bytes.length + more);
        file.put(bytes, 0, sound).putInt(more).put("free".getBytes(StandardCharsets.US_ASCII));
        file.position(sound + more).put(bytes, sound, bytes.length - sound);
        file.putInt(movie, file.getInt(movie) + more);
        TestSource item = new TestSource(file.array()).unreadable(8192, 8193);
        player.open(item, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        FakeMPlayer again = process(1);
        waitFor(() -> again.url() != null);
        byte[] seen;
        try (InputStream in = URI.create(again.url()).toURL().openStream()) {
            seen = in.readAllBytes();
        }
        assertEquals("free", new String(seen, sound + more + 4, 4, StandardCharsets.US_ASCII));
        assertNull(events.failed);
        assertEquals(0, item.misused.get());
        // It can't be opened with it either
        again.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertEquals(2, processes());
    }

    /**
     * A file for which MPlayer needs more memory than it may use: it is told, and
     * MPlayer is not started again to be refused it once more.
     */
    @Test
    public void testMemoryLimit() throws Exception {
        String message = MessageFormat.format(Messages.getString("MediaPlayer.MemoryLimit"), 512L);
        assertTrue(message, message.contains("512"));
        player.open(SOURCE, "a.mp4", 0, true, null);
        FakeMPlayer opening = process(0);
        opening.memoryLimit = 512;
        opening.tell("moov atom: error", "ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertEquals(message, events.failed);

        // It crashes while it plays
        events.failed = null;
        player.open(SOURCE, "b.mp4", 0, true, null);
        FakeMPlayer playing = process(1);
        playing.tell("Starting playback...");
        waitFor(() -> events.state == State.PLAYING && !events.waiting);
        playing.memoryLimit = 512;
        playing.handler.exited(1);
        // The threads of the decoder hold a frame each: once with less of them
        FakeMPlayer again = process(2);
        assertTrue(again.arg("-lavdopts"), again.arg("-lavdopts").endsWith("low_delay"));
        assertNull(events.failed);
        again.memoryLimit = 512;
        again.handler.exited(1);
        waitFor(() -> events.failed != null);
        assertEquals(message, events.failed);
        assertEquals(3, processes());
    }

    @Test
    public void testStartTimeout() throws Exception {
        player.startTimeout = 300;
        player.open(SOURCE, "a.mp4", 0, true, null);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.killed);
        waitFor(() -> events.failed != null);
        assertEquals(Messages.getString("MediaPlayer.NotAnswering"), events.failed);
        // As MPlayer ends when killed
        mplayer.handler.exited(1);
        Thread.sleep(300);
        assertEquals(1, processes());
    }

    /**
     * With OpenGL, how the video is shown is changed without starting MPlayer again
     * nor showing another frame, also as the file tells.
     */
    @Test
    public void testView() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        mplayer.tell("ID_VIDEO_ID=0", "ID_VID_0_ROTATE=90.000000", "ID_VIDEO_WIDTH=1440", "ID_VIDEO_HEIGHT=1080",
                "ID_VIDEO_CODEC=ffh264", "Starting playback...",
                "VO: [gl_nosw] 1440x1080 => 1920x1080 Planar YV12");
        String update = "pausing_keep_force gamma 0 1";
        waitFor(() -> mplayer.count(update) == 1);
        // As it is shown
        waitFor(() -> events.info != null && events.info.width() == 1080 && events.info.height() == 1920);
        player.pause();
        waitFor(() -> mplayer.paused);
        double at = mplayer.time;
        player.setView(1, true, false);
        waitFor(() -> mplayer.count(update) == 2);
        player.setView(1, true, true);
        waitFor(() -> mplayer.count(update) == 3);
        player.setZoom(2, 0.3, 0.3);
        waitFor(() -> mplayer.count(update) == 4);
        assertEquals(at, mplayer.time, 0);
        assertTrue(mplayer.paused);
        assertEquals(1, processes());
    }

    /**
     * OpenGL does not work: MPlayer is started again with another output, and with
     * it from the start for the next files.
     */
    @Test
    public void testOutputFailed() throws Exception {
        player.open(SOURCE, "a.mp4", 3, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        mplayer.tell("Starting playback...", "[gl] fragment program functions missing!");
        FakeMPlayer other = process(1);
        assertTrue(mplayer.killed);
        assertEquals("direct3d,gl,", other.args.get(other.args.indexOf("-vo") + 1));
        assertEquals("3.000", other.args.get(other.args.indexOf("-ss") + 1));
        assertNull(events.failed);
        player.open(SOURCE, "b.mp4", 0, true, () -> 7);
        FakeMPlayer next = process(2);
        assertEquals("direct3d,gl,", next.args.get(next.args.indexOf("-vo") + 1));
    }

    /**
     * MPlayer does not take any command while it waits for the item: the picture
     * that must be blurred is hidden meanwhile.
     */
    @Test
    public void testBlurWhileBusy() throws Exception {
        FakeMPlayer mplayer = start(true, 7, "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        waitFor(() -> events.time == 0);
        // Usually it is done at once
        player.setView(0, false, true);
        waitFor(() -> isProgram(mplayer, false, true));
        player.setView(0, false, false);
        waitFor(() -> isProgram(mplayer, false, false));
        Thread.sleep(500);
        assertFalse(events.hidden);
        mplayer.busy = true;
        long askedAt = System.currentTimeMillis();
        player.setView(0, false, true);
        waitFor(() -> events.hidden);
        assertTrue(events.hiddenAt - askedAt + " ms", events.hiddenAt - askedAt >= 300);
        Thread.sleep(300);
        assertTrue(events.hidden);
        assertEquals(1, processes());
        mplayer.busy = false;
        mplayer.tell("ANS_panscan=1.000000");
        waitFor(() -> !events.hidden);
        // While another frame is searched, at once
        player.setView(0, false, false);
        waitFor(() -> isProgram(mplayer, false, false));
        mplayer.busy = true;
        mplayer.answerTime = false;
        player.seek(20, true);
        askedAt = System.currentTimeMillis();
        player.setView(0, false, true);
        waitFor(() -> events.hidden);
        assertTrue(events.hiddenAt - askedAt + " ms", events.hiddenAt - askedAt < 250);
        mplayer.busy = false;
        mplayer.answerTime = true;
        mplayer.tell("ANS_time_pos=" + mplayer.time, "ANS_panscan=1.000000");
        waitFor(() -> !events.hidden);
        // Another file, before it answers
        player.setView(0, false, false);
        waitFor(() -> isProgram(mplayer, false, false));
        mplayer.busy = true;
        player.setView(0, true, false);
        waitFor(() -> events.hidden);
        player.open(SOURCE, "b.mp4", 0, true, () -> 7);
        waitFor(() -> !events.hidden);
        // Not more hidden than it was
        FakeMPlayer next = process(1);
        waitFor(() -> next.url() != null);
        next.tell("ID_VIDEO_ID=0", "ID_VIDEO_CODEC=ffh264", "VO: [gl_nosw] 4x2 => 4x2 Planar YV12",
                "Starting playback...");
        next.busy = true;
        player.setView(0, false, false);
        Thread.sleep(600);
        assertFalse(events.hidden);
    }

    /**
     * @return if the program given to MPlayer shows a picture of 4x2 pixels in this
     *         way.
     */
    private static boolean isProgram(FakeMPlayer mplayer, boolean gray, boolean blur) {
        String program = VideoShader.write(new VideoShader.Picture(4, 2, 2, 8, false), VideoColors.UNKNOWN,
                new VideoShader.View(0, gray, blur, 1, 0.5, 0.5));
        // It has empty lines to have always the same size
        return readProgram(mplayer).replaceAll("\n+", "\n").equals(program);
    }

    /**
     * @return the program with which a video is shown.
     */
    private static String readProgram(FakeMPlayer mplayer) {
        String output = mplayer.arg("-vo");
        try {
            return Files.readString(
                    new File(ProgramFile.getFolder(), output.substring(output.lastIndexOf('=') + 1)).toPath());
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Another file is seen whole.
     */
    @Test
    public void testZoom() throws Exception {
        String enlarged = "MUL fit, fit, {0.250000000, 0.250000000";
        FakeMPlayer mplayer = start(true, 7, "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        player.setZoom(4, 0.5, 0.5);
        waitFor(() -> readProgram(mplayer).contains(enlarged));
        player.open(SOURCE, "b.mp4", 0, true, () -> 7);
        FakeMPlayer next = process(1);
        waitFor(() -> next.url() != null);
        next.tell("ID_VIDEO_ID=0", "ID_VIDEO_CODEC=ffh264", "VO: [gl_nosw] 4x2 => 4x2 Planar YV12",
                "Starting playback...");
        waitFor(() -> readProgram(next).contains("MUL fit, fit"));
        assertFalse(readProgram(next).contains(enlarged));
    }

    /**
     * OpenGL worked before: just the video that fails is shown in the other way.
     */
    @Test
    public void testOutputFailedWithOneVideo() throws Exception {
        FakeMPlayer mplayer = start(true, 7, "VO: [gl_nosw] 4x2 => 4x2 Planar YV12");
        waitFor(() -> mplayer.sent("pausing_keep_force get_property panscan"));
        mplayer.tell("[gl] Error compiling fragment program, make sure your card supports");
        assertEquals("direct3d,gl,", process(1).arg("-vo"));
        assertNull(events.failed);
        player.open(SOURCE, "b.mp4", 0, true, () -> 7);
        assertTrue(process(2).arg("-vo").startsWith("gl_nosw"));
    }

    /**
     * MPlayer ends when it first uses OpenGL, e.g. for an error of its driver.
     */
    @Test
    public void testOutputCrashed() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.handler.exited(-1073741819);
        // It may be the decoder: first without frame threads
        FakeMPlayer again = process(1);
        assertEquals(mplayer.arg("-vo").split("=")[0], again.arg("-vo").split("=")[0]);
        assertEquals(mplayer.arg("-lavdopts") + ":o=flags=+low_delay", again.arg("-lavdopts"));
        waitFor(() -> again.url() != null);
        again.handler.exited(-1073741819);
        // It was not
        FakeMPlayer other = process(2);
        assertEquals("direct3d,gl,", other.arg("-vo"));
        assertEquals(mplayer.arg("-lavdopts"), other.arg("-lavdopts"));
        assertNull(events.failed);
    }

    /**
     * How a file is played the first time, and what tells when pictures are shown.
     */
    @Test
    public void testUsualStart() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        assertEquals("lavf", mplayer.arg("-demuxer"));
        assertEquals("o=protocol_whitelist=none", mplayer.arg("-lavfdopts"));
        assertTrue(mplayer.arg("-lavdopts"), mplayer.arg("-lavdopts").matches("threads=[0-9]+:wait_keyframe"));
        assertNull(mplayer.arg("-codecs-file"));
        assertNull(mplayer.arg("-vid"));
        // Before all other filters, whatever the arguments are
        assertEquals(List.of("-vf-pre", "fixpts=print:autostart=-1"),
                mplayer.args.subList(mplayer.args.size() - 2, mplayer.args.size()));
        mplayer.tell("[h264 @ 00007ff733941360]PTS: 0.040000", "ANS_filename=media.mp4");
        waitFor(() -> events.time == 0);
        assertEquals(1, processes());
        // Just audio
        player.open(SOURCE, "b.mp3", 0, true, null);
        assertFalse(process(1).args.contains("-vf-pre"));
    }

    @Test
    public void testMoreCodecs() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=1", "ID_LENGTH=58.00",
                "Cannot find codec matching selected -vo and video format 0x39307076.");
        FakeMPlayer again = process(1);
        assertTrue(mplayer.killed);
        assertEquals("codecs.conf", again.arg("-codecs-file"));
        assertEquals(mplayer.arg("-lavdopts"), again.arg("-lavdopts"));
        // It is still told as opening
        assertTrue(events.waiting);
        waitFor(() -> again.url() != null);
        again.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=1", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffav1",
                "Starting playback...");
        again.time = 2;
        waitFor(() -> events.time == 2);
        // The other track of audio is not known, not even with the list
        again.tell("Cannot find codec for audio format 0x123.");
        waitFor(() -> events.info.audioTrack() == -1);
        assertEquals(1, events.info.audioTracks().size());
        assertEquals(2, processes());
        assertNull(events.failed);
    }

    /**
     * The threads of the decoder write the beginnings of their messages apart.
     */
    @Test
    public void testPictureToldAfterAMessage() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.pictures = false;
        mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Starting playback...",
                "[h264 @ 00007ff733941360]PTS: 0.000000", "ANS_filename=media.mp4");
        mplayer.time = 2;
        waitFor(() -> events.time == 2);
        assertEquals(1, processes());
    }

    /**
     * MPlayer opens some damaged files and shows nothing, without telling it.
     */
    @Test
    public void testNothingShown() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        for (int i = 0; i < 2; i++) {
            FakeMPlayer mplayer = process(i);
            assertEquals(i == 0, mplayer.arg("-lavdopts").endsWith(":wait_keyframe"));
            assertEquals(i == 0 ? null : "codecs.conf", mplayer.arg("-codecs-file"));
            waitFor(() -> mplayer.url() != null);
            mplayer.pictures = false;
            mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Audio: no sound", "Starting playback...",
                    "Error while decoding frame!", "ANS_filename=media.mp4");
        }
        waitFor(() -> events.failed != null);
        assertEquals(Messages.getString("MediaPlayer.NothingDecoded") + "\nError while decoding frame!",
                events.failed);
        assertTrue(process(1).killed);
        // Asked again, it is as at the end
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(2);
        waitFor(() -> mplayer.url() != null);
        events.failed = null;
        mplayer.pictures = false;
        mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Audio: no sound", "Starting playback...",
                "ANS_filename=media.mp4");
        waitFor(() -> events.failed != null);
        assertEquals(3, processes());
    }

    @Test
    public void testNothingShownWithAudio() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        for (int i = 0; i < 3; i++) {
            FakeMPlayer mplayer = process(i);
            // As usual again at last
            assertEquals(i != 1, mplayer.arg("-lavdopts").endsWith(":wait_keyframe"));
            waitFor(() -> mplayer.url() != null);
            mplayer.pictures = false;
            mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=1", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                    "Starting playback...", "ANS_filename=media.mp4");
        }
        // The audio is played, and maybe pictures come later
        FakeMPlayer last = process(2);
        waitFor(() -> last.sent("pausing_keep_force get_property percent_pos"));
        last.tell("ANS_percent_pos=12");
        last.time = 3;
        waitFor(() -> events.time == 3);
        assertNull(events.failed);
        assertEquals(3, processes());
        assertTrue(events.info.hasVideo());
        // And they came
        last.tell("PTS: 0.000000", "ANS_percent_pos=99");
        Thread.sleep(200);
        assertEquals(3, processes());
    }

    /**
     * Opens a video of which no picture can be decoded, though the whole file was
     * read.
     *
     * @return the MPlayer that plays just its sound.
     */
    private FakeMPlayer startWithoutPictures() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        for (int i = 0; i < 3; i++) {
            FakeMPlayer mplayer = process(i);
            waitFor(() -> mplayer.url() != null);
            mplayer.pictures = false;
            mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=1", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264",
                    "ID_VIDEO_WIDTH=640", "ID_VIDEO_HEIGHT=480", "Starting playback...", "ANS_filename=media.mp4");
        }
        FakeMPlayer last = process(2);
        waitFor(() -> last.sent("pausing_keep_force get_property percent_pos"));
        assertTrue(events.info.hasVideo());
        last.tell("ANS_percent_pos=99");
        return process(3);
    }

    /**
     * Just the sound is played, and it is told that there are no pictures.
     */
    @Test
    public void testNoPictures() throws Exception {
        FakeMPlayer mplayer = startWithoutPictures();
        assertTrue(mplayer.args.contains("-novideo"));
        startAgain(3);
        waitFor(() -> !events.info.hasVideo());
        assertTrue(events.info.isVideoLost());
        mplayer.time = 3;
        waitFor(() -> events.time == 3);
        // Seeks do not start another one
        player.seek(30, true);
        waitFor(() -> mplayer.commands().stream().anyMatch(c -> c.contains("seek ")));
        player.play();
        Thread.sleep(2000);
        mplayer.time = 57.9;
        waitFor(() -> events.time == 57.9);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        assertNull(events.failed);
        assertEquals(4, processes());
    }

    /**
     * The sound can't be decoded either: it ends at once, also from later.
     */
    @Test
    public void testNoPicturesNorSound() throws Exception {
        startWithoutPictures();
        int starts = 4 + MPlayerClient.SKIPS.length;
        for (int i = 3; i < starts; i++) {
            startAgain(i).tell("[aac @ 00007ff733941360]Error decoding AAC frame header.", "EOF code: 1");
        }
        waitFor(() -> events.failed != null);
        String start = Messages.getString("MediaPlayer.NothingDecoded") + "\n[aac] ";
        assertTrue(events.failed, events.failed.startsWith(start));
        assertEquals(starts, processes());
    }

    @Test
    public void testNothingShownUntilTheEnd() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        for (int i = 0; i < 2; i++) {
            FakeMPlayer mplayer = process(i);
            waitFor(() -> mplayer.url() != null);
            mplayer.pictures = false;
            mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Audio: no sound", "Starting playback...",
                    "EOF code: 1");
        }
        waitFor(() -> events.failed != null);
        assertEquals(Messages.getString("MediaPlayer.NothingDecoded"), events.failed);
        assertEquals(2, processes());
    }

    /**
     * While it finds nothing to show it does not answer: what counts is what it
     * worked, as a file may be slow to read.
     */
    @Test
    public void testWorkingInVain() throws Exception {
        player.nothingShownTime = 200;
        player.giveUpTime = 400;
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer first = process(0);
        waitFor(() -> first.url() != null);
        first.pictures = false;
        first.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Audio: no sound", "Starting playback...");
        Thread.sleep(600);
        assertEquals(1, processes());
        first.workTime = 1000;
        FakeMPlayer second = process(1);
        assertFalse(second.arg("-lavdopts").endsWith(":wait_keyframe"));
        waitFor(() -> second.url() != null);
        second.pictures = false;
        long begin = System.currentTimeMillis();
        second.workTime = 1000;
        second.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Audio: no sound", "Starting playback...");
        waitFor(() -> events.failed != null);
        assertTrue(System.currentTimeMillis() - begin >= 400);
        assertEquals(2, processes());
        // With a picture it may work for as long as it wants
        events.failed = null;
        player.open(source(MEDIA, Integer.MAX_VALUE), "b.mp4", 0, true, () -> 7);
        FakeMPlayer other = process(2);
        waitFor(() -> other.url() != null);
        other.workTime = 1000;
        other.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "Starting playback...");
        Thread.sleep(600);
        assertEquals(3, processes());
        assertNull(events.failed);
    }

    /**
     * Some decoders crash at random with frame threads.
     */
    @Test
    public void testDecoderCrashed() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 12.52;
        waitFor(() -> events.time == 12.52);
        mplayer.handler.exited(-1073741819);
        FakeMPlayer again = process(1);
        assertTrue(again.arg("-lavdopts"), again.arg("-lavdopts").endsWith(":o=flags=+low_delay"));
        assertEquals("12.520", again.arg("-ss"));
        assertTrue(again.arg("-vo").startsWith("gl_nosw:"));
        assertNull(events.failed);
        // The next time that file is opened it starts like that
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        assertEquals(again.arg("-lavdopts"), process(2).arg("-lavdopts"));
        // Others don't
        player.open(source(MEDIA, Integer.MAX_VALUE), "b.mp4", 0, true, () -> 7);
        assertEquals(mplayer.arg("-lavdopts"), process(3).arg("-lavdopts"));
        assertEquals(4, processes());
    }

    /**
     * MPEG transport streams are played after their damaged parts.
     */
    @Test
    public void testTransportStream() throws Exception {
        byte[] packets = new byte[188 * 20];
        for (int i = 0; i < packets.length; i += 188) {
            packets[i] = 0x47;
        }
        player.open(source(packets, Integer.MAX_VALUE), "a.ts", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        assertEquals("o=protocol_whitelist=none,resync_size=268435456", mplayer.arg("-lavfdopts"));
        player.open(SOURCE, "b.mp4", 0, true, () -> 7);
        assertEquals("o=protocol_whitelist=none", process(1).arg("-lavfdopts"));
    }

    /**
     * The header of the file is read before MPlayer is started: it may tell that the
     * decoder must hold more frames.
     */
    @Test
    public void testHeldFrames() throws Exception {
        IStreamSource source = source(VideoHeaderReaderTest.ambarellaMp4(), Integer.MAX_VALUE);
        player.headerTimeout = 5000;
        player.open(source, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        assertTrue(mplayer.arg("-lavdopts"), mplayer.arg("-lavdopts").endsWith(":wait_keyframe:o=has_b_frames=2"));
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=58.00", "ID_VIDEO_CODEC=ffh264", "Starting playback...");
        waitFor(() -> events.info != null);
        // Also if it is opened again
        player.open(source, "a.mp4", 3, true, () -> 7);
        assertEquals(mplayer.arg("-lavdopts"), process(1).arg("-lavdopts"));
        // Not of other files
        player.open(SOURCE, "b.mp4", 0, true, () -> 7);
        assertTrue(process(2).arg("-lavdopts").endsWith(":wait_keyframe"));
        Thread.sleep(200);
        assertEquals(3, processes());
    }

    /**
     * The item is slow to read: MPlayer is started meanwhile, and again if the
     * header tells something.
     */
    @Test
    public void testLateHeader() throws Exception {
        for (boolean withOption : new boolean[] { true, false }) {
            int first = processes();
            TestSource item = new TestSource(
                    getFileWithFarHeader(withOption ? VideoHeaderReaderTest.ambarellaMp4() : MEDIA_WITH_MOVIE));
            CountDownLatch goOn = new CountDownLatch(1);
            item.before = (position, length) -> {
                if (position + length > 300000) {
                    TestSource.await(goOn);
                }
            };
            player.open(item, "a.mp4", 0, true, () -> 7);
            FakeMPlayer mplayer = process(first);
            assertTrue(mplayer.arg("-lavdopts").endsWith(":wait_keyframe"));
            assertTrue(isReadingHeader());
            goOn.countDown();
            waitFor(() -> !isReadingHeader());
            if (withOption) {
                assertTrue(process(first + 1).arg("-lavdopts").endsWith(":wait_keyframe:o=has_b_frames=2"));
                assertTrue(mplayer.killed);
            } else {
                Thread.sleep(200);
                assertEquals(first + 1, processes());
                assertFalse(mplayer.killed);
            }
        }
    }

    /**
     * MPlayer estimates the duration of the files that do not tell it.
     */
    @Test
    public void testDurationFound() throws Exception {
        // It is not waited for: just what is known of the video
        player.headerTimeout = 60000;
        for (long window : new long[] { 7, 0 }) {
            events.info = null;
            int index = processes();
            RawVideoIndexTest.SlowSource source = new RawVideoIndexTest.SlowSource(MatroskaDurationTest.recording());
            source.setLimit(1_000_000);
            player.open(source, "a.webm", 0, true, window == 0 ? null : () -> window);
            FakeMPlayer mplayer = process(index);
            waitFor(() -> mplayer.url() != null);
            // It may be found before MPlayer tells it, or after that
            if (window != 0) {
                source.setLimit(Long.MAX_VALUE);
                Thread.sleep(200);
            }
            mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_LENGTH=73.65", "Starting playback...");
            waitFor(() -> events.info != null);
            assertEquals(window != 0 ? 8.08 : 73.65, events.info.duration(), 0);
            source.setLimit(Long.MAX_VALUE);
            waitFor(() -> events.info.duration() == 8.08);
            mplayer.tell("ID_LENGTH=73.65", "ID_VIDEO_WIDTH=320");
            player.setSpeed(1);
            Thread.sleep(150);
            assertEquals(8.08, events.info.duration(), 0);
            if (window != 0) {
                // Not after it
                player.seek(60, true);
                waitFor(() -> mplayer.commands().stream().anyMatch(c -> c.startsWith("pausing_keep seek 7.")));
                assertTrue(String.valueOf(events.time), events.time < 8.1);
            }
        }
    }

    private static final double RAW_FRAME = 2002 / 60000.0;

    private static byte[] get(String url) throws IOException {
        try (InputStream in = URI.create(url).toURL().openStream()) {
            return in.readAllBytes();
        }
    }

    /**
     * A raw video stream is played with an index made for it.
     */
    @Test
    public void testRawStream() throws Exception {
        byte[] stream = RawVideoWriter.h264(100, 300);
        RawVideoIndexTest.SlowSource source = new RawVideoIndexTest.SlowSource(stream);
        player.open(source, "a.h264", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        assertTrue(mplayer.url(), mplayer.url().endsWith("/media.mp4"));
        byte[] seen = get(mplayer.url());
        assertTrue(seen.length > stream.length + 1000);
        assertArrayEquals(stream, Arrays.copyOfRange(seen, seen.length - stream.length, seen.length));
        mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=1004.34", "Audio: no sound", "Starting playback...");
        waitFor(() -> events.info != null);
        assertEquals(1004.34, events.info.duration(), 0);
        player.seek(50, true);
        waitFor(() -> !events.waiting && Math.abs(events.time - 50) < 0.05);
        assertEquals(1, processes());

        // It is not read again if it is opened again
        source.read = 0;
        player.open(source, "a.h264", 30, false, () -> 7);
        FakeMPlayer again = process(1);
        waitFor(() -> again.url() != null);
        assertTrue(again.url(), again.url().endsWith("/media.mp4"));
        assertEquals("30.000", again.arg("-ss"));
        assertTrue(source.read < stream.length / 2);

        // Just the audio is wanted of what is not video
        player.open(source, "a.h264", 0, true, null);
        FakeMPlayer audio = process(2);
        waitFor(() -> audio.url() != null);
        assertTrue(audio.url(), audio.url().endsWith("/media.h264"));
    }

    /**
     * If it takes long to read the stream, the part read is played meanwhile.
     */
    @Test
    public void testPartsOfRawStream() throws Exception {
        player.indexTimeout = 100;
        double all = 30100 * RAW_FRAME;
        RawVideoIndexTest.SlowSource source = new RawVideoIndexTest.SlowSource(RawVideoWriter.h264(100, 300));
        source.setLimit(3 << 19);
        player.open(source, "a.h264", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_LENGTH=300", "Audio: no sound", "Starting playback...");
        waitFor(() -> events.info != null);
        // About a third was read. The duration told is that of the whole stream
        assertEquals(all, events.info.duration(), all / 50);
        player.seek(200, true);
        waitFor(() -> !events.waiting && Math.abs(events.time - 200) < 0.05);
        assertEquals(1, processes());
        // It was not read yet
        player.seek(900, true);
        waitFor(() -> mplayer.killed && events.waiting);
        Thread.sleep(200);
        assertEquals(1, processes());
        assertEquals(900, events.time, 0);
        player.seek(950, true);
        source.setLimit(Long.MAX_VALUE);
        FakeMPlayer other = process(1);
        assertEquals("950.000", other.arg("-ss"));
        waitFor(() -> other.url() != null);
        other.tell("ID_VIDEO_ID=0", "ID_LENGTH=1004.34", "Audio: no sound", "Starting playback...");
        waitFor(() -> !events.waiting && Math.abs(events.time - 950) < 0.05);
        waitFor(() -> events.info.duration() == 1004.34);
        assertEquals(State.PLAYING, events.state);
        // Just once
        Thread.sleep(250);
        assertEquals(2, processes());
        assertNull(events.failed);
    }

    /**
     * The end of the part is not the end of the stream.
     */
    @Test
    public void testEndOfPartOfRawStream() throws Exception {
        player.indexTimeout = 100;
        RawVideoIndexTest.SlowSource source = new RawVideoIndexTest.SlowSource(RawVideoWriter.h264(100, 300));
        source.setLimit(3 << 19);
        player.open(source, "a.h264", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        byte[] file = readPart(source, mplayer.url());
        double end = new Mp4IndexTest.Mp4(file).duration / 60000.0;
        assertTrue(String.valueOf(end), end > 200 && end < 500);
        mplayer.tell("ID_VIDEO_ID=0", "Audio: no sound", "Starting playback...");
        // All of it is read meanwhile, and its duration is told
        waitFor(() -> events.info != null && Math.abs(events.info.duration() - 30100 * RAW_FRAME) < 1e-6);
        mplayer.time = end - 0.03;
        waitFor(() -> events.time == end - 0.03);
        mplayer.tell("EOF code: 1");
        FakeMPlayer next = process(1);
        assertEquals(end, Double.parseDouble(next.arg("-ss")), 0.001);
        assertEquals(State.PLAYING, events.state);
        // Its last frame is shown until then
        assertFalse(mplayer.killed || mplayer.isQuitting());
        next.tell("ID_VIDEO_ID=0", "Audio: no sound", "Starting playback...");
        waitFor(() -> mplayer.killed);
        waitFor(() -> !events.waiting && Math.abs(events.time - end) < 0.05);
        next.end = 1004.3;
        player.seek(1004, true);
        // It was found, and it plays from it
        waitFor(() -> Math.abs(next.time - 1004) < 0.05 && !next.paused);
        next.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        assertEquals(2, processes());
    }

    /**
     * @return the header that goes before a stream of which all can be read now.
     */
    private static byte[] readPart(RawVideoIndexTest.SlowSource source, String url) throws IOException {
        source.setLimit(Long.MAX_VALUE);
        byte[] file = get(url);
        return Arrays.copyOf(file, file.length - source.bytes.length);
    }

    /**
     * What can't be played with the index is played as it is.
     */
    @Test
    public void testRawStreamWithoutIndex() throws Exception {
        byte[] stream = RawVideoWriter.h264(3, 24);
        player.open(MediaStreamServerTest.item(source(stream, Integer.MAX_VALUE), "h264"), "a.jpg", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        FakeMPlayer other = process(1);
        waitFor(() -> other.url() != null);
        assertTrue(other.url(), other.url().endsWith("/media.h264"));
        assertArrayEquals(stream, get(other.url()));
        assertNull(events.failed);
        other.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertEquals(2, processes());

        // If nothing is shown, not even in the other ways
        events.failed = null;
        player.open(source(RawVideoWriter.h264(3, 24), Integer.MAX_VALUE), "b.h264", 0, true, () -> 7);
        for (int i = 2; i < 5; i++) {
            FakeMPlayer m = process(i);
            waitFor(() -> m.url() != null);
            assertTrue(m.url(), m.url().endsWith(i < 4 ? "/media.mp4" : "/media.h264"));
            m.pictures = false;
            m.tell("ID_VIDEO_ID=0", "Audio: no sound", "Starting playback...", "ANS_filename=media");
        }
        waitFor(() -> events.failed != null);
        assertEquals(Messages.getString("MediaPlayer.NothingDecoded"), events.failed);
        assertEquals(5, processes());
    }

    /**
     * The first audio stream may have other data.
     */
    @Test
    public void testNextAudio() throws Exception {
        player.open(SOURCE, "a.mpg", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_AUDIO_ID=2", "ID_AUDIO_ID=5", "ID_LENGTH=58.00",
                "ADecoder init failed :(", "Cannot find codec for audio format 0x2000.");
        FakeMPlayer other = process(1);
        assertEquals("2", other.arg("-aid"));
        waitFor(() -> other.url() != null);
        other.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_AUDIO_ID=2", "ID_AUDIO_ID=5", "ID_LENGTH=58.00",
                "ID_AUDIO_CODEC=mpg123", "Starting playback...");
        waitFor(() -> events.info != null);
        assertEquals(1, events.info.audioTrack());
        assertEquals("mpg123", events.info.audioTracks().get(1).codec());
        // The first one is asked: then no other is played
        player.setAudioTrack(0);
        waitFor(() -> other.sent("pausing_keep_force switch_audio 0"));
        other.tell("ADecoder init failed :(", "Cannot find codec for audio format 0x2000.");
        waitFor(() -> events.info.audioTrack() == -1);
        Thread.sleep(200);
        assertEquals(2, processes());
    }

    /**
     * A video whose decoder must hold two frames, with its header not at the
     * beginning, and something in it that can be repaired.
     */
    private static byte[] getFileWithFarHeader(byte[] video) {
        int movie = new String(video, StandardCharsets.ISO_8859_1).indexOf("moov") - 4;
        int length = ByteBuffer.wrap(video).getInt(movie);
        ByteBuffer file = ByteBuffer.allocate(video.length + 300000 + 16);
        file.put(video, 0, movie);
        file.putInt(300000).put("free".getBytes(StandardCharsets.US_ASCII)).position(movie + 300000);
        file.putInt(length + 16).put(video, movie + 4, 4);
        file.putInt(16).put("udta".getBytes(StandardCharsets.US_ASCII)).putLong(0);
        file.put(video, movie + 8, video.length - movie - 8);
        return file.array();
    }

    /**
     * The header is not read to its end, as the same file is opened again: what was
     * known of it still is.
     */
    @Test
    public void testHeaderNotReadToItsEnd() throws Exception {
        TestSource item = new TestSource(getFileWithFarHeader(VideoHeaderReaderTest.ambarellaMp4()));
        player.headerTimeout = 5000;
        player.open(item, "a.mp4", 0, true, () -> 7);
        String options = process(0).arg("-lavdopts");
        assertTrue(options, options.endsWith(":wait_keyframe:o=has_b_frames=2"));
        player.headerTimeout = 50;

        CountDownLatch goOn = new CountDownLatch(1);
        CountDownLatch reached = new CountDownLatch(1);
        item.before = (position, length) -> {
            if (position + length > 300000) {
                reached.countDown();
                TestSource.await(goOn);
            }
        };
        player.open(item, "a.mp4", 1, true, () -> 7);
        assertTrue(reached.await(10, TimeUnit.SECONDS));
        assertEquals(options, process(1).arg("-lavdopts"));
        player.open(item, "a.mp4", 2, true, () -> 7);
        assertEquals(options, process(2).arg("-lavdopts"));
        goOn.countDown();
        waitFor(() -> !isReadingHeader());
        Thread.sleep(200);
        assertEquals(3, processes());
        assertFalse(process(2).killed);
    }

    /**
     * MPlayer gets the file with its header repaired, and the address of the item is
     * withdrawn, before the header was read: it is read from the item itself. A read
     * of what just the order of the frames needs does not return.
     */
    @Test
    public void testRepairedHeaderIsRead() throws Exception {
        TestSource item = new TestSource(getFileWithFarHeader(VideoHeaderReaderTest.ambarellaMp4(200000)));
        int times = new String(item.data, StandardCharsets.ISO_8859_1).indexOf("ctts");
        CountDownLatch goOn = new CountDownLatch(1);
        CountDownLatch reached = new CountDownLatch(1);
        item.before = (position, length) -> {
            if (position <= times && position + length > times
                    && Thread.currentThread().getName().equals("MediaReader")) {
                reached.countDown();
                TestSource.await(goOn);
            }
        };
        player.open(item, "a.mp4", 0, true, () -> 7);
        assertTrue(reached.await(10, TimeUnit.SECONDS));
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ANS_ERROR=PROPERTY_UNAVAILABLE");
        FakeMPlayer repaired = process(1);
        waitFor(() -> repaired.url() != null);
        assertFalse(mplayer.url().equals(repaired.url()));
        assertTrue(repaired.arg("-lavdopts").endsWith(":wait_keyframe"));
        assertTrue(process(2).arg("-lavdopts").endsWith(":wait_keyframe:o=has_b_frames=2"));
        goOn.countDown();
        waitFor(() -> item.getOpen() == 1);
        assertEquals(0, item.misused.get());
    }

    /**
     * The first video stream may be empty, or the cover of the file.
     */
    @Test
    public void testNextVideo() throws Exception {
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_VID_0_ROTATE=90.000000", "ID_VIDEO_ID=3", "ID_AUDIO_ID=1",
                "ID_VIDEO_CODEC=ffpng", "ID_VIDEO_WIDTH=600", "ID_VIDEO_FPS=90000.000", "ID_LENGTH=58.00",
                "Starting playback...");
        FakeMPlayer other = process(1);
        assertEquals("3", other.arg("-vid"));
        waitFor(() -> other.url() != null);
        other.tell("ID_VIDEO_ID=0", "ID_VID_0_ROTATE=90.000000", "ID_VIDEO_ID=3", "ID_AUDIO_ID=1",
                "ID_VIDEO_CODEC=ffh264", "ID_VIDEO_WIDTH=640", "ID_VIDEO_HEIGHT=360", "ID_VIDEO_FPS=25.000",
                "ID_LENGTH=58.00", "VO: [gl_nosw] 640x360 => 640x360 Planar YV12", "Starting playback...");
        waitFor(() -> events.info != null && "ffh264".equals(events.info.videoCodec()));
        // The rotation of the first one is not its rotation
        assertEquals(640, events.info.width());
        assertEquals(2, processes());
    }

    /**
     * Without colors from the first frame, if asked while it starts.
     */
    @Test
    public void testGrayWhileStarting() throws Exception {
        OpenGlOutput.reset(false);
        player.open(SOURCE, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        assertEquals("eq2", mplayer.args.get(mplayer.args.indexOf("-vf") + 1));
        player.setView(0, true, false);
        mplayer.tell("Starting playback...");
        waitFor(() -> mplayer.sent("pausing_keep_force saturation -100 1"));
        player.setView(0, false, false);
        waitFor(() -> mplayer.sent("pausing_keep_force saturation 0 1"));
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
     * While paused, the same frame is shown again without its colors.
     */
    @Test
    public void testGrayWhilePaused() throws Exception {
        OpenGlOutput.reset(false);
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 5.4;
        waitFor(() -> events.time == 5.4);
        player.pause();
        waitFor(() -> mplayer.paused);
        double at = mplayer.time;
        waitFor(() -> events.state == State.PAUSED && events.time == at);
        player.setView(0, true, false);
        waitFor(() -> mplayer.commands().stream().anyMatch(c -> c.matches("pausing_keep seek -.* 0")));
        waitFor(() -> mplayer.time == at);
        assertTrue(mplayer.sent("pausing_keep saturation -100 1"));
        Thread.sleep(200);
        assertEquals(at, events.time, 1e-6);
        assertEquals(State.PAUSED, events.state);
        assertEquals(1, processes());
    }

    /**
     * MPlayer plays another track at its normal volume, unless it is told again.
     */
    @Test
    public void testVolumeOfAnotherTrack() throws Exception {
        player.open(SOURCE, "a.mkv", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_AUDIO_ID=1", "ID_VIDEO_CODEC=ffh264",
                "Starting playback...");
        waitFor(() -> events.info != null);
        player.setVolume(0);
        player.setAudioTrack(1);
        waitFor(() -> mplayer.sentAtOnce("pausing_keep_force switch_audio 1\npausing_keep_force volume 0.000 1"));
        waitFor(() -> events.info.audioTrack() == 1);
        // Nor after a seek
        player.seek(5, true);
        waitFor(() -> mplayer.count("pausing_keep_force switch_audio 1") == 2);
        assertEquals(2, mplayer.texts.stream().filter(t -> t.contains("switch_audio 1")
                && t.endsWith("\npausing_keep_force volume 0.000 1")).count());
    }

    /**
     * What MPlayer read ahead is of the first track: the other one is heard from the
     * same time on, not from after it.
     */
    @Test
    public void testAnotherTrackFromTheSameTime() throws Exception {
        player.open(SOURCE, "a.mkv", 0, true, () -> 7);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_AUDIO_ID=1", "ID_VIDEO_CODEC=ffh264",
                "Starting playback...");
        mplayer.time = 20.48;
        waitFor(() -> events.time == 20.48);
        player.setAudioTrack(1);
        waitFor(() -> mplayer.count("get_property pause") == 1);
        assertEquals(20.48, mplayer.heardFrom, 1e-6);
        assertEquals(State.PLAYING, events.state);
        // While paused it is not switched on until it plays
        player.pause();
        waitFor(() -> mplayer.paused);
        double at = mplayer.time;
        player.setAudioTrack(0);
        waitFor(() -> events.info.audioTrack() == 0);
        assertFalse(mplayer.sent("pausing_keep_force switch_audio 0"));
        assertEquals(at, mplayer.time, 0);
        player.play();
        waitFor(() -> !mplayer.paused);
        assertEquals(1, mplayer.count("pausing_keep_force switch_audio 0"));
        assertTrue(mplayer.heardFrom <= at + 1e-6);
        // Chosen while it starts again
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        player.play();
        assertEquals("0", process(1).arg("-aid"));
        player.setAudioTrack(1);
        assertEquals("1", process(2).arg("-aid"));
    }

    /**
     * The video goes on without its audio: that must be known, or the file seems to
     * have none.
     */
    @Test
    public void testAudioLost() throws Exception {
        player.open(SOURCE, "a.mkv", 0, true, () -> 7);
        process(0).tell("Cannot find codec for audio format 0x123.");
        // It is not in the other list of codecs either, nor is that of the other track
        process(1).tell("ID_AUDIO_ID=0", "ID_AUDIO_ID=1", "Cannot find codec for audio format 0x123.");
        FakeMPlayer mplayer = process(2);
        mplayer.tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_AUDIO_ID=1", "ID_VIDEO_CODEC=ffh264",
                "Cannot find codec for audio format 0x123.", "Audio: no sound", "Starting playback...");
        waitFor(() -> events.info != null);
        assertEquals(2, events.info.audioTracks().size());
        assertEquals(-1, events.info.audioTrack());
        // Another track may be played
        player.setAudioTrack(1);
        waitFor(() -> events.info.audioTrack() == 1);
        mplayer.tell("Could not open/initialize audio device -> no sound.");
        waitFor(() -> events.info.audioTrack() == -1);
        assertNull(events.failed);
    }

    /**
     * Audio alone can't be played without an audio device: the reason is told.
     */
    @Test
    public void testNoAudioDevice() throws Exception {
        player.open(SOURCE, "a.mp3", 0, true, null);
        FakeMPlayer mplayer = process(0);
        mplayer.tell("ID_AUDIO_ID=0", "Could not open/initialize audio device -> no sound.", "Audio: no sound",
                "Video: no video", "ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertEquals("Could not open/initialize audio device -> no sound.", events.failed);
    }

    /**
     * Faster than it can be heard, the audio is switched off before, and on again
     * after it, with its volume.
     */
    @Test
    public void testSpeed() throws Exception {
        String off = "pausing_keep_force switch_audio -2";
        String on = "pausing_keep_force switch_audio 0";
        FakeMPlayer mplayer = start(true, 7);
        player.setVolume(0.5);
        player.setSpeed(4);
        waitFor(() -> mplayer.sent("pausing_keep_force speed_set 4.000"));
        assertFalse(mplayer.sent(off));
        player.setSpeed(16);
        waitFor(() -> mplayer.sent("pausing_keep_force speed_set 16.000"));
        assertTrue(mplayer.sent(off));
        player.setSpeed(8);
        // Just remembered while the audio is off
        player.setAudioTrack(0);
        player.setSpeed(2);
        waitFor(() -> mplayer.sent(on));
        List<String> commands = mplayer.commands();
        assertEquals(List.of(off, "pausing_keep_force speed_set 16.000", "pausing_keep_force speed_set 8.000",
                "pausing_keep_force speed_set 2.000", on, "pausing_keep_force volume 25.000 1"),
                commands.subList(commands.indexOf(off), commands.size()).stream()
                        .filter(c -> !c.contains("get_property")).toList());
    }

    /**
     * After a frame is searched it goes on at the speed wanted, without audio if it
     * can't be heard at that speed.
     */
    @Test
    public void testSpeedAfterSearch() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        player.setSpeed(8);
        waitFor(() -> mplayer.sent("pausing_keep_force speed_set 8.000"));
        player.seek(30, true);
        waitFor(() -> mplayer.sent("get_property pause"));
        assertEquals(2, mplayer.count("pausing_keep_force speed_set 8.000"));
        assertFalse(mplayer.sent("pausing_keep_force switch_audio 0"));
        // Changed while a frame is shown: when it plays
        player.pause();
        waitFor(() -> events.state == State.PAUSED);
        player.seek(31, true);
        waitFor(() -> Math.abs(events.time - 31) < 1e-6 && !events.waiting);
        player.setSpeed(1);
        Thread.sleep(200);
        assertFalse(mplayer.sent("pausing_keep_force speed_set 1.000")
                && mplayer.sent("pausing_keep_force switch_audio 0"));
        player.play();
        waitFor(() -> mplayer.sent("pausing_keep_force switch_audio 0"));
        waitFor(() -> !mplayer.paused);
    }

    /**
     * Started at such a speed, nothing is heard until the audio is off. Audio alone
     * is played as fast as it can be heard.
     */
    @Test
    public void testStartFast() throws Exception {
        player.setSpeed(16);
        FakeMPlayer mplayer = start(true, 7);
        assertEquals("4.000", mplayer.args.get(mplayer.args.indexOf("-speed") + 1));
        assertEquals("0.000", mplayer.args.get(mplayer.args.indexOf("-volume") + 1));
        waitFor(() -> mplayer.sent("pausing_keep_force speed_set 16.000"));
        assertTrue(mplayer.sent("pausing_keep_force switch_audio -2"));
        player.open(SOURCE, "a.mp3", 0, true, null);
        FakeMPlayer audio = process(1);
        audio.tell("ID_AUDIO_ID=0", "Starting playback...");
        waitFor(() -> audio.sent("pausing_keep_force volume 50.000 1"));
        assertEquals("4.000", audio.arg("-speed"));
        assertFalse(audio.commands().toString().contains("speed_set"));
        assertFalse(audio.sent("pausing_keep_force switch_audio -2"));
    }

    /**
     * When it is stopped, as when its window is about to be destroyed, MPlayer is
     * not asked to end: until it did, the interface would wait for its window.
     */
    @Test
    public void testStopEndsAtOnce() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        player.stop();
        waitFor(() -> mplayer.killed);
        assertFalse(mplayer.sent("quit"));
    }

    @Test
    public void testEnd() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        assertTrue(mplayer.args.contains("-fixed-vo"));
        mplayer.time = 57.96;
        waitFor(() -> events.time == 57.96);
        mplayer.tell("EOF code: 1  ");
        waitFor(() -> events.state == State.ENDED);
        assertEquals(58, events.time, 0);
        // Played again from the start
        player.play();
        FakeMPlayer again = process(1);
        assertEquals(-1, again.args.indexOf("-ss"));
        // Goes on showing the last frame until the other one starts
        assertFalse(mplayer.isQuitting());
        again.tell("Starting playback...");
        waitFor(() -> mplayer.killed);
        again.time = 57.96;
        waitFor(() -> events.time == 57.96);
        again.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        player.stop();
        waitFor(() -> again.killed);
    }

    /**
     * Back from the end: to the frame before the last one, which was shown.
     */
    @Test
    public void testStepsAfterEnd() throws Exception {
        FakeMPlayer mplayer = start(true, 7, "ID_VIDEO_FPS=25.000");
        mplayer.time = 57.96;
        waitFor(() -> events.time == 57.96);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        player.step(true);
        Thread.sleep(200);
        assertEquals(1, processes());
        player.step(false);
        FakeMPlayer again = startAtEnd(1, 57.96);
        // Asked again while it starts
        player.step(false);
        again.tell("Starting playback...");
        waitFor(() -> Math.abs(events.time - 57.88) < 1e-6 && !events.waiting);
        assertEquals(State.PAUSED, events.state);
        assertEquals(57.88, again.time, 1e-6);
        assertEquals(2, processes());
    }

    /**
     * If the video ends before the audio, its last frame is found after passing it.
     */
    @Test
    public void testStepsAfterEndOfAudio() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 57.6;
        waitFor(() -> events.time == 57.6);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        player.step(false);
        startAtEnd(1, 57.6).tell("Starting playback...");
        FakeMPlayer again = startAtEnd(2, 57.6);
        again.tell("Starting playback...");
        waitFor(() -> Math.abs(events.time - 57.56) < 1e-6 && !events.waiting);
        assertEquals(57.56, again.time, 1e-6);
        assertEquals(State.PAUSED, events.state);
    }

    private FakeMPlayer startAtEnd(int index, double end) throws InterruptedException {
        FakeMPlayer mplayer = process(index);
        mplayer.end = end;
        // The last key frame
        mplayer.time = 56;
        waitFor(() -> mplayer.url() != null);
        return mplayer;
    }

    @Test
    public void testEndOfAudio() throws Exception {
        FakeMPlayer mplayer = start(true, 0);
        mplayer.time = 57.96;
        waitFor(() -> events.time == 57.96);
        mplayer.tell("EOF code: 1  ");
        waitFor(() -> events.state == State.ENDED);
        assertTrue(mplayer.sent("quit"));
    }

    /**
     * What must not be seen as it is must not be after the end either: the last
     * frame is not shown anymore, but one with the filters.
     */
    @Test
    public void testFiltersAfterEnd() throws Exception {
        OpenGlOutput.reset(false);
        FakeMPlayer mplayer = start(true, 7, "ID_VIDEO_FPS=25.000");
        mplayer.end = 57.96;
        mplayer.time = 57.96;
        waitFor(() -> events.time == 57.96);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        player.setView(0, false, false);
        player.setSpeed(2);
        Thread.sleep(200);
        assertFalse(mplayer.killed);
        player.setView(0, true, true);
        FakeMPlayer again = startAtEnd(1, 57.96);
        assertTrue(mplayer.killed);
        assertEquals("eq2=1:1:0:0,scale=64:-2,boxblur=1:1", again.args.get(again.args.indexOf("-vf") + 1));
        again.tell("Starting playback...");
        waitFor(() -> again.time == 57.96 && !events.waiting);
        assertTrue(again.paused);
        // Still at the end: played from the start
        assertEquals(State.ENDED, events.state);
        assertEquals(58, events.time, 0);
        // MPlayer shows the next frame to change the colors, and there is none
        player.setView(0, false, true);
        FakeMPlayer colored = startAtEnd(2, 57.96);
        assertEquals("eq2,scale=64:-2,boxblur=1:1", colored.args.get(colored.args.indexOf("-vf") + 1));
        colored.tell("Starting playback...");
        waitFor(() -> colored.time == 57.96 && !events.waiting);
        assertEquals(State.ENDED, events.state);
        player.play();
        assertEquals(-1, process(3).args.indexOf("-ss"));
    }

    /**
     * With OpenGL too, as an idle MPlayer can't change how its last frame is shown.
     * It is not taken away until there is another one, unless it must not be seen.
     */
    @Test
    public void testViewAfterEnd() throws Exception {
        FakeMPlayer mplayer = start(true, 7, "ID_VIDEO_FPS=25.000");
        mplayer.time = 57.96;
        waitFor(() -> events.time == 57.96);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        player.setZoom(2, 0.5, 0.5);
        FakeMPlayer enlarged = startAtEnd(1, 57.96);
        assertFalse(mplayer.killed);
        // Asked while it starts, and after it
        player.setZoom(3, 0.5, 0.5);
        enlarged.tell("Starting playback...");
        waitFor(() -> enlarged.time == 57.96 && !events.waiting);
        assertTrue(mplayer.killed);
        player.setZoom(4, 0.5, 0.5);
        player.setView(0, true, false);
        Thread.sleep(200);
        assertEquals(2, processes());
        assertEquals(State.ENDED, events.state);
        // Played to its end again
        player.play();
        FakeMPlayer again = process(2);
        again.tell("Starting playback...");
        again.time = 57.96;
        waitFor(() -> events.time == 57.96);
        again.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        // Then not even until the next one plays
        player.play();
        process(3);
        assertFalse(again.killed);
        player.setView(0, true, true);
        waitFor(() -> again.killed);
    }

    /**
     * The message about a failure is shown in the place of the last frame.
     */
    @Test
    public void testFailureAfterEnd() throws Exception {
        FakeMPlayer mplayer = start(true, 7);
        mplayer.time = 57.96;
        waitFor(() -> events.time == 57.96);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        player.play();
        // With and without frame threads, and without OpenGL
        process(1).handler.exited(1);
        process(2).handler.exited(1);
        process(3).handler.exited(1);
        waitFor(() -> events.failed != null);
        assertTrue(mplayer.killed);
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
        waitFor(() -> mplayer.sent("pausing_keep_force switch_audio 0"));
        waitFor(() -> !mplayer.paused);
        mplayer.time = 57.9;
        waitFor(() -> events.time == 57.9);
        mplayer.tell("EOF code: 1");
        FakeMPlayer again = process(1);
        assertEquals(-1, again.args.indexOf("-ss"));
        assertNull(events.failed);
        // Without a moment in black
        assertFalse(mplayer.isQuitting());
        again.tell("Starting playback...");
        waitFor(() -> mplayer.killed);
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
        waitFor(() -> mplayer.sent("pausing_keep seek 30.000 2"));
    }

    /**
     * Turned as the file tells: MPlayer started again before showing anything.
     */
    @Test
    public void testRotation() throws Exception {
        OpenGlOutput.reset(false);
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

    /**
     * The first sector can't be read, but the others can: played, as some formats
     * do not need it. If it does not play, it is told why.
     */
    @Test
    public void testFirstSectorUnreadable() throws Exception {
        player.open(new TestSource(1 << 20).unreadable(0, 512), "a.ts", 0, true, null);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        assertNull(events.failed);
        mplayer.tell("LAVF_header: av_open_input_stream() failed", "ANS_ERROR=PROPERTY_UNAVAILABLE");
        waitFor(() -> events.failed != null);
        assertTrue(events.failed, events.failed.contains("Bad sector"));
        assertFalse(events.failed, events.failed.contains(Messages.getString("MediaPlayer.NotMedia")));
    }

    /**
     * MPlayer gets zeros for the parts that can't be read, and plays the rest: it is
     * told how much they are, again when there are more, and not when nothing
     * changed.
     */
    @Test
    public void testUnreadableParts() throws Exception {
        byte[] file = new byte[40 << 20];
        System.arraycopy(MEDIA, 0, file, 0, MEDIA.length);
        // The second one is farther than what is read ahead
        long far = 36 << 20;
        TestSource source = new TestSource(file).unreadable(1 << 20, (1 << 20) + 8192).unreadable(far, far + 4096);
        player.open(source, "a.mp4", 0, true, () -> 7);
        FakeMPlayer mplayer = startAgain(0, "ID_VIDEO_ID=0", "ID_AUDIO_ID=0", "ID_VIDEO_CODEC=ffh264",
                "ID_LENGTH=58.00");
        waitFor(() -> events.info != null);
        assertTrue(events.unreadable.isEmpty());
        readAsMPlayer(mplayer.url(), 0, 5 << 18);
        waitFor(() -> !events.unreadable.isEmpty());
        String first = events.unreadable.get(events.unreadable.size() - 1);
        assertTrue(first, first.contains("(8 KB)") && first.contains("Bad sector"));
        // Also what is read just before the end is told, after it
        mplayer.time = 57.96;
        waitFor(() -> events.time == 57.96);
        mplayer.tell("EOF code: 1");
        waitFor(() -> events.state == State.ENDED);
        readAsMPlayer(mplayer.url(), far - 4096, 1 << 20);
        waitFor(() -> events.unreadable.get(events.unreadable.size() - 1).contains("(12 KB)"));
        int told = events.unreadable.size();
        Thread.sleep(1200);
        assertEquals(told, events.unreadable.size());
        assertNull(events.failed);
        // Not of the next file
        player.open(SOURCE, "b.mp4", 0, true, () -> 7);
        Thread.sleep(700);
        assertEquals(told, events.unreadable.size());
    }

    private static void readAsMPlayer(String url, long from, int length) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URI(url).toURL().openConnection();
        connection.setRequestProperty("Range", "bytes=" + from + "-" + (from + length - 1));
        try (InputStream in = connection.getInputStream()) {
            assertEquals(length, in.readAllBytes().length);
        }
    }

    /**
     * A file that is slow to read does not hold the one asked after it, and is not
     * read anymore.
     */
    @Test
    public void testOtherWhileSlow() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(1 << 20);
        slow.before = (position, length) -> {
            reading.countDown();
            TestSource.await(goOn);
        };
        player.open(slow, "slow.mp4", 0, true, null);
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        player.open(SOURCE, "b.mp4", 0, true, null);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        assertNull(events.failed);
        goOn.countDown();
        waitFor(() -> slow.getOpen() == 0);
        assertEquals(1, slow.getReads());
        assertEquals(1, processes());
    }

    /**
     * Another file was already asked: it is not read.
     */
    @Test
    public void testNotNeededAnymore() throws Exception {
        TestSource notNeeded = new TestSource(1000);
        // Both asked while the player is busy
        events.onFailed = () -> {
            events.onFailed = null;
            player.open(notNeeded, "b.mp4", 0, true, null);
            player.open(SOURCE, "c.mp4", 0, true, null);
        };
        player.open(source("#EXTM3U".getBytes(StandardCharsets.US_ASCII), Integer.MAX_VALUE), "a.mp4", 0, true, null);
        FakeMPlayer mplayer = process(0);
        waitFor(() -> mplayer.url() != null);
        assertEquals(0, notNeeded.getReads());
        assertEquals(1, processes());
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
    public void testMessage() {
        assertNull(MPlayerClient.getMessage(List.of()));
        assertEquals("[mov,mp4,m4a,3gp,3g2,mj2] moov atom not found\nError while decoding frame!",
                MPlayerClient.getMessage(List.of("[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff633b22460]moov atom not found",
                        "LAVF_header: av_open_input_stream() failed", "Error while decoding frame!",
                        "[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff633b23000]moov atom not found",
                        "nop_streaming_read error : No error")));
        assertNull(MPlayerClient.getMessage(List.of("LAVF_header: av_open_input_stream() failed")));
    }

    @Test
    public void testFormat() {
        assertEquals("12.500", MPlayerClient.format(12.5));
        assertEquals("0.333", MPlayerClient.format(1 / 3.0));
    }
}
