package iped.viewers.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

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
        String view = "";

        FakePlayer(Listener listener) {
            this.listener = listener;
        }

        @Override
        public void prepare() {
            calls.add("prepare");
        }

        @Override
        public void open(IStreamSource source, String name, double time, boolean play, LongSupplier window) {
            calls.add("open " + name + " " + time + " " + play + " " + view
                    + (window == null ? " audio" : " window " + window.getAsLong()));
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
        public void step() {
            calls.add("step");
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
        public void setView(int rotation, boolean gray, boolean blur) {
            view = (gray ? "gray" : "") + (blur ? "blur" : "") + (rotation != 0 ? "rotation" + rotation : "");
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

    private static final Info VIDEO = new Info(100, 640, 480, 25, "lavf", "ffh264",
            List.of(new AudioTrack(0, "eng", null, "ffaac")), 0, true);

    private final List<MediaPlayerPanel> panels = new ArrayList<>();
    private final List<FakePlayer> players = new ArrayList<>();
    // Id of the window of the video of the panels, 0 if it is not shown
    private final AtomicLong window = new AtomicLong(7);

    private interface Action {
        void run();
    }

    private static void edt(Action action) throws Exception {
        SwingUtilities.invokeAndWait(action::run);
    }

    private MediaPlayerPanel createPanel() throws Exception {
        return createPanel(true);
    }

    private MediaPlayerPanel createPanel(boolean withVideo) throws Exception {
        edt(() -> panels.add(new MediaPlayerPanel(listener -> {
            FakePlayer player = new FakePlayer(listener);
            players.add(player);
            return player;
        }, withVideo, window::get)));
        return panels.get(panels.size() - 1);
    }

    @After
    public void dispose() throws Exception {
        edt(() -> panels.forEach(MediaPlayerPanel::dispose));
    }

    @Test
    public void testPlay() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setIdleComponent(new JPanel());
            panel.setSource(SOURCE, "a.mp4", 0, null);
        });
        // Nothing is read nor started until it is played
        assertTrue(players.isEmpty());
        assertFalse(panel.isPlaying());
        edt(panel::togglePlay);
        FakePlayer player = players.get(0);
        assertEquals("open a.mp4 0.0 true  window 7", player.takeCalls());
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
        // The image of the frames is shown when it ends
        edt(() -> assertFalse(panel.isVideoShown()));
        edt(() -> panel.play(20));
        assertEquals("seek 20.0 true, play", player.takeCalls());
        edt(() -> assertTrue(panel.isVideoShown()));
    }

    @Test
    public void testAudio() throws Exception {
        MediaPlayerPanel panel = createPanel(false);
        edt(() -> {
            panel.setSource(SOURCE, "a.mp3", 0, null);
            panel.togglePlay();
        });
        assertEquals("open a.mp3 0.0 true  audio", players.get(0).takeCalls());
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
        assertEquals("open b.mp4 0.0 true  window 7", player.takeCalls());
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
        assertEquals("open a.mp4 0.0 true grayblur window 7", players.get(0).takeCalls());
        assertEquals(List.of("true true"), told);
        // Kept for the next ones
        edt(() -> {
            panel.setSource(SOURCE, "b.mp4", 0, null);
            panel.play(0);
        });
        assertTrue(players.get(0).takeCalls().endsWith("open b.mp4 0.0 true grayblur window 7"));
    }

    /**
     * A rotation is of the file shown, not of the next ones.
     */
    @Test
    public void testRotationOfEachFile() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
            panel.rotate(1);
        });
        FakePlayer player = players.get(0);
        assertEquals("rotation1", player.view);
        edt(() -> {
            panel.setSource(SOURCE, "b.mp4", 0, null);
            panel.play(0);
        });
        assertTrue(player.takeCalls().endsWith("open b.mp4 0.0 true  window 7"));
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
        assertEquals("open a.mp4 20.0 true  window 7", player.takeCalls());
        // And without it
        edt(() -> {
            panel.setSource(SOURCE, "b.mp4", 0, null);
            player.takeCalls();
            panel.playFromPosition(0.25);
        });
        assertEquals("open b.mp4 0.0 true  window 7", player.takeCalls());
        player.listener.opened(VIDEO);
        edt(() -> {
            // Waits for what was told
        });
        assertEquals("seek 25.0 true", player.takeCalls());
    }

    /**
     * The window of the video is replaced when the viewer is moved: the player is
     * stopped and started again in the new one, where it was.
     */
    @Test
    public void testWindowReplaced() throws Exception {
        MediaPlayerPanel panel = createPanel();
        JPanel idle = new JPanel();
        edt(() -> {
            panel.setIdleComponent(idle);
            panel.setSource(SOURCE, "a.mp4", 0, null);
        });
        assertFalse(panel.isVideoShown());
        edt(() -> panel.play(0));
        edt(() -> assertTrue(panel.isVideoShown()));
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 12.5, false);
        edt(player::takeCalls);
        edt(() -> {
            window.set(0);
            panel.windowDestroyed();
        });
        assertEquals("stop", player.takeCalls());
        // Still shown as playing, as it will go on
        assertTrue(panel.isPlaying());
        edt(() -> {
            window.set(9);
            panel.windowCreated();
        });
        assertEquals("open a.mp4 12.5 true  window 9", player.takeCalls());
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 13, false);
        edt(panel::pause);
        player.takeCalls();
        // Paused, it stays paused
        edt(() -> {
            window.set(0);
            panel.windowDestroyed();
        });
        assertFalse(panel.isPlaying());
        edt(() -> {
            window.set(10);
            panel.windowCreated();
        });
        assertEquals("stop, open a.mp4 13.0 false  window 10", player.takeCalls());
    }

    /**
     * Played before its window exists: started when it is created.
     */
    @Test
    public void testPlayBeforeWindow() throws Exception {
        window.set(0);
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(3);
        });
        assertTrue(panel.isPlaying());
        assertTrue(players.isEmpty() || players.get(0).takeCalls().isEmpty());
        edt(() -> {
            window.set(5);
            panel.windowCreated();
        });
        assertEquals("open a.mp4 3.0 true  window 5", players.get(0).takeCalls());
        // Nothing to copy, as it is not on the screen
        edt(() -> assertNull(panel.copyFrame()));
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
        assertEquals("stop, open a.mp4 0.0 true  window 7", player.takeCalls());
    }

    @Test
    public void testAudioTrackDescription() {
        assertEquals("2 - Speech [por] (ffaac)",
                MediaPlayerPanel.getDescription(1, new AudioTrack(3, "por", "Speech", "ffaac")));
        assertEquals("1", MediaPlayerPanel.getDescription(0, new AudioTrack(0, "und", null, null)));
    }

    @Test
    public void testFormatTime() {
        assertEquals("01:02:03.450", MediaPlayerPanel.formatTime(3723.45, true));
        assertEquals("00:00:59", MediaPlayerPanel.formatTime(59.4, false));
    }
}
