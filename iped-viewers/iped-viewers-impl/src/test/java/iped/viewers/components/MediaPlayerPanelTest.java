package iped.viewers.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import org.junit.After;
import org.junit.Test;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.viewers.api.MediaPlayer;
import iped.viewers.api.MediaPlayer.AudioTrack;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;

/**
 * Tests what the panel of the media player asks to the player, with one that
 * just keeps it.
 */
public class MediaPlayerPanelTest {

    private static final class FakePlayer implements MediaPlayer {

        final Listener listener;
        final List<String> calls = new ArrayList<>();
        String view;

        FakePlayer(Listener listener) {
            this.listener = listener;
        }

        @Override
        public void prepare() {
            calls.add("prepare");
        }

        @Override
        public void open(IStreamSource source, String name, double time, boolean play) {
            calls.add("open " + name + " " + time + " " + play + " " + view);
        }

        @Override
        public void stop() {
            calls.add("stop");
        }

        @Override
        public void play() {
            calls.add("play");
        }

        @Override
        public void pause() {
            calls.add("pause");
        }

        @Override
        public void seek(double time, boolean exact) {
            calls.add("seek " + time + " " + exact);
        }

        @Override
        public void step(boolean forward) {
            calls.add("step " + forward);
        }

        @Override
        public void setSpeed(double speed) {
            // Not tested
        }

        @Override
        public void setVolume(double volume) {
            // Not tested
        }

        @Override
        public void setLoop(boolean loop) {
            // Not tested
        }

        @Override
        public void setAudioTrack(int track) {
            calls.add("track " + track);
        }

        @Override
        public void setView(int width, int height, int rotation, boolean gray, boolean blur) {
            view = (gray ? "gray" : "") + (blur ? "blur" : "");
        }

        @Override
        public void close() {
            calls.add("close");
        }

        String takeCalls() {
            String text = String.join(", ", calls);
            calls.clear();
            return text;
        }
    }

    /**
     * An item that must not be read by the panel.
     */
    private static final IStreamSource SOURCE = new IStreamSource() {
        @Override
        public SeekableInputStream getSeekableInputStream() {
            throw new AssertionError("Not expected");
        }

        @Override
        public SeekableByteChannel getSeekableByteChannel() {
            throw new AssertionError("Not expected");
        }

        @Override
        public File getTempFile() {
            throw new AssertionError("Not expected");
        }
    };

    private static final Info VIDEO = new Info(100, 640, 480, 25, "mp4", "h264",
            List.of(new AudioTrack("eng", null, "aac", 2, 48000)), 0);

    private final List<MediaPlayerPanel> panels = new ArrayList<>();
    private final List<FakePlayer> players = new ArrayList<>();

    private interface Action {
        void run();
    }

    private static void edt(Action action) throws Exception {
        SwingUtilities.invokeAndWait(action::run);
    }

    private MediaPlayerPanel createPanel() throws Exception {
        edt(() -> panels.add(new MediaPlayerPanel(listener -> {
            FakePlayer player = new FakePlayer(listener);
            players.add(player);
            return player;
        }, true)));
        return panels.get(panels.size() - 1);
    }

    @After
    public void dispose() throws Exception {
        edt(() -> panels.forEach(MediaPlayerPanel::dispose));
    }

    @Test
    public void testPlay() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> panel.setSource(SOURCE, "a.mp4", 0, null));
        // Nothing is read nor started until it is played
        assertTrue(players.isEmpty());
        assertFalse(panel.isPlaying());
        edt(panel::togglePlay);
        FakePlayer player = players.get(0);
        assertEquals("open a.mp4 0.0 true ", player.takeCalls());
        assertTrue(panel.isPlaying());
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 1.5, false);
        edt(() -> assertEquals(1.5, panel.getTime(), 0));
        edt(panel::togglePlay);
        assertEquals("pause", player.takeCalls());
        assertFalse(panel.isPlaying());
        edt(panel::togglePlay);
        assertEquals("play", player.takeCalls());
        player.listener.status(State.ENDED, 100, false);
        edt(() -> assertFalse(panel.isPlaying()));
        edt(() -> panel.play(20));
        assertEquals("seek 20.0 true, play", player.takeCalls());
    }

    /**
     * What the player told before something was asked is not shown after it.
     */
    @Test
    public void testOldStatus() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 1, false);
        edt(() -> {
            assertEquals(1, panel.getTime(), 0);
            player.listener.status(State.PLAYING, 2, false);
            panel.pause();
        });
        edt(() -> assertEquals(1, panel.getTime(), 0));
        assertFalse(panel.isPlaying());
        edt(() -> {
            player.listener.status(State.PAUSED, 2, false);
            panel.play(50);
        });
        edt(() -> assertEquals(1, panel.getTime(), 0));
        assertTrue(panel.isPlaying());
        player.listener.status(State.PLAYING, 50, false);
        edt(() -> assertEquals(50, panel.getTime(), 0));
    }

    @Test
    public void testOtherSource() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        edt(player::takeCalls);
        edt(() -> {
            // Told just before another one is selected, so still to be done
            player.listener.status(State.PLAYING, 50, false);
            player.listener.failed("error");
            panel.setSource(SOURCE, "b.mp4", 0, null);
        });
        assertTrue(player.takeCalls().startsWith("stop"));
        edt(() -> assertEquals(0, panel.getTime(), 0));
        assertFalse(panel.isPlaying());
        edt(panel::togglePlay);
        assertEquals("open b.mp4 0.0 true ", player.takeCalls());
        edt(() -> panel.setSource(null, null, 0, null));
        assertEquals("stop", player.takeCalls());
        edt(panel::togglePlay);
        assertEquals("", player.takeCalls());
    }

    /**
     * What must not be seen as it is must not be shown not even in the first frame.
     */
    @Test
    public void testFiltersBeforePlaying() throws Exception {
        MediaPlayerPanel panel = createPanel();
        List<String> told = new ArrayList<>();
        edt(() -> {
            panel.setFilterListener((gray, blur) -> told.add(gray + " " + blur));
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.setFilters(true, true);
            panel.play(0);
        });
        assertEquals("open a.mp4 0.0 true grayblur", players.get(0).takeCalls());
        assertEquals(List.of("true true"), told);
        // Kept for the next ones
        edt(() -> {
            panel.setSource(SOURCE, "b.mp4", 0, null);
            panel.play(0);
        });
        assertTrue(players.get(0).takeCalls().endsWith("open b.mp4 0.0 true grayblur"));
    }

    @Test
    public void testJustOnePlays() throws Exception {
        MediaPlayerPanel first = createPanel();
        MediaPlayerPanel second = createPanel();
        edt(() -> {
            first.setSource(SOURCE, "a.mp4", 0, null);
            first.play(0);
            second.setSource(SOURCE, "b.mp4", 0, null);
        });
        assertTrue(first.isPlaying());
        edt(() -> second.play(0));
        assertFalse(first.isPlaying());
        assertTrue(second.isPlaying());
        assertTrue(players.get(0).takeCalls().endsWith("pause"));
        edt(first::togglePlay);
        assertTrue(first.isPlaying());
        assertFalse(second.isPlaying());
    }

    @Test
    public void testPlayFromPosition() throws Exception {
        MediaPlayerPanel panel = createPanel();
        // With the duration known from the metadata
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 80, null);
            panel.playFromPosition(0.25);
        });
        FakePlayer player = players.get(0);
        assertEquals("open a.mp4 20.0 true ", player.takeCalls());
        // And without it
        edt(() -> {
            panel.setSource(SOURCE, "b.mp4", 0, null);
            player.takeCalls();
            panel.playFromPosition(0.25);
        });
        assertEquals("open b.mp4 0.0 true ", player.takeCalls());
        player.listener.opened(VIDEO);
        edt(() -> {
            // Waits for what was told
        });
        assertEquals("seek 25.0 true", player.takeCalls());
    }

    @Test
    public void testFrames() throws Exception {
        MediaPlayerPanel panel = createPanel();
        JPanel idle = new JPanel();
        edt(() -> {
            panel.setIdleComponent(idle);
            panel.setSource(SOURCE, "a.mp4", 0, null);
        });
        assertFalse(panel.isVideoShown());
        edt(() -> assertFalse(panel.copyFrame(image -> {
        })));
        edt(() -> panel.play(0));
        assertTrue(panel.isVideoShown());
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        BufferedImage first = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        BufferedImage second = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        second.setRGB(1, 1, 0xffffff);
        // The one not shown anymore is given back
        assertNull(player.listener.frame(first, 0));
        assertSame(first, player.listener.frame(second, 0.04));
        List<BufferedImage> copies = new ArrayList<>();
        edt(() -> assertTrue(panel.copyFrame(copies::add)));
        assertEquals(1, copies.size());
        assertEquals(0xffffffff, copies.get(0).getRGB(1, 1));
        edt(() -> panel.setSource(SOURCE, "b.mp4", 0, null));
        assertFalse(panel.isVideoShown());
        edt(() -> assertFalse(panel.copyFrame(copies::add)));
    }

    @Test
    public void testFailure() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.takeCalls();
        player.listener.failed("error");
        edt(() -> assertFalse(panel.isPlaying()));
        // Tried again
        edt(panel::togglePlay);
        assertEquals("stop, open a.mp4 0.0 true ", player.takeCalls());
    }
}
