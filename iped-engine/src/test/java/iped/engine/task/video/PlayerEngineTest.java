package iped.engine.task.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;
import java.util.function.IntToDoubleFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import org.junit.After;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.engine.task.video.FFmpegApi.Plane;
import iped.engine.task.video.PlayerEngine.Status;
import iped.engine.task.video.PlayerVideoFilter.View;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;

/**
 * Tests the engine of the media player, in this process, without sound. Most
 * use a video of 64x48, 10 frames per second and 4 seconds, with one color per
 * second (red, lime, blue and white), and an audio with one tone per second
 * (400, 600, 800 and 1000 Hz). Its keyframes are not at the start of each
 * color.
 */
public class PlayerEngineTest {

    private static final int[][] COLORS = { { 255, 0, 0 }, { 0, 255, 0 }, { 0, 0, 255 }, { 255, 255, 255 } };
    private static final int[] TONES = { 400, 600, 800, 1000 };

    private static final double FRAME = 0.1;

    private Player player;

    @BeforeClass
    public static void checkLibs() {
        Assume.assumeTrue("FFmpeg libraries not available", FFmpegLibs.isAvailable());
    }

    @After
    public void close() {
        if (player != null) {
            player.engine.close();
        }
    }

    private record Frame(double time, int width, int height, int[] color) {
    }

    /**
     * A silent device that keeps what it plays.
     */
    private static final class RecordingDevice extends PlayerAudioDevice.SilentDevice {

        private final ByteArrayOutputStream recorded = new ByteArrayOutputStream();
        private int starts;

        RecordingDevice(int bufferSize) {
            super(bufferSize);
        }

        @Override
        public synchronized int write(byte[] data, int offset, int length) {
            int n = super.write(data, offset, length);
            recorded.write(data, offset, n);
            return n;
        }

        synchronized byte[] takeRecorded() {
            byte[] bytes = recorded.toByteArray();
            recorded.reset();
            return bytes;
        }

        @Override
        public synchronized void start() {
            super.start();
            starts++;
        }

        synchronized int getStarts() {
            return starts;
        }
    }

    private static final class Player implements PlayerEngine.Output {

        final PlayerEngine engine;
        final List<Frame> frames = new ArrayList<>();
        // How long after its time each one was given, in seconds of the media
        final List<Double> delays = new ArrayList<>();
        RecordingDevice device;
        // How long showing a frame takes, in milliseconds
        volatile int cost;

        Player(byte[] media, String name, double time, boolean play) {
            this(getReader(media), name, time, play);
        }

        Player(FFmpegLibs.Reader reader, String name, double time, boolean play) {
            engine = new PlayerEngine(reader, name, time, play, 0, this);
            engine.setAudioOpener(millis -> {
                RecordingDevice opened = new RecordingDevice(
                        PlayerAudioDevice.RATE * millis / 1000 * PlayerAudioDevice.FRAME_SIZE);
                synchronized (this) {
                    device = opened;
                }
                return opened;
            });
            engine.start();
        }

        @Override
        public void frame(double time, int width, int height, Plane pixels) {
            add(time, width, height, pixels);
            try {
                Thread.sleep(cost);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private synchronized void add(double time, int width, int height, Plane pixels) {
            byte[] row = new byte[4 * width];
            pixels.getRow(height / 2, row, 0, row.length);
            int x = width / 2 * 4;
            frames.add(
                    new Frame(time, width, height, new int[] { row[x + 2] & 0xff, row[x + 1] & 0xff, row[x] & 0xff }));
            delays.add(engine.clock.get() - time);
            notifyAll();
        }

        @Override
        public void changed() {
            // Asked when needed
        }

        synchronized int count() {
            return frames.size();
        }

        synchronized Frame last() {
            return frames.get(frames.size() - 1);
        }

        synchronized byte[] takeRecorded() {
            return device.takeRecorded();
        }

        void await(String what, BooleanSupplier condition) throws InterruptedException {
            long deadline = System.nanoTime() + 20000000000L;
            while (!condition.getAsBoolean()) {
                assertTrue("Timeout waiting for " + what + ": " + engine.getStatus(), System.nanoTime() < deadline);
                Thread.sleep(2);
            }
        }

        void awaitFrame(int count) throws InterruptedException {
            await("frame " + count, () -> count() >= count);
        }

        /**
         * Seeks, and gives the frame shown.
         */
        Frame seek(int id, double time, boolean exact) throws InterruptedException {
            engine.seek(id, time, exact);
            await("seek to " + time, () -> engine.getStatus().seekId() == id);
            return last();
        }
    }

    private static byte[] getResource(String name) throws IOException {
        try (InputStream in = PlayerEngineTest.class.getResourceAsStream("/video/" + name)) {
            return in.readAllBytes();
        }
    }

    private Player open(String name, double time, boolean play) throws Exception {
        player = new Player(getResource(name), name, time, play);
        return player;
    }

    private static void checkColor(Frame frame) {
        checkColor(frame, 1);
    }

    /**
     * @param seconds
     *            that each color lasts.
     */
    private static void checkColor(Frame frame, int seconds) {
        int[] expected = COLORS[(int) Math.min(3, (frame.time() + 0.001) / seconds)];
        for (int i = 0; i < 3; i++) {
            assertEquals("color of the frame at " + frame.time(), expected[i], frame.color()[i], 24);
        }
    }

    /**
     * @return the frequency of the sound, without the parts next to its start and
     *         its end.
     */
    private static double getFrequency(byte[] samples) {
        int count = samples.length / PlayerAudioDevice.FRAME_SIZE;
        int margin = count / 5;
        int crossings = 0;
        int previous = 0;
        for (int i = margin; i < count - margin; i++) {
            int at = i * PlayerAudioDevice.FRAME_SIZE;
            int sample = (samples[at] & 0xff) | (samples[at + 1] << 8);
            if (sample != 0) {
                if (previous < 0 && sample > 0) {
                    crossings++;
                }
                previous = sample;
            }
        }
        return crossings * (double) PlayerAudioDevice.RATE / (count - 2 * margin);
    }

    @Test
    public void testOpen() throws Exception {
        open("colors_tones.mp4", 0, false);
        player.awaitFrame(1);
        Status status = player.engine.getStatus();
        Info info = status.info();
        assertNull(status.failure());
        assertEquals(State.PAUSED, status.state());
        assertEquals(4, info.duration(), 0.05);
        assertEquals(64, info.width());
        assertEquals(48, info.height());
        assertEquals(10, info.frameRate(), 0.01);
        assertEquals("mpeg4", info.videoCodec());
        assertEquals(1, info.audioTracks().size());
        assertEquals("aac", info.audioTracks().get(0).codec());
        assertEquals(16000, info.audioTracks().get(0).sampleRate());
        assertEquals(0, info.audioTrack());
        Frame frame = player.last();
        assertEquals(0, frame.time(), 0.001);
        assertEquals(64, frame.width());
        assertEquals(48, frame.height());
        checkColor(frame);
        // Paused: no other frame
        Thread.sleep(300);
        assertEquals(1, player.count());
    }

    @Test
    public void testPlay() throws Exception {
        open("colors_tones.mp4", 0, true);
        player.engine.setSpeed(2);
        long begin = System.nanoTime();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        double seconds = (System.nanoTime() - begin) * 1e-9;
        assertTrue("4 seconds at double speed took " + seconds, seconds > 1.8 && seconds < 8);
        assertEquals(4, player.engine.getStatus().time(), 0.15);
        double last = -1;
        for (Frame frame : player.frames) {
            assertTrue("frame at " + frame.time() + " after the one at " + last, frame.time() > last);
            last = frame.time();
            checkColor(frame);
        }
        assertEquals(3.9, last, 0.001);
        // Some may be skipped in a busy computer
        assertTrue("frames " + player.count(), player.count() > 20 && player.count() <= 40);
    }

    @Test
    public void testPlayAgainAfterEnd() throws Exception {
        open("colors_tones.mp4", 3.5, true);
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertTrue(player.frames.get(0).time() >= 3.4);
        int count = player.count();
        player.engine.play();
        player.awaitFrame(count + 2);
        assertEquals(State.PLAYING, player.engine.getStatus().state());
        assertEquals(0, player.frames.get(count).time(), 0.001);
    }

    @Test
    public void testLoop() throws Exception {
        open("colors_tones.mp4", 3.6, true);
        player.engine.setLoop(true);
        player.await("the second time", () -> player.count() > 8 && player.last().time() < 3);
        assertEquals(State.PLAYING, player.engine.getStatus().state());
    }

    @Test
    public void testExactSeeks() throws Exception {
        open("colors_tones.mp4", 0, false);
        player.awaitFrame(1);
        int id = 0;
        // Forwards and backwards, at a frame and between two
        for (double time : new double[] { 2.35, 1.0, 3.99, 0.05, 2.0, 1.95, 3.2, 0 }) {
            Frame frame = player.seek(++id, time, true);
            double expected = Math.floor(time / FRAME + 0.01) * FRAME;
            assertEquals("seek to " + time, expected, frame.time(), 0.001);
            checkColor(frame);
        }
        // After the end: the last frame
        assertEquals(3.9, player.seek(++id, 100, true).time(), 0.001);
    }

    @Test
    public void testFastSeek() throws Exception {
        open("colors_tones.mp4", 0, false);
        player.awaitFrame(1);
        // To a keyframe near it, whose time is then told
        double time = player.seek(1, 2.8, false).time();
        assertTrue("seek to " + time, Math.abs(time - 2.1) < 0.001 || Math.abs(time - 3) < 0.001);
        assertEquals(time, player.engine.getStatus().time(), 0.001);
    }

    /**
     * In formats without an index seeking goes to any packet, and the decoder of
     * MPEG-4 makes grey frames until a keyframe: an MPEG transport stream of 5 frames
     * per second and 24 seconds, with one color every 6 seconds and keyframes at 0,
     * 11.6 and 23.2 seconds.
     */
    @Test
    public void testSeeksToDistantKeyframes() throws Exception {
        int packets = PlayerVideo.maxWithoutFrames;
        try {
            // Then with fewer packets, as if the keyframes were further apart
            for (int max : new int[] { packets, 30 }) {
                PlayerVideo.maxWithoutFrames = max;
                open("colors_distant_keyframes.ts", 0, false);
                player.awaitFrame(1);
                int id = 0;
                for (double time : new double[] { 13, 2.6, 11, 23, 11.4, 11.6, 17.8, 23.8, 5.4 }) {
                    Frame frame = player.seek(++id, time, true);
                    assertEquals("seek to " + time, time, frame.time(), 0.001);
                    checkColor(frame, 6);
                }
                // To a keyframe: that is the last one if there is none after it
                Frame frame = player.seek(++id, 23.6, false);
                assertEquals(23.2, frame.time(), 0.001);
                checkColor(frame, 6);
                close();
            }
        } finally {
            PlayerVideo.maxWithoutFrames = packets;
        }
    }

    /**
     * An MP4 file without the table of its keyframes, as if all were: seeking goes to
     * any frame. MPEG-4, 10 frames per second, 8 seconds, with a keyframe every 2
     * seconds that starts 0.3 seconds of black, followed by a color.
     */
    @Test
    public void testSeeksWithoutKeyframeTable() throws Exception {
        String media = new String(getResource("colors_black.mp4"), StandardCharsets.ISO_8859_1);
        assertTrue(media.contains("stss"));
        player = new Player(media.replace("stss", "free").getBytes(StandardCharsets.ISO_8859_1), "colors.mp4", 0,
                false);
        player.awaitFrame(1);
        int id = 0;
        for (double time : new double[] { 1.5, 5.1, 2.9, 7.9, 3.9, 0.5, 6.9 }) {
            Frame frame = player.seek(++id, time, true);
            assertEquals("seek to " + time, time, frame.time(), 0.001);
            checkColor(frame, 2);
        }
    }

    /**
     * @return a reader that takes some time to give a file, in small parts: else a
     *         small one is read to its end before it starts playing.
     */
    private static FFmpegLibs.Reader slowly(FFmpegLibs.Reader reader) {
        return new FFmpegLibs.Reader() {
            @Override
            public long size() {
                return reader.size();
            }

            @Override
            public int read(long position, byte[] buffer, int length) throws IOException {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return reader.read(position, buffer, Math.min(length, 500));
            }
        };
    }

    /**
     * Recordings whose picture changes only at times: slides, and a screen where 8
     * frames come every 3 seconds, with a single keyframe and 7 seconds of a tone.
     * What is read long before its time is not skipped as if it was late, and the
     * last frames before a pause do not stay in the decoder until its end.
     */
    @Test
    public void testPausesInVideo() throws Exception {
        double ahead = PlayerEngine.maxAhead;
        // As if the pauses were much longer than what is read ahead
        PlayerEngine.maxAhead = 0.5;
        List<Player> players = new ArrayList<>();
        try {
            for (String name : new String[] { "slides_tone.mp4", "bursts_tone.mp4" }) {
                players.add(new Player(slowly(getReader(getResource(name))), name, 0, true));
            }
            List<List<Double>> times = new ArrayList<>();
            for (Player played : players) {
                played.await("the end", () -> played.engine.getStatus().state() == State.ENDED);
                List<Double> shown = new ArrayList<>();
                for (int i = 0; i < played.count(); i++) {
                    Frame frame = played.frames.get(i);
                    checkColor(frame, 3);
                    assertEquals("delay of the frame at " + frame.time(), 0, played.delays.get(i), 0.4);
                    shown.add(Math.rint(frame.time() * 10) / 10);
                }
                times.add(shown);
            }
            assertEquals(List.of(0.0, 3.0, 6.0), times.get(0));
            // The first and the last ones of each time that the screen changed
            assertTrue(times.toString(), times.get(1).containsAll(List.of(0.0, 0.7, 3.0, 3.7, 6.0, 6.7)));
        } finally {
            PlayerEngine.maxAhead = ahead;
            players.forEach(played -> played.engine.close());
        }
    }

    /**
     * The decoder falls behind, here because the clock goes forward: it goes on from
     * a keyframe, as from another frame the pictures would have parts of others. If
     * there is none, all is decoded, without reading it again. Videos of 10 frames
     * per second and 8 seconds, with a color every 2 seconds, one with a single
     * keyframe and another with one for each color, which starts with black.
     */
    @Test
    public void testDecoderBehind() throws Exception {
        for (String name : new String[] { "colors_onekey.mp4", "colors_black.mp4" }) {
            open(name, 0, true);
            player.engine.setSpeed(2);
            player.awaitFrame(3);
            int serial = 0;
            while (player.engine.isStaleNow(serial)) {
                serial++;
            }
            player.engine.clock.set(5.2);
            player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
            int after = 0;
            for (Frame frame : player.frames) {
                if (!name.contains("black") || (frame.time() + 0.001) % 2 > 0.3) {
                    checkColor(frame, 2);
                }
                after += frame.time() > 5 ? 1 : 0;
            }
            assertEquals(7.9, player.last().time(), 0.001);
            assertTrue(name + ": " + after, after > 10);
            assertFalse(name + " read again", player.engine.isStaleNow(serial));
            close();
        }
    }

    /**
     * Paused while the frame shown is late, here because showing each one takes long:
     * the next ones are shown up to the time told.
     */
    @Test
    public void testPauseWhenLate() throws Exception {
        open("colors_onekey.mp4", 0, true);
        player.cost = 800;
        player.await("3 seconds", () -> player.engine.getStatus().time() > 3);
        assertTrue("frame of " + player.last().time(), player.last().time() < 2.7);
        player.engine.pause();
        player.cost = 0;
        checkPaused(3);
    }

    /**
     * Waits until the frame shown is that of the time told, after a time.
     */
    private void checkPaused(double after) throws InterruptedException {
        // The last one up to it
        player.await("the frame of that time", () -> player.last()
                .time() > Math.floor(player.engine.getStatus().time() / FRAME + 0.0001) * FRAME - 0.001);
        assertTrue("frame of " + player.last().time(), player.last().time() > after - FRAME - 0.001);
        // Nothing else comes
        int count = player.count();
        Thread.sleep(200);
        assertEquals(count, player.count());
        for (Frame frame : player.frames) {
            checkColor(frame, 2);
        }
    }

    /**
     * The decoder can't keep up, here because it waits for each frame to be shown, and
     * there is no other keyframe: what comes next is skipped. If it is paused, or
     * the next or the previous frame is asked, that of the time told is shown, and also
     * if the speed is lowered, as then the next keyframe takes longer to come.
     */
    @Test
    public void testTooSlow() throws Exception {
        double late = PlayerVideo.veryLate;
        PlayerVideo.veryLate = 0.1;
        try {
            for (String asked : new String[] { "pause", "next", "previous", "slower" }) {
                open("colors_onekey.mp4", 0, false);
                player.awaitFrame(1);
                player.cost = 400;
                player.engine.setSpeed(4);
                player.engine.play();
                player.await("skipping", () -> player.engine.isSkipping() && player.engine.getStatus().time() > 5);
                player.cost = 0;
                double after = 5;
                switch (asked) {
                    case "next":
                        player.engine.step(true);
                        break;
                    case "previous":
                        player.engine.step(false);
                        after -= FRAME;
                        break;
                    case "slower":
                        player.engine.setSpeed(1);
                        player.await("a frame of that time", () -> player.last().time() > 5 - FRAME);
                        assertTrue("time " + player.engine.getStatus().time(), player.engine.getStatus().time() < 7.5);
                    default:
                        player.engine.pause();
                }
                checkPaused(after);
                close();
            }
        } finally {
            PlayerVideo.veryLate = late;
        }
    }

    /**
     * A damaged timestamp of an hour later, in a part that is skipped because the
     * decoder is late: it is not waited for. A video of 5 frames per second and 24
     * seconds, with keyframes at 0, 11.6 and 23.2 seconds.
     */
    @Test
    public void testWrongTimeWhileSkipping() throws Exception {
        byte[] media = getResource("colors_distant_keyframes.ts");
        FFmpegVideoTest.setTime(media, 40, 3600);
        player = new Player(media, "a.ts", 0, true);
        player.awaitFrame(3);
        player.engine.clock.set(12);
        player.await("the next keyframe", () -> player.last().time() > 11.5);
        checkColor(player.last(), 6);
        player.engine.seek(1, 21, true);
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertEquals(23.8, player.last().time(), 0.001);
    }

    /**
     * 40 seconds without frames, in a part that is skipped because showing the frames
     * takes long: only they are passed over, not what comes after them, at 60 seconds,
     * before the next keyframe, at 63.2.
     */
    @Test
    public void testGapWhileSkipping() throws Exception {
        byte[] media = getResource("colors_distant_keyframes.ts");
        for (int i = 100; i < 120; i++) {
            FFmpegVideoTest.setTime(media, i, 1.4 + i / 5.0 + 40);
        }
        double late = PlayerVideo.veryLate;
        PlayerVideo.veryLate = 0.1;
        try {
            player = new Player(media, "a.ts", 11.7, false);
            player.awaitFrame(1);
            player.cost = 400;
            player.engine.setSpeed(4);
            player.engine.play();
            double before = 0;
            boolean skipping = false;
            boolean after = false;
            while (before < 63) {
                double time = player.engine.getStatus().time();
                skipping |= player.engine.isSkipping();
                after |= time > 60.2 && time < 62.8;
                assertNotEquals(State.ENDED, player.engine.getStatus().state());
                before = time;
                Thread.sleep(2);
            }
            assertTrue("nothing skipped", skipping);
            assertTrue("what comes after the gap was not played", after);
            assertEquals(64, player.engine.getStatus().info().duration(), 0.5);
        } finally {
            PlayerVideo.veryLate = late;
        }
    }

    /**
     * Too fast for all the frames to be shown: when it is paused, that of the time told
     * is, although it was already skipped.
     */
    @Test
    public void testPauseWhenFast() throws Exception {
        open("colors_onekey.mp4", 0, false);
        player.awaitFrame(1);
        player.engine.setSpeed(16);
        for (int i = 1; i <= 12; i++) {
            player.seek(i, 0, true);
            int count = player.count();
            player.engine.play();
            double time = 2 + 0.23 * i;
            player.await("some seconds", () -> player.engine.getStatus().time() > time);
            player.engine.pause();
            player.await("the frame of that time", () -> player.last().time() > player.engine.getStatus().time() - FRAME
                    - 0.001);
            // And then the next one
            Thread.sleep(50);
            double shown = player.last().time();
            assertTrue("frames " + (player.count() - count), player.count() - count < shown / FRAME);
            int before = player.count();
            player.engine.step(true);
            player.awaitFrame(before + 1);
            assertEquals(shown + FRAME, player.last().time(), 0.001);
        }
    }

    @Test
    public void testOpenAtTime() throws Exception {
        open("colors_tones.mp4", 2.5, false);
        player.awaitFrame(1);
        assertEquals(1, player.count());
        assertEquals(2.5, player.last().time(), 0.001);
        checkColor(player.last());
    }

    @Test
    public void testSteps() throws Exception {
        open("colors_tones.mp4", 0, false);
        player.awaitFrame(1);
        player.seek(1, 1.1, true);
        int count = player.count();
        for (double expected : new double[] { 1.2, 1.3, 1.4 }) {
            player.engine.step(true);
            player.awaitFrame(++count);
            assertEquals(expected, player.last().time(), 0.001);
            player.await("time", () -> Math.abs(player.engine.getStatus().time() - expected) < 0.001);
        }
        // Over a keyframe too
        for (double expected : new double[] { 1.3, 1.2, 1.1, 1.0, 0.9 }) {
            player.engine.step(false);
            player.awaitFrame(++count);
            assertEquals(expected, player.last().time(), 0.001);
            player.await("time", () -> Math.abs(player.engine.getStatus().time() - expected) < 0.001);
        }
        assertEquals(State.PAUSED, player.engine.getStatus().state());
        // Plays from there
        player.engine.play();
        player.awaitFrame(count + 3);
        assertTrue(player.last().time() > 1.0 && player.last().time() < 2);
    }

    /**
     * The previous frame is asked when that of a seek was not shown yet: it is the one
     * before that.
     */
    @Test
    public void testStepBackWhileSeeking() throws Exception {
        String name = "colors_tones.mp4";
        player = new Player(slowly(getReader(getResource(name))), name, 0, false);
        player.awaitFrame(1);
        int count = 1;
        for (boolean exact : new boolean[] { true, false }) {
            // Before it can be done
            synchronized (player.engine.lock) {
                player.engine.seek(count, 2.35, exact);
                player.engine.step(false);
            }
            player.awaitFrame(++count);
            assertEquals(2.2, player.last().time(), 0.001);
        }
        // Back to it
        synchronized (player.engine.lock) {
            player.engine.seek(count, 1.05, true);
            player.engine.step(true);
            player.engine.step(false);
        }
        player.awaitFrame(++count);
        assertEquals(1.0, player.last().time(), 0.001);
        Thread.sleep(200);
        assertEquals(count, player.count());
    }

    /**
     * Frame by frame up to the end of a video with sound, beyond what is read ahead:
     * the sound, which is not heard, does not stop the reading.
     */
    @Test
    public void testStepsBeyondWhatIsReadAhead() throws Exception {
        double ahead = PlayerEngine.maxAhead;
        PlayerEngine.maxAhead = 0.5;
        try {
            String name = "colors_tones.mp4";
            player = new Player(slowly(getReader(getResource(name))), name, 0, false);
            player.awaitFrame(1);
            for (int i = 1; i < 40; i++) {
                player.engine.step(true);
                player.awaitFrame(i + 1);
                assertEquals(i * FRAME, player.last().time(), 0.001);
                checkColor(player.last());
            }
            // Nothing after the last one: the previous one is still the one before it
            for (int i = 0; i < 2; i++) {
                player.engine.step(true);
                Thread.sleep(100);
            }
            assertEquals(40, player.count());
            player.engine.step(false);
            player.awaitFrame(41);
            assertEquals(3.8, player.last().time(), 0.001);
            // Played from there, with its sound
            player.engine.play();
            player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
            assertTrue(player.takeRecorded().length > 0);
            close();

            // Slides, one every 3 seconds: there is none in what is read ahead
            name = "slides_tone.mp4";
            player = new Player(slowly(getReader(getResource(name))), name, 0, false);
            for (int i = 0; i < 3; i++) {
                if (i > 0) {
                    player.engine.step(true);
                }
                player.awaitFrame(i + 1);
                assertEquals(3 * i, player.last().time(), 0.001);
                checkColor(player.last(), 3);
                // Until nothing else is read
                Thread.sleep(300);
            }
        } finally {
            PlayerEngine.maxAhead = ahead;
        }
    }

    @Test
    public void testSound() throws Exception {
        open("colors_tones.mp4", 0, true);
        for (int second : new int[] { 2, 0, 3, 1 }) {
            player.engine.seek(second + 1, second + 0.1, true);
            player.await("seek", () -> player.engine.getStatus().seekId() == second + 1);
            player.await("sound", () -> player.engine.getStatus().time() > second + 0.6);
            player.engine.pause();
            byte[] sound = player.takeRecorded();
            // That of the seek before it, which was still to be played, comes first
            sound = Arrays.copyOfRange(sound, sound.length / 2 / 4 * 4, sound.length);
            assertEquals("tone at second " + second, TONES[second], getFrequency(sound), TONES[second] * 0.04);
            player.engine.play();
        }
    }

    @Test
    public void testSpeedKeepsPitch() throws Exception {
        for (double speed : new double[] { 0.5, 2 }) {
            open("colors_tones.mp4", 1.05, false);
            player.engine.setSpeed(speed);
            player.awaitFrame(1);
            player.engine.play();
            player.await("sound", () -> player.engine.getStatus().time() > 1.6);
            byte[] sound = player.takeRecorded();
            double written = sound.length / (double) PlayerAudioDevice.FRAME_SIZE / PlayerAudioDevice.RATE;
            sound = Arrays.copyOf(sound, (int) (0.6 / speed / written * sound.length) / 4 * 4);
            assertEquals("tone at speed " + speed, TONES[1], getFrequency(sound), TONES[1] * 0.06);
            close();
        }
        player = null;
    }

    @Test
    public void testVolume() throws Exception {
        open("colors_tones.mp4", 0, false);
        player.engine.setVolume(0);
        player.awaitFrame(1);
        player.engine.play();
        player.await("sound", () -> player.engine.getStatus().time() > 0.3);
        for (byte b : player.takeRecorded()) {
            assertEquals(0, b);
        }
    }

    @Test
    public void testView() throws Exception {
        open("colors_tones.mp4", 0, false);
        player.awaitFrame(1);
        // Shown again, reduced, when the size changes while it is paused
        player.engine.setView(new View(32, 100, 0, false, false));
        player.awaitFrame(2);
        assertEquals(32, player.last().width());
        assertEquals(24, player.last().height());
        assertEquals(0, player.last().time(), 0.001);
        checkColor(player.last());
        // Never enlarged
        player.engine.setView(new View(1000, 1000, 1, false, false));
        player.awaitFrame(3);
        assertEquals(48, player.last().width());
        assertEquals(64, player.last().height());
        checkColor(player.last());
        for (boolean blur : new boolean[] { false, true }) {
            int count = player.count();
            player.engine.setView(new View(1000, 1000, 0, true, blur));
            player.awaitFrame(count + 1);
            int[] color = player.last().color();
            assertEquals(color[0], color[1], 2);
            assertEquals(color[0], color[2], 2);
            assertTrue("gray " + color[0], color[0] > 40 && color[0] < 120);
        }
    }

    @Test
    public void testRotatedVideo() throws Exception {
        open("colors.mp4", 0, false);
        player.awaitFrame(1);
        Info info = player.engine.getStatus().info();
        assertEquals(48, info.width());
        assertEquals(64, info.height());
        assertTrue(info.audioTracks().isEmpty());
        assertEquals(48, player.last().width());
        assertEquals(64, player.last().height());
        assertEquals(1.5, player.seek(1, 1.5, true).time(), 0.001);
        checkColor(player.last());
    }

    /**
     * A raw H.264 stream, without timestamps nor duration: 25 frames per second, 8
     * seconds, with a keyframe at the start of each one.
     */
    @Test
    public void testRawStream() throws Exception {
        open("colors.264", 0, false);
        player.awaitFrame(1);
        assertEquals(8, player.engine.getStatus().info().duration(), 0.05);
        assertEquals(5.4, player.seek(1, 5.41, true).time(), 0.001);
        assertEquals(2.0, player.seek(2, 2.0, true).time(), 0.001);
        // Blue, the third color
        assertTrue(player.last().color()[2] > 200 && player.last().color()[0] < 50);
        assertEquals(6.0, player.seek(3, 6.9, false).time(), 0.001);
        player.engine.setSpeed(4);
        player.engine.play();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertEquals(8, player.engine.getStatus().time(), 0.1);
    }

    /**
     * The raw stream of testRawStream, tagged as having linear light, as the ProRes
     * RAW decoder tags its frames since FFmpeg 9: they are converted to the
     * transfer function of screens, which makes its last color, gray, brighter.
     */
    @Test
    public void testLinearLight() throws Exception {
        open("colors_linear.264", 0, false);
        player.awaitFrame(1);
        int[] color = player.seek(1, 7.5, true).color();
        for (int i = 0; i < 3; i++) {
            assertEquals("gray", 192, color[i], 24);
        }
    }

    /**
     * The raw stream of testRawStream, tagged as HDR10: its colors are converted to
     * those of usual screens, which makes its gray brighter, and they are the same
     * if the frames are reduced.
     */
    @Test
    public void testHdr() throws Exception {
        open("colors_hdr.264", 0, false);
        player.awaitFrame(1);
        assertEquals(64, player.seek(1, 7.5, true).width());
        int[] color = player.last().color();
        for (int i = 0; i < 3; i++) {
            assertEquals("gray", 185, color[i], 8);
        }
        int count = player.count();
        player.engine.setView(new View(32, 24, 0, false, false));
        player.awaitFrame(count + 1);
        assertEquals(32, player.last().width());
        for (int i = 0; i < 3; i++) {
            assertEquals("gray, reduced", color[i], player.last().color()[i], 2);
        }
    }

    /**
     * A format that can't seek and does not tell its duration, as those of many
     * games: it is read again from its start. Red for 1 s, then lime for 1 s, at 30
     * frames per second.
     */
    @Test
    public void testFormatWithoutSeeking() throws Exception {
        open("colors.roq", 0, false);
        player.awaitFrame(1);
        assertEquals(2, player.engine.getStatus().info().duration(), 0.05);
        assertEquals(0, player.last().time(), 0.001);
        assertTrue(player.last().color()[0] > 200 && player.last().color()[1] < 50);
        Frame lime = player.seek(1, 1.5, true);
        assertEquals(1.5, lime.time(), 0.001);
        assertTrue(lime.color()[1] > 200 && lime.color()[0] < 50);
        Frame red = player.seek(2, 0.2, true);
        assertEquals(0.2, red.time(), 0.001);
        assertTrue(red.color()[0] > 200 && red.color()[1] < 50);
        player.engine.setSpeed(4);
        player.engine.play();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertTrue("last frame " + player.last().time(), player.last().time() > 1.9);
    }

    /**
     * A video without keyframes, as some damaged ones: its frames are shown as the
     * decoder can make them, as the video thumbs do, instead of nothing.
     */
    @Test
    public void testDamagedVideo() throws Exception {
        open("colors_no_keyframes.264", 0, false);
        player.engine.setSpeed(8);
        player.engine.play();
        player.await("the end",
                () -> player.engine.getStatus().state() == State.ENDED || player.engine.getStatus().failure() != null);
        assertNull(player.engine.getStatus().failure());
        assertTrue("frames " + player.count(), player.count() > 10);
        assertTrue("last frame " + player.last().time(), player.last().time() > 7);
    }

    @Test
    public void testPaletteAfterSeek() throws Exception {
        open("colors_pal8.avi", 0, false);
        player.awaitFrame(1);
        Frame first = player.last();
        player.seek(1, player.engine.getStatus().info().duration() - 0.01, true);
        Frame again = player.seek(2, 0, true);
        for (int i = 0; i < 3; i++) {
            assertEquals(first.color()[i], again.color()[i], 2);
        }
    }

    @Test
    public void testTruncatedFile() throws Exception {
        byte[] media = getResource("colors_tones.mp4");
        player = new Player(Arrays.copyOf(media, media.length * 6 / 10), "truncated.mp4", 0, false);
        player.awaitFrame(1);
        assertEquals(4, player.engine.getStatus().info().duration(), 0.05);
        // The last frame there is
        Frame last = player.seek(1, 3.5, true);
        assertTrue("last frame at " + last.time(), last.time() > 1 && last.time() < 3);
        checkColor(last);
        player.seek(2, 1, true);
        player.engine.play();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        Status status = player.engine.getStatus();
        assertNull(status.failure());
        // Now its duration is known
        assertTrue("duration " + status.info().duration(), status.info().duration() < 3.2);
    }

    /**
     * A file whose audio and video can't be decoded is told as such, not as played:
     * colors_tones.mp4 without its first atom, so that the positions of its data
     * are wrong.
     */
    @Test
    public void testNothingDecodable() throws Exception {
        open("colors_tones_no_ftyp.mp4", 0, true);
        player.await("failure", () -> player.engine.getStatus().failure() != null);
        assertEquals("Nothing could be decoded", player.engine.getStatus().failure());
        assertEquals(0, player.count());
    }

    @Test
    public void testNotMedia() throws Exception {
        player = new Player("This is not an audio or video file.".repeat(100).getBytes(), "text.mp4", 0, true);
        player.await("failure", () -> player.engine.getStatus().failure() != null);
        assertNull(player.engine.getStatus().info());
        assertEquals(0, player.count());
    }

    /**
     * Playing a file must not make the libraries connect to the addresses in it.
     */
    @Test
    public void testPlaylistDoesNotConnect() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(500);
            String address = "http://127.0.0.1:" + server.getLocalPort();
            String playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\n" + address + "/1.ts\n#EXTINF:10,\n"
                    + address + "/2.ts\n#EXT-X-ENDLIST\n";
            for (String name : new String[] { "list.m3u8", "list.mp4" }) {
                player = new Player(playlist.getBytes(), name, 0, true);
                player.await("failure", () -> player.engine.getStatus().failure() != null);
                assertThrows("connection made", SocketTimeoutException.class, server::accept);
                close();
            }
            player = null;
        }
    }

    /**
     * The sound ends long before the video, whose end was not read yet, so it is not
     * known that there is no more: the speed can be changed all the same. A file with
     * 30 seconds of video and half a second of sound.
     */
    @Test
    public void testSpeedAfterSoundEnds() throws Exception {
        FFmpegLibs.Reader all = getReader(getResource("short_tone.mp4"));
        CountDownLatch never = new CountDownLatch(1);
        player = new Player(new FFmpegLibs.Reader() {
            @Override
            public long size() {
                return all.size();
            }

            @Override
            public int read(long position, byte[] buffer, int length) throws IOException {
                // The last part takes until the player is closed
                long limit = all.size() * 9 / 10;
                if (position >= limit) {
                    try {
                        never.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return -1;
                    }
                }
                return all.read(position, buffer, (int) Math.min(length, limit - position));
            }
        }, "a.mp4", 0, true);
        player.await("the end of the sound", () -> player.engine.getStatus().time() > 1);
        for (double speed : new double[] { 2, 0.5, 1 }) {
            player.engine.setSpeed(speed);
            Thread.sleep(100);
            double time = player.engine.getStatus().time();
            long begin = System.nanoTime();
            Thread.sleep(500);
            double seconds = (System.nanoTime() - begin) * 1e-9;
            assertEquals(speed, (player.engine.getStatus().time() - time) / seconds, speed / 5);
        }
    }

    /**
     * As {@link #testVideoEndsFirst}, too fast for the sound to be heard: the time
     * goes on to its end, and the duration does not change.
     */
    @Test
    public void testVideoEndsFirstWhenFast() throws Exception {
        open("short_video_long_audio.mp4", 0, false);
        player.awaitFrame(1);
        double duration = player.engine.getStatus().info().duration();
        assertTrue("duration " + duration, duration > 4);
        player.engine.setSpeed(8);
        player.engine.play();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertEquals(duration, player.engine.getStatus().info().duration(), 0);
        assertEquals(duration, player.engine.getStatus().time(), 0.3);
        // What comes after the video can still be heard
        player.engine.setSpeed(1);
        player.engine.seek(1, duration - 0.5, true);
        player.takeRecorded();
        player.engine.play();
        player.await("the end again", () -> player.engine.getStatus().state() == State.ENDED);
        assertTrue(player.takeRecorded().length > PlayerAudioDevice.RATE * PlayerAudioDevice.FRAME_SIZE / 4);
    }

    /**
     * The audio goes on being played without breaks after the video ends, which is
     * not waited for. A file with 3 s of video and 30 s of audio.
     */
    @Test
    public void testVideoEndsFirst() throws Exception {
        // Not at the end of the video: what is read before it plays is not all
        open("short_video_long_audio.mp4", 1, true);
        player.await("the audio", () -> player.engine.getStatus().time() > 1.5);
        int starts = player.device.getStarts();
        player.await("the time after the video", () -> player.engine.getStatus().time() > 3.8);
        assertEquals("audio restarts", starts, player.device.getStarts());
        Status status = player.engine.getStatus();
        assertEquals(State.PLAYING, status.state());
        assertFalse(status.waiting());
        // The decoder has the last ones until the end of the file is read
        assertTrue("last frame " + player.last().time(), player.last().time() > 2.5);
    }

    private static byte[] element(int id, byte[]... contents) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int shift = 24; shift >= 0; shift -= 8) {
            if (id >>> shift != 0) {
                out.write(id >>> shift);
            }
        }
        long size = Stream.of(contents).mapToLong(content -> content.length).sum();
        out.writeBytes(ByteBuffer.allocate(8).putLong(size | 1L << 56).array());
        Stream.of(contents).forEach(out::writeBytes);
        return out.toByteArray();
    }

    private static byte[] number(long value) {
        return ByteBuffer.allocate(8).putLong(value).array();
    }

    private static byte[] cluster(int track, long millis, byte[] data) {
        // Its time after that of the cluster is 0, and it is a keyframe
        return element(0x1F43B675, element(0xE7, number(millis)),
                element(0xA3, new byte[] { (byte) (0x80 | track), 0, 0, (byte) 0x80 }, data));
    }

    private static byte[] audioTrack(int number, int channels) {
        byte[] rate = ByteBuffer.allocate(8).putDouble(8000).array();
        return element(0xAE, element(0xD7, number(number)), element(0x73C5, number(number)), element(0x83, number(2)),
                element(0x86, "A_PCM/INT/LIT".getBytes(StandardCharsets.US_ASCII)),
                element(0xE1, element(0xB5, rate), element(0x9F, number(channels)), element(0x6264, number(16))));
    }

    private static byte[] matroska(int videoSeconds, int... audio) throws IOException {
        return createMatroska(videoSeconds, 0, 1, audio);
    }

    /**
     * @param frameSize
     *            least number of bytes of each frame.
     * @param audioTracks
     *            all with the same.
     * @param audio
     *            starts and ends of its parts, in seconds.
     * @return a Matroska file with 10 frames per second.
     */
    static byte[] createMatroska(int videoSeconds, int frameSize, int audioTracks, int... audio) throws IOException {
        int end = Math.max(videoSeconds, audio[audio.length - 1]);
        return createMatroska(end * 10, i -> i < videoSeconds * 10, frameSize, audioTracks, 1, i -> IntStream
                .range(0, audio.length / 2).anyMatch(j -> i >= audio[2 * j] * 10 && i < audio[2 * j + 1] * 10));
    }

    /**
     * @param tenths
     *            how long it lasts, in tenths of a second: which of them have a frame
     *            and which ones have audio is told by the predicates.
     */
    private static byte[] createMatroska(int tenths, IntPredicate video, int frameSize, int audioTracks, int channels,
            IntPredicate audio) throws IOException {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB), "jpg", jpeg);
        // What comes after the end of the picture is ignored
        jpeg.writeBytes(new byte[Math.max(0, frameSize - jpeg.size())]);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(element(0x1A45DFA3, element(0x4282, "matroska".getBytes(StandardCharsets.US_ASCII))));
        // The segment, of an unknown size
        out.writeBytes(new byte[] { 0x18, 0x53, (byte) 0x80, 0x67, 1, -1, -1, -1, -1, -1, -1, -1 });
        out.writeBytes(element(0x1549A966, element(0x2AD7B1, number(1000000))));
        out.writeBytes(element(0x1654AE6B,
                element(0xAE, element(0xD7, number(1)), element(0x73C5, number(1)), element(0x83, number(1)),
                        element(0x86, "V_MJPEG".getBytes(StandardCharsets.US_ASCII)),
                        element(0x23E383, number(100000000)),
                        element(0xE0, element(0xB0, number(64)), element(0xBA, number(48)))),
                audioTrack(2, channels), audioTracks > 1 ? audioTrack(3, channels) : new byte[0]));
        for (int i = 0; i < tenths; i++) {
            if (video.test(i)) {
                out.writeBytes(cluster(1, i * 100, jpeg.toByteArray()));
            }
            for (int track = 2; track < 2 + audioTracks && audio.test(i); track++) {
                out.writeBytes(cluster(track, i * 100, new byte[1600 * channels]));
            }
        }
        return out.toByteArray();
    }

    /**
     * Plays a file for some time.
     *
     * @return the longest time between two frames shown, in seconds.
     */
    private double playAndGetLongestStep(byte[] media, double speed, double until) throws Exception {
        player = new Player(media, "a.mkv", 0, true);
        player.engine.setSpeed(speed);
        double last = 0;
        while (last < until) {
            Thread.sleep(5);
            Status status = player.engine.getStatus();
            assertNull(status.failure());
            assertTrue("time went back from " + last + " to " + status.time(), status.time() > last - 0.3);
            assertTrue("time jumped from " + last + " to " + status.time(), status.time() < last + 1.5 * speed);
            last = status.time();
        }
        double step = 0;
        synchronized (player) {
            for (int i = 1; i < player.frames.size(); i++) {
                step = Math.max(step, Math.abs(player.frames.get(i).time() - player.frames.get(i - 1).time()));
            }
        }
        return step;
    }

    /**
     * So much is read before the audio device opens that the video does not wait for
     * it: when it does, it is heard.
     */
    @Test
    public void testAudioDeviceOpenedLate() throws Exception {
        player = new Player(createMatroska(2, 4 << 20, 1, 0, 2), "a.mkv", 0, false);
        PlayerAudioDevice.Opener opener = player.engine.getAudioOpener();
        player.engine.setAudioOpener(millis -> {
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            return opener.open(millis);
        });
        player.engine.play();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertEquals(0, player.engine.getStatus().info().audioTrack());
        assertTrue("not started", player.device.getStarts() > 0);
    }

    private static FFmpegLibs.Reader getReader(byte[] media) {
        return new FFmpegLibs.Reader() {
            @Override
            public long size() {
                return media.length;
            }

            @Override
            public int read(long position, byte[] buffer, int length) {
                int n = (int) Math.min(length, media.length - position);
                if (n <= 0) {
                    return -1;
                }
                System.arraycopy(media, (int) position, buffer, 0, n);
                return n;
            }
        };
    }

    /**
     * Makes one packet of the video of a file impossible to decode.
     */
    private static byte[] damagePacket(byte[] media, int number) throws IOException {
        byte[] damaged = media.clone();
        FFmpegApi.AVFormatContext input = FFmpegLibs.openInput(getReader(media), "a.mp4", null, Map.of(),
                FFmpegLibs.deadline(60000));
        FFmpegApi.AVPacket packet = FFmpegApi.av_packet_alloc();
        try {
            FFmpegApi.avformat_find_stream_info(input);
            int index = FFmpegVideo.findVideoStream(input);
            int count = 0;
            while (FFmpegApi.av_read_frame(input, packet) >= 0) {
                if (packet.stream_index() == index && count++ == number) {
                    Arrays.fill(damaged, (int) packet.pos(), (int) packet.pos() + packet.size(), (byte) 0x55);
                }
                FFmpegApi.av_packet_unref(packet);
            }
        } finally {
            FFmpegApi.av_packet_free(packet);
            FFmpegLibs.closeInput(input);
        }
        return damaged;
    }

    /**
     * A damaged packet near the end, which the threads of the decoder tell when they
     * give their last frames: those after it are shown.
     */
    @Test
    public void testDamagedPacketNearEnd() throws Exception {
        player = new Player(damagePacket(getResource("colors.mp4"), 33), "colors.mp4", 0, false);
        player.awaitFrame(1);
        assertEquals(3.5, player.seek(1, 3.5, true).time(), 0.001);
        assertEquals(3.9, player.seek(2, 3.9, true).time(), 0.001);
    }

    /**
     * Steps asked before the ones before them are done.
     */
    @Test
    public void testQuickSteps() throws Exception {
        open("colors_tones.mp4", 0, false);
        player.awaitFrame(1);
        player.seek(1, 2, true);
        for (int i = 0; i < 3; i++) {
            player.engine.step(true);
        }
        player.await("3 steps", () -> Math.abs(player.last().time() - 2.3) < 0.001);
        for (int i = 0; i < 5; i++) {
            player.engine.step(false);
        }
        player.await("5 steps back", () -> Math.abs(player.last().time() - 1.8) < 0.001);
        // Nothing else comes
        Thread.sleep(300);
        assertEquals(1.8, player.last().time(), 0.001);
        assertEquals(1.8, player.engine.getStatus().time(), 0.001);
    }

    /**
     * Played before the previous frame, asked just before, is shown: with its sound,
     * up to the end.
     */
    @Test
    public void testPlayWhileSteppingBack() throws Exception {
        String name = "colors_tones.mp4";
        player = new Player(slowly(getReader(getResource(name))), name, 2, false);
        player.awaitFrame(1);
        player.engine.step(false);
        player.engine.play();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertEquals(3.9, player.last().time(), 0.001);
        double sound = player.takeRecorded().length / (double) PlayerAudioDevice.FRAME_SIZE / PlayerAudioDevice.RATE;
        assertTrue(sound + " s", sound > 1.9);
    }

    /**
     * Played from the end of the audio: there is nothing to hear, but it did not fail.
     */
    @Test
    public void testAudioFromItsEnd() throws Exception {
        byte[] wav = AudioConverterTest.wav(16000, AudioConverterTest.tone(300, 16000, 0.5));
        player = new Player(wav, "a.wav", 1, true);
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED
                || player.engine.getStatus().failure() != null);
        assertNull(player.engine.getStatus().failure());
        player.engine.play();
        player.await("playing from the start", () -> player.engine.getStatus().state() == State.PLAYING
                && player.engine.getStatus().time() > 0.2);
    }

    /**
     * A damaged position in the index of an MP4 file, after its end, is not taken as
     * the end of the video, nor of the sound.
     */
    @Test
    public void testDamagedPositionInIndex() throws Exception {
        byte[] original = getResource("colors_tones.mp4");
        ByteBuffer media = ByteBuffer.wrap(original.clone());
        int damaged = 0;
        for (int i = 0; i + 16 < original.length; i++) {
            if (media.getInt(i) == 0x7374636f) {
                // The table of positions of a track (stco): one in the middle
                int count = media.getInt(i + 8);
                media.putInt(i + 12 + 4 * (count / 3), Integer.MAX_VALUE);
                damaged++;
            }
        }
        assertEquals(2, damaged);
        player = new Player(media.array(), "a.mp4", 0, true);
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertEquals(4, player.engine.getStatus().info().duration(), 0.05);
        assertTrue("last frame at " + player.last().time(), player.last().time() > 3.5);
        assertEquals(3.5, player.seek(1, 3.5, true).time(), 0.001);
        checkColor(player.last());
    }

    /**
     * Two channels called left and two called right: all are heard, each one in its
     * side.
     */
    @Test
    public void testRepeatedChannelNames() throws Exception {
        assertEquals("pan=stereo|c0<c0+c2|c1<c1+c3,", PlayerAudio.getMixer("4 channels (FL+FR+FL+FR)"));
        assertEquals("pan=stereo|c0<c0+c1+c2|c1<c0+c1+c2,", PlayerAudio.getMixer("3 channels (FC+FC+FC)"));
        assertEquals("", PlayerAudio.getMixer("5.1(side)"));
        assertEquals("pan=stereo|c0<c0+c1|c1<c0-c1,", PlayerAudio.getMixer("ambisonic 1"));
        assertEquals("pan=stereo|c0<c0+c1+c9|c1<c0-c1+c10,", PlayerAudio.getMixer("ambisonic 2+stereo"));
        player = new Player(AudioConverterTest.getRepeatedChannels(), "a.caf", 0, true);
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        byte[] recorded = player.takeRecorded();
        byte[][] sides = new byte[2][recorded.length];
        for (int i = 0; i + 3 < recorded.length; i += 4) {
            for (int side = 0; side < 2; side++) {
                // In both, as the frequency is measured in the first one
                System.arraycopy(recorded, i + 2 * side, sides[side], i, 2);
            }
        }
        assertEquals(300, getFrequency(sides[0]), 5);
        assertEquals(500, getFrequency(sides[1]), 5);
    }

    /**
     * @param side
     *            0 for the left one.
     * @return how loud a tone is in a side of what was played, from 0 to 1.
     */
    private static double getLevel(byte[] samples, int side, int frequency) {
        int count = samples.length / PlayerAudioDevice.FRAME_SIZE;
        double sin = 0;
        double cos = 0;
        for (int i = 0; i < count; i++) {
            int at = i * PlayerAudioDevice.FRAME_SIZE + 2 * side;
            int sample = (samples[at] & 0xff) | (samples[at + 1] << 8);
            double angle = 2 * Math.PI * frequency * i / PlayerAudioDevice.RATE;
            sin += sample * Math.sin(angle);
            cos += sample * Math.cos(angle);
        }
        return 2 * Math.hypot(sin, cos) / count / Short.MAX_VALUE;
    }

    /**
     * Plays audio files to their ends, at the same time.
     */
    private static List<byte[]> playAll(Map<String, byte[]> files) throws Exception {
        List<Player> players = new ArrayList<>();
        try {
            files.forEach((name, media) -> players.add(new Player(media, name, 0, true)));
            List<byte[]> recorded = new ArrayList<>();
            for (Player played : players) {
                played.await("the end", () -> played.engine.getStatus().state() == State.ENDED);
                assertNull(played.engine.getStatus().failure());
                assertEquals(0, played.engine.getStatus().info().audioTrack());
                recorded.add(played.takeRecorded());
            }
            return recorded;
        } finally {
            players.forEach(played -> played.engine.close());
        }
    }

    /**
     * @return a WAV file with the names of its channels.
     */
    private static byte[] withNames(byte[] wav, int names) {
        ByteBuffer from = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer to = ByteBuffer.allocate(wav.length + 24).order(ByteOrder.LITTLE_ENDIAN);
        to.put(wav, 0, 36);
        to.putInt(4, wav.length + 16).putInt(16, 40).putShort(20, (short) 0xfffe);
        // PCM of 16 bits, as an extensible format
        to.putShort((short) 22).putShort((short) 16).putInt(names).putInt(1).putInt(0x100000);
        to.putInt(0xaa000080).putInt(0x719b3800);
        to.put(wav, 36, wav.length - 36);
        assertEquals(1, from.getShort(20));
        return to.array();
    }

    /**
     * Channels that FFmpeg does not know how to mix, or one of which it leaves out, as
     * that for bass, which the fourth of 6 or more channels without names could be.
     */
    @Test
    public void testAllChannelsAreHeard() throws Exception {
        int[] counts = { 3, 6, 9, 2 };
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int count : counts) {
            IntToDoubleFunction[] tones = new IntToDoubleFunction[count];
            for (int i = 0; i < count; i++) {
                tones[i] = AudioConverterTest.tone(300 + 100 * i, 16000, 0.8);
            }
            byte[] wav = AudioConverterTest.wav(16000, tones);
            // The last one is left and bass
            files.put(count + ".wav", count == 2 ? withNames(wav, 9) : wav);
        }
        List<byte[]> recorded = playAll(files);
        for (int k = 0; k < counts.length; k++) {
            for (int i = 0; i < counts[k]; i++) {
                for (int side = 0; side < 2; side++) {
                    assertEquals("channel " + i + " of " + counts[k], 0.8 / counts[k],
                            getLevel(recorded.get(k), side, 300 + 100 * i), 0.2 / counts[k]);
                }
            }
        }
    }

    /**
     * Audio whose channels change, but not how many they are: a second of 300 Hz in
     * the left, right and center ones, and another of 500 Hz in the left, right and
     * back ones. The second one is heard too. And sound from all around, with 300 Hz
     * from behind, which is heard in both sides, and 500 Hz from the left.
     */
    @Test
    public void testChannelLayouts() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (String name : new String[] { "layout_change.ac3", "ambisonic.opus" }) {
            try (InputStream in = getClass().getResourceAsStream("/audio/" + name)) {
                files.put(name, in.readAllBytes());
            }
        }
        List<byte[]> recorded = playAll(files);
        byte[] sound = recorded.get(0);
        assertEquals(2, sound.length / (double) PlayerAudioDevice.FRAME_SIZE / PlayerAudioDevice.RATE, 0.15);
        int half = sound.length / 2 / 4 * 4;
        assertEquals(300, getFrequency(Arrays.copyOf(sound, half)), 5);
        assertEquals(500, getFrequency(Arrays.copyOfRange(sound, half, sound.length)), 5);

        sound = recorded.get(1);
        for (int side = 0; side < 2; side++) {
            assertEquals(0.15, getLevel(sound, side, 300), 0.03);
            assertEquals(side == 0 ? 0.3 : 0, getLevel(sound, side, 500), 0.03);
        }
    }

    /**
     * An audio file with two tracks, one of an unknown format, which can't be chosen:
     * the other one goes on.
     */
    @Test
    public void testUnknownTrack() throws Exception {
        String media;
        try (InputStream in = getClass().getResourceAsStream("/audio/two_tracks.m4a")) {
            media = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
        int format = media.lastIndexOf("mp4a");
        int details = media.indexOf("esds", format);
        assertTrue(format > media.indexOf("mp4a") && details > 0);
        media = media.substring(0, format) + "zzzz" + media.substring(format + 4, details) + "zzzz"
                + media.substring(details + 4);
        player = new Player(media.getBytes(StandardCharsets.ISO_8859_1), "a.m4a", 0, true);
        player.await("playing", () -> player.engine.getStatus().time() > 0.3);
        player.engine.setAudioTrack(1);
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED
                || player.engine.getStatus().failure() != null);
        assertNull(player.engine.getStatus().failure());
        assertEquals(0, player.engine.getStatus().info().audioTrack());
        assertEquals(300, getFrequency(player.takeRecorded()), 5);
    }

    /**
     * Gives the first frame of a video.
     */
    private static void decodeFirst(byte[] media, FFmpegApi.AVFrame frame) throws IOException {
        FFmpegApi.AVFormatContext input = FFmpegLibs.openInput(getReader(media), "a.mp4", null, Map.of(),
                FFmpegLibs.deadline(60000));
        FFmpegApi.AVPacket packet = FFmpegApi.av_packet_alloc();
        FFmpegApi.AVCodecContext decoder = null;
        try {
            FFmpegApi.avformat_find_stream_info(input);
            int index = FFmpegVideo.findVideoStream(input);
            FFmpegApi.AVCodecParameters parameters = input.streams(index).codecpar();
            FFmpegApi.AVCodec codec = FFmpegApi.avcodec_find_decoder(parameters.codec_id());
            decoder = FFmpegApi.avcodec_alloc_context3(codec);
            FFmpegLibs.check(FFmpegApi.avcodec_parameters_to_context(decoder, parameters));
            FFmpegLibs.check(FFmpegApi.avcodec_open2(decoder, codec, new FFmpegApi.AVDictionary()));
            do {
                FFmpegLibs.check(FFmpegApi.av_read_frame(input, packet));
                if (packet.stream_index() == index) {
                    FFmpegApi.avcodec_send_packet(decoder, packet);
                }
                FFmpegApi.av_packet_unref(packet);
            } while (FFmpegApi.avcodec_receive_frame(decoder, frame) < 0);
        } finally {
            FFmpegApi.av_packet_free(packet);
            if (decoder != null) {
                FFmpegApi.avcodec_free_context(decoder);
            }
            FFmpegLibs.closeInput(input);
        }
    }

    /**
     * The proportions of the pixels change, but not the size of the frames, as when a
     * TV program starts.
     */
    @Test
    public void testAspectRatioChange() throws Exception {
        FFmpegApi.AVFrame picture = FFmpegApi.av_frame_alloc();
        FFmpegApi.AVFrame frame = FFmpegApi.av_frame_alloc();
        FFmpegApi.AVRational unknown = new FFmpegApi.AVRational(0, 1);
        try (PlayerVideoFilter filter = new PlayerVideoFilter("", new FFmpegApi.AVRational(1, 25), unknown, 1)) {
            decodeFirst(getResource("colors.mp4"), frame);
            int width = frame.width();
            PlayerVideoFilter.View view = new PlayerVideoFilter.View(4000, 4000, 0, false, false);
            for (int[] ratio : new int[][] { { 1, 1 }, { 2, 1 }, { 3, 1 }, { 1, 1 } }) {
                frame.sample_aspect_ratio(new FFmpegApi.AVRational(ratio[0], ratio[1]));
                assertTrue(filter.apply(frame, null, view, picture));
                assertEquals(width * ratio[0] / ratio[1], picture.width());
                FFmpegApi.av_frame_unref(picture);
            }
        } finally {
            FFmpegApi.av_frame_free(frame);
            FFmpegApi.av_frame_free(picture);
        }
    }

    /**
     * The audio left was already in the device when it was paused: after a long pause
     * it is not taken as broken because it did not move meanwhile.
     */
    @Test
    public void testDeviceAfterPause() throws Exception {
        long[] position = { 0 };
        PlayerAudioDevice device = new PlayerAudioDevice.SilentDevice(48000) {
            @Override
            public synchronized long getPosition() {
                return position[0];
            }
        };
        long stall = PlayerAudioOutput.stallNanos;
        try (PlayerAudioOutput output = new PlayerAudioOutput(device)) {
            PlayerAudioOutput.stallNanos = 200000000L;
            PlayerClock clock = new PlayerClock();
            output.write(new byte[4000], 0, 4000, 0, 1, 1, output.getGeneration());
            output.start();
            clock.setRunning(true);
            position[0] = 100;
            assertTrue(output.updateClock(clock));
            clock.setRunning(false);
            output.stop();
            Thread.sleep(300);
            clock.setRunning(true);
            output.start();
            assertTrue("taken as broken", output.updateClock(clock));
            // It is if it does not move from then on
            Thread.sleep(300);
            assertFalse(output.updateClock(clock));
        } finally {
            PlayerAudioOutput.stallNanos = stall;
        }
    }

    /**
     * The audio starts long after the video: what is shown before it is not skipped.
     */
    @Test
    public void testLateAudio() throws Exception {
        double step = playAndGetLongestStep(matroska(45, 40, 45), 1, 1.5);
        assertTrue("step of " + step, step < 0.5);
    }

    /**
     * There is no audio for long: the video goes on, and does not go back when the
     * audio comes. At the highest speed at which it is heard, what is read ahead has
     * the next audio soon after the first one ended.
     */
    @Test
    public void testLongGapInAudio() throws Exception {
        for (int next : new int[] { 47, 25 }) {
            double step = playAndGetLongestStep(matroska(next + 3, 0, 1, next, next + 3), PlayerAudio.MAX_SPEED, 10);
            assertTrue("step of " + step, step < 1);
            player.engine.close();
        }
    }

    /**
     * There is nothing at all for long, e.g. because of wrong timestamps: it is not
     * waited for.
     */
    @Test
    public void testGapInAudioAndVideo() throws Exception {
        player = new Player(matroska(1, 0, 1, 60, 62), "a.mkv", 0, true);
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        // The rest is told by the audio
        assertTrue(player.engine.clock.get() > 61);
        assertEquals(0.9, player.last().time(), 0.01);
    }

    /**
     * Short parts with sound and video, far apart, too fast for the time between them to
     * be waited for: all the frames are shown, not just until the sound goes on.
     */
    @Test
    public void testShortPartsFarApart() throws Exception {
        IntPredicate parts = i -> i % 400 < 12;
        player = new Player(createMatroska(1200, parts, 0, 1, 1, parts), "a.mkv", 0, false);
        player.awaitFrame(1);
        player.engine.setSpeed(PlayerAudio.MAX_SPEED);
        long begin = System.nanoTime();
        player.engine.play();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        double seconds = (System.nanoTime() - begin) * 1e-9;
        assertTrue("took " + seconds, seconds < 5);
        int[] counts = new int[3];
        for (Frame frame : player.frames) {
            counts[(int) (frame.time() / 40)]++;
        }
        for (int count : counts) {
            assertTrue("frames of each part: " + Arrays.toString(counts), count > 6);
        }
    }

    /**
     * Sound of more channels than the filters take, that starts after the video: the
     * video goes on without it, which is told, and the time never goes back.
     */
    @Test
    public void testTooManyChannels() throws Exception {
        player = new Player(createMatroska(40, i -> true, 0, 1, 65, i -> i >= 5), "a.mkv", 0, true);
        double last = 0;
        long end = System.nanoTime() + 15000000000L;
        while (player.engine.getStatus().state() != State.ENDED) {
            assertTrue("not ended: " + player.engine.getStatus(), System.nanoTime() < end);
            double time = player.engine.clock.get();
            assertTrue("time went back from " + last + " to " + time, time > last - 0.05);
            last = time;
            Thread.sleep(5);
        }
        assertEquals(3.9, player.last().time(), 0.001);
        assertEquals(-1, player.engine.getStatus().info().audioTrack());
        close();

        // Just the sound
        player = new Player(createMatroska(40, i -> false, 0, 1, 65, i -> true), "a.mkv", 0, true);
        player.await("failure", () -> player.engine.getStatus().failure() != null);
    }

    /**
     * A video whose sound has an unknown format is told from one that has none.
     */
    @Test
    public void testUnknownSound() throws Exception {
        String media = new String(getResource("colors_tones.mp4"), StandardCharsets.ISO_8859_1);
        // The box of the format, and the one in it that tells it too
        int format = media.indexOf("mp4a");
        int details = media.indexOf("esds", format);
        assertTrue(format > 0 && details > 0);
        media = media.substring(0, format) + "zzzz" + media.substring(format + 4, details) + "zzzz"
                + media.substring(details + 4);
        player = new Player(media.getBytes(StandardCharsets.ISO_8859_1), "a.mp4", 0, true);
        player.awaitFrame(5);
        Info info = player.engine.getStatus().info();
        assertEquals(1, info.audioTracks().size());
        assertEquals(-1, info.audioTrack());
        assertNull(player.engine.getStatus().failure());
        // Choosing it does not stop the video
        player.engine.setAudioTrack(0);
        int count = player.count();
        player.awaitFrame(count + 3);
        assertEquals(-1, player.engine.getStatus().info().audioTrack());
    }

    @Test
    public void testNoAudioDevice() throws Exception {
        byte[] media = getResource("colors_tones.mp4");
        player = new Player(media, "colors_tones.mp4", 3, false);
        // The thread that opens it needs the video to be found before
        player.engine.setAudioOpener(millis -> {
            throw new IOException("No audio device");
        });
        player.awaitFrame(1);
        player.engine.play();
        player.await("the end", () -> player.engine.getStatus().state() == State.ENDED);
        assertNull(player.engine.getStatus().failure());
        assertTrue("frames " + player.count(), player.count() > 4);
    }

    @Test
    public void testCloseWhileOpeningAndPlaying() throws Exception {
        byte[] media = getResource("colors_tones.mp4");
        for (int i = 0; i < 20; i++) {
            Player p = new Player(media, "colors_tones.mp4", i % 4, i % 2 == 0);
            Thread.sleep(i * 5);
            p.engine.seek(1, 1, true);
            p.engine.close();
            int count = p.count();
            Thread.sleep(5);
            assertEquals("frames after closing", count, p.count());
        }
    }

    @Test
    public void testManySeeksWhilePlaying() throws Exception {
        open("colors_tones.mp4", 0, true);
        for (int i = 1; i <= 200; i++) {
            player.engine.seek(i, i * 0.37 % 4, i % 3 != 0);
            if (i % 5 == 0) {
                player.engine.setSpeed(i % 10 == 0 ? 8 : 1);
            }
            if (i % 7 == 0) {
                player.engine.step(i % 2 == 0);
                player.engine.play();
            }
            Thread.sleep(i % 4);
        }
        player.engine.setSpeed(1);
        Frame frame = player.seek(201, 0.5, true);
        assertNotNull(frame);
        assertFalse(player.engine.getStatus().state() == State.ENDED);
        int count = player.count();
        player.awaitFrame(count + 3);
        assertTrue(player.last().time() >= 0.5 && player.last().time() < 2);
    }
}
