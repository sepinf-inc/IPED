package iped.engine.task.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.utils.SeekableFileInputStream;
import iped.viewers.api.MediaPlayer;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;

/**
 * Tests the media player with its helper process, without sound. The files are
 * in memory: there is none for the process to open.
 */
public class PlayerClientTest {

    private static String oldDevice;

    private final AtomicInteger openStreams = new AtomicInteger();

    // A frame that the listener fails to take, as a bug of it
    private volatile boolean failInFrame;

    // What the player told, guarded by this
    private Info info;
    private State state;
    private final List<Told> told = new ArrayList<>();
    private double time = Double.NaN;
    private String failure;
    private BufferedImage image;
    private double frameTime = Double.NaN;
    private int frames;

    private PlayerClient client;

    @BeforeClass
    public static void setUp() {
        Assume.assumeTrue("FFmpeg libraries not available", FFmpegLibs.isAvailable());
        oldDevice = System.setProperty(PlayerAudioDevice.DEVICE_PROPERTY, PlayerAudioDevice.SILENT);
    }

    @AfterClass
    public static void tearDown() {
        if (oldDevice == null) {
            System.clearProperty(PlayerAudioDevice.DEVICE_PROPERTY);
        } else {
            System.setProperty(PlayerAudioDevice.DEVICE_PROPERTY, oldDevice);
        }
    }

    @Before
    public void createClient() {
        client = new PlayerClient(new MediaPlayer.Listener() {
            @Override
            public void opened(Info newInfo) {
                synchronized (PlayerClientTest.this) {
                    info = newInfo;
                }
            }

            @Override
            public BufferedImage frame(BufferedImage newImage, double newTime) {
                if (failInFrame) {
                    failInFrame = false;
                    throw new IllegalStateException("Listener failed");
                }
                synchronized (PlayerClientTest.this) {
                    BufferedImage old = image;
                    image = newImage;
                    frameTime = newTime;
                    frames++;
                    return old;
                }
            }

            @Override
            public void status(State newState, double newTime, boolean waiting) {
                synchronized (PlayerClientTest.this) {
                    state = newState;
                    time = newTime;
                    told.add(new Told(newState, newTime));
                }
            }

            @Override
            public void failed(String message) {
                synchronized (PlayerClientTest.this) {
                    failure = message;
                }
            }
        });
    }

    @After
    public void closeClient() throws InterruptedException {
        client.close();
        await("streams closed", () -> openStreams.get() == 0);
    }

    /**
     * A status that was told.
     */
    private record Told(State state, double time) {
        boolean isOf(State expected, double from) {
            return state == expected && time > from - 0.001 && time < from + 0.5;
        }
    }

    private synchronized int getToldCount() {
        return told.size();
    }

    /**
     * A file in memory, that fails if a temporary file is asked.
     */
    private class Source implements IStreamSource {

        private final byte[] bytes;

        Source(byte[] bytes) {
            this.bytes = bytes;
        }

        /**
         * Called before reading, as a slow or damaged evidence.
         */
        void beforeRead(long position, int length) throws IOException {
            // As a file
        }

        @Override
        public SeekableInputStream getSeekableInputStream() throws IOException {
            if (bytes == null) {
                throw new IOException("It can't be opened");
            }
            openStreams.incrementAndGet();
            return new SeekableFileInputStream(new SeekableInMemoryByteChannel(bytes)) {
                private boolean closed;

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    beforeRead(position(), len);
                    return super.read(b, off, len);
                }

                @Override
                public void close() throws IOException {
                    if (!closed) {
                        closed = true;
                        openStreams.decrementAndGet();
                    }
                    super.close();
                }
            };
        }

        @Override
        public SeekableByteChannel getSeekableByteChannel() {
            throw new AssertionError("Not expected");
        }

        @Override
        public File getTempFile() {
            throw new AssertionError("Temporary file not expected");
        }
    }

    private Source getSource(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/video/" + name)) {
            return new Source(in.readAllBytes());
        }
    }

    private void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 30000000000L;
        while (true) {
            synchronized (this) {
                if (condition.getAsBoolean()) {
                    return;
                }
                assertTrue("Timeout waiting for " + what + ": " + state + " " + time + " " + failure,
                        System.nanoTime() < deadline);
            }
            Thread.sleep(2);
        }
    }

    private synchronized int[] getColor() {
        int rgb = image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
        return new int[] { (rgb >> 16) & 0xff, (rgb >> 8) & 0xff, rgb & 0xff };
    }

    private synchronized void reset() {
        info = null;
        state = null;
        failure = null;
        image = null;
        frames = 0;
        time = Double.NaN;
        frameTime = Double.NaN;
    }

    @Test
    public void testPlay() throws Exception {
        client.prepare();
        client.setView(32, 32, 0, false, false);
        client.setSpeed(2);
        client.open(getSource("colors_tones.mp4"), "colors_tones.mp4", 0, true);
        await("the end", () -> state == State.ENDED);
        assertNull(failure);
        assertEquals(4, info.duration(), 0.05);
        assertEquals("aac", info.audioTracks().get(0).codec());
        assertTrue("frames " + frames, frames > 15);
        assertEquals(32, image.getWidth());
        assertEquals(24, image.getHeight());
        // White, the last color
        for (int c : getColor()) {
            assertTrue(c > 230);
        }
    }

    @Test
    public void testCommands() throws Exception {
        // Asked before it is opened
        client.open(getSource("colors_tones.mp4"), "colors_tones.mp4", 0, true);
        client.pause();
        client.seek(1.5, true);
        await("the first frame", () -> frames == 1);
        assertEquals(1.5, frameTime, 0.001);
        assertEquals(State.PAUSED, state);
        // Lime
        int[] color = getColor();
        assertTrue(color[0] < 25 && color[1] > 230 && color[2] < 25);

        client.step(true);
        await("a step", () -> Math.abs(frameTime - 1.6) < 0.001);
        client.step(false);
        await("a step back", () -> Math.abs(frameTime - 1.5) < 0.001);

        // As when the position is dragged: at least the last one is shown
        for (int i = 0; i <= 40; i++) {
            client.seek(i / 10.0, false);
        }
        await("the last position", () -> frameTime > 3.8);
        client.seek(2.5, true);
        await("the exact position", () -> Math.abs(frameTime - 2.5) < 0.001);

        client.setView(100, 100, 1, true, false);
        await("a rotated frame", () -> image.getWidth() == 48 && image.getHeight() == 64);
        color = getColor();
        assertEquals(color[0], color[2], 2);
        client.play();
        await("playing", () -> state == State.PLAYING && time > 2.7);
        client.pause();
        await("pausing", () -> state == State.PAUSED);
    }

    /**
     * After something is asked, what is told is never from before it.
     */
    @Test
    public void testStatusAfterCommands() throws Exception {
        client.open(getSource("colors_tones.mp4"), "colors_tones.mp4", 0, true);
        client.setLoop(true);
        await("playing", () -> state == State.PLAYING && time > 0.1);
        for (int i = 0; i < 60; i++) {
            double to = i % 2 == 0 ? 3 : 0.5;
            State expected = i % 4 < 2 ? State.PAUSED : State.PLAYING;
            int before = getToldCount();
            client.seek(to, true);
            if (expected == State.PAUSED) {
                client.pause();
            } else {
                client.play();
            }
            int after = getToldCount();
            // It may have been told before the count above, e.g. in a computer with few
            // processors, and while paused nothing else is told
            await("a status", () -> told.subList(before, told.size()).stream().anyMatch(t -> t.isOf(expected, to)));
            synchronized (this) {
                if (told.size() > after) {
                    Told first = told.get(after);
                    assertTrue(first + " after asking for " + expected + " at " + to, first.isOf(expected, to));
                }
            }
            Thread.sleep(i % 7 * 10);
        }
    }

    @Test
    public void testOtherFileInPlace() throws Exception {
        Source tones = getSource("colors_tones.mp4");
        for (int i = 0; i < 10; i++) {
            client.open(tones, "colors_tones.mp4", 0, true);
            Thread.sleep(20 * i);
        }
        client.stop();
        reset();
        // After stopping nothing else is told about the previous one
        Thread.sleep(200);
        assertNull(info);
        assertNull(state);
        assertEquals(0, frames);
        await("streams closed", () -> openStreams.get() == 0);

        client.open(getSource("colors.mp4"), "colors.mp4", 0, false);
        await("the first frame", () -> frames == 1);
        assertEquals(48, info.width());
        assertEquals(1, openStreams.get());
    }

    @Test
    public void testFailures() throws Exception {
        client.open(new Source("not a video".repeat(1000).getBytes()), "video.mp4", 0, true);
        await("a failure", () -> failure != null);
        assertNull(info);
        reset();

        client.open(new Source(new byte[0]), "empty.mp4", 0, true);
        await("a failure", () -> failure != null);
        reset();

        // A stream that can't be opened
        client.open(new Source(null), "broken.mp4", 0, true);
        await("a failure", () -> failure != null);
        reset();

        // Others are played after them
        client.open(getSource("colors_tones.mp4"), "colors_tones.mp4", 0, false);
        await("the first frame", () -> frames == 1);
        assertNull(failure);
    }

    /**
     * A file that can't be opened stays failed, without its process being killed as
     * if it did not answer.
     */
    @Test
    public void testFailureIsKept() throws Exception {
        int oldIdle = PlayerClient.idleOpenTimeout;
        PlayerClient.idleOpenTimeout = 300;
        try {
            client.open(new Source("not a video".repeat(1000).getBytes()), "video.mp4", 0, true);
            await("a failure", () -> failure != null);
            String first = failure;
            Process process = client.getProcess();
            Thread.sleep(1500);
            assertEquals(first, failure);
            assertTrue(process.isAlive());
        } finally {
            PlayerClient.idleOpenTimeout = oldIdle;
        }
    }

    /**
     * A slow evidence is waited for, without killing the process.
     */
    @Test
    public void testSlowSource() throws Exception {
        int oldIdle = PlayerClient.idleOpenTimeout;
        PlayerClient.idleOpenTimeout = 300;
        try {
            byte[] bytes = getSource("colors_tones.mp4").bytes;
            client.open(new Source(bytes) {
                @Override
                void beforeRead(long position, int length) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }, "colors_tones.mp4", 0, false);
            await("the first frame", () -> frames == 1);
            assertNull(failure);
        } finally {
            PlayerClient.idleOpenTimeout = oldIdle;
        }
    }

    /**
     * What comes after a part of the file that can't be read is played.
     */
    @Test
    public void testDamagedSource() throws Exception {
        AtomicInteger errors = new AtomicInteger();
        byte[] bytes = getSource("colors_tones.mp4").bytes;
        client.setSpeed(4);
        client.open(new Source(bytes) {
            @Override
            void beforeRead(long position, int length) throws IOException {
                if (position < bytes.length * 6 / 10 && position + length > bytes.length / 2) {
                    errors.incrementAndGet();
                    throw new IOException("Damaged");
                }
            }
        }, "colors_tones.mp4", 0, true);
        await("the end", () -> state == State.ENDED);
        assertTrue(errors.get() > 0);
        assertNull(failure);
        assertEquals(4, time, 0.15);
        assertEquals(4, info.duration(), 0.05);
        // White, the last color
        for (int c : getColor()) {
            assertTrue(c > 230);
        }
    }

    /**
     * A file that can't be read anymore, e.g. in a network share that is gone, is
     * told as it is, not played as zeros.
     */
    @Test
    public void testSourceGone() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        byte[] bytes = getSource("colors_tones.mp4").bytes;
        client.open(new Source(bytes) {
            @Override
            public SeekableInputStream getSeekableInputStream() throws IOException {
                if (opened.incrementAndGet() > 1) {
                    throw new IOException("Gone");
                }
                return super.getSeekableInputStream();
            }

            @Override
            void beforeRead(long position, int length) throws IOException {
                throw new IOException("Gone");
            }
        }, "colors_tones.mp4", 0, true);
        await("a failure", () -> failure != null);
        assertTrue(failure, failure.contains("can't be read anymore"));
        assertEquals(0, frames);
    }

    /**
     * An error of the listener does not stop the player.
     */
    @Test
    public void testListenerError() throws Exception {
        failInFrame = true;
        client.open(getSource("colors_tones.mp4"), "colors_tones.mp4", 0, true);
        await("the end", () -> state == State.ENDED);
        assertFalse(failInFrame);
        assertNull(failure);
        assertTrue("frames " + frames, frames > 10);
    }

    @Test
    public void testProcessEnded() throws Exception {
        client.open(getSource("colors_tones.mp4"), "colors_tones.mp4", 0, false);
        await("the first frame", () -> frames == 1);
        Process process = client.getProcess();
        assertNotNull(process);
        // As if a library crashed
        process.destroyForcibly();
        await("a failure", () -> failure != null);
        reset();
        // Another one is started
        client.open(getSource("colors_tones.mp4"), "colors_tones.mp4", 1, false);
        await("the first frame", () -> frames == 1);
        assertEquals(1, frameTime, 0.001);
        assertNull(failure);
        assertTrue(process != client.getProcess());
    }

    /**
     * The process is killed because of another file: the file is opened again with the
     * audio track chosen, and where it was asked to go.
     */
    @Test
    public void testChoicesAfterReopening() throws Exception {
        client.open(new Source(PlayerEngineTest.createMatroska(20, 0, 2, 0, 20)), "a.mkv", 0, true);
        await("opened", () -> info != null && time > 0.1);
        assertEquals(0, info.audioTrack());
        client.setAudioTrack(1);
        await("other track", () -> info.audioTrack() == 1);
        synchronized (this) {
            info = null;
            time = 0;
        }
        client.abandonProcess();
        client.seek(12, true);
        await("opened again", () -> info != null && time > 11.9);
        await("the track chosen", () -> info.audioTrack() == 1);
        assertNull(failure);
        synchronized (this) {
            assertTrue("time " + time, time < 16);
        }
    }
}
