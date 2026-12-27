package iped.viewers.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.List;

import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.LookAndFeel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.plaf.nimbus.NimbusLookAndFeel;

import org.junit.After;
import org.junit.Test;

import iped.data.IItem;
import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.viewers.api.MediaPlayer;
import iped.viewers.api.MediaPlayer.AudioTrack;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;
import iped.viewers.localization.Messages;

/**
 * Tests what the panel of the media player asks to the player, with one that
 * just keeps it.
 */
public class MediaPlayerPanelTest {

    private static final class FakePlayer implements MediaPlayer {

        final Listener listener;
        final List<String> calls = new ArrayList<>();
        String view;
        double speed = 1;
        double volume = 1;
        boolean loop;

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
            this.speed = speed;
        }

        @Override
        public void setVolume(double volume) {
            this.volume = volume;
        }

        @Override
        public void setLoop(boolean loop) {
            this.loop = loop;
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

    private static final class FakeWindow implements MediaPlayerPanel.PlayerWindow {

        boolean open;
        final List<String> calls = new ArrayList<>();

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void play(IItem item, double from) {
            calls.add("play " + item.getName() + " " + from);
            open = true;
        }

        @Override
        public void close() {
            calls.add("close");
            open = false;
        }
    }

    /**
     * @return a file that must not be read by the panel.
     */
    private static IStreamSource source() {
        return new IStreamSource() {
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
    }

    private static final IStreamSource SOURCE = source();

    /**
     * @return an item of the case, of which just the name is read.
     */
    private static IItem item(String name) {
        return (IItem) Proxy.newProxyInstance(IItem.class.getClassLoader(), new Class<?>[] { IItem.class },
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getName":
                        case "toString":
                            return name;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new AssertionError("Not expected: " + method.getName());
                    }
                });
    }

    private static final Info VIDEO = new Info(100, 640, 480, 25, "mp4", "h264",
            List.of(new AudioTrack("eng", null, "aac", 2, 48000)), 0);

    private final List<MediaPlayerPanel> panels = new ArrayList<>();
    private final List<FakePlayer> players = new ArrayList<>();

    private static void edt(Runnable action) throws Exception {
        SwingUtilities.invokeAndWait(action);
    }

    private MediaPlayerPanel createPanel() throws Exception {
        return createPanel(true);
    }

    private MediaPlayerPanel createPanel(boolean withVideo) throws Exception {
        edt(() -> panels.add(new MediaPlayerPanel(listener -> {
            FakePlayer player = new FakePlayer(listener);
            players.add(player);
            return player;
        }, withVideo)));
        return panels.get(panels.size() - 1);
    }

    @After
    public void dispose() throws Exception {
        edt(() -> {
            panels.forEach(MediaPlayerPanel::dispose);
            // Shared by all the panels
            MediaPlayerPanel.setAutoPlay(false);
            MediaPlayerPanel.setSpeed(1);
            MediaPlayerPanel.setLoop(false);
            MediaPlayerPanel.setVolume(1);
            MediaPlayerPanel.setMuted(false);
            MediaPlayerPanel.setFilters(false, false);
        });
    }

    /**
     * Waits for the items to be played as when they are selected.
     */
    private static void waitAutoPlay() throws Exception {
        Thread.sleep(600);
        edt(() -> {
        });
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
            MediaPlayerPanel.setFilters(true, true);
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

    /**
     * The options are the same in all the players, e.g. in a viewer and in the
     * window.
     */
    @Test
    public void testSharedOptions() throws Exception {
        MediaPlayerPanel video = createPanel();
        MediaPlayerPanel audio = createPanel(false);
        List<String> told = new ArrayList<>();
        edt(() -> {
            video.setFilterListener((gray, blur) -> told.add(gray + " " + blur));
            video.setSource(SOURCE, "a.mp4", 0, null);
            video.play(0);
            audio.setSource(SOURCE, "b.mp3", 0, null);
            audio.play(0);
        });
        FakePlayer videoPlayer = players.get(0);
        FakePlayer audioPlayer = players.get(1);
        edt(() -> {
            MediaPlayerPanel.setSpeed(2);
            MediaPlayerPanel.setLoop(true);
            MediaPlayerPanel.setVolume(0.5);
        });
        for (FakePlayer player : players) {
            assertEquals(2, player.speed, 0);
            assertTrue(player.loop);
            assertEquals(0.5, player.volume, 0);
        }
        edt(() -> MediaPlayerPanel.setMuted(true));
        assertEquals(0, videoPlayer.volume, 0);
        assertEquals(0, audioPlayer.volume, 0);
        edt(() -> MediaPlayerPanel.setFilters(true, false));
        assertEquals("gray", videoPlayer.view);
        assertEquals(List.of("true false"), told);
        // Also in those created later
        MediaPlayerPanel other = createPanel();
        edt(() -> {
            other.setSource(SOURCE, "c.mp4", 0, null);
            other.play(0);
        });
        FakePlayer otherPlayer = players.get(2);
        assertEquals(2, otherPlayer.speed, 0);
        assertTrue(otherPlayer.loop);
        assertEquals(0, otherPlayer.volume, 0);
        assertEquals("open c.mp4 0.0 true gray", otherPlayer.takeCalls());
    }

    /**
     * Presses a key in the controls of a panel.
     */
    private static void press(Container container, KeyStroke key) {
        for (Component component : container.getComponents()) {
            if (component instanceof JComponent) {
                JComponent c = (JComponent) component;
                Object name = c.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
                Action action = name == null ? null : c.getActionMap().get(name);
                if (action != null) {
                    action.actionPerformed(new ActionEvent(c, ActionEvent.ACTION_PERFORMED, null));
                    return;
                }
            }
        }
        throw new AssertionError("No action for " + key);
    }

    /**
     * The speed is changed with the keyboard from the one told, although that of the
     * other players is one that audio can't have.
     */
    @Test
    public void testSpeedKeys() throws Exception {
        KeyStroke minus = KeyStroke.getKeyStroke(KeyEvent.VK_MINUS, 0);
        KeyStroke plus = KeyStroke.getKeyStroke(KeyEvent.VK_ADD, 0);
        // The "+" of many keyboards
        KeyStroke shiftEquals = KeyStroke.getKeyStroke(KeyEvent.VK_EQUALS, KeyEvent.SHIFT_DOWN_MASK);
        MediaPlayerPanel audio = createPanel(false);
        MediaPlayerPanel window = createPanel();
        edt(() -> {
            for (MediaPlayerPanel panel : panels) {
                panel.setSource(SOURCE, "b.mp3", 0, null);
                panel.play(0);
            }
        });
        Info info = new Info(100, 0, 0, 0, "mp3", null, VIDEO.audioTracks(), 0);
        players.forEach(player -> player.listener.opened(info));
        for (MediaPlayerPanel panel : List.of(audio, window)) {
            edt(() -> {
                // By a video
                MediaPlayerPanel.setSpeed(16);
                // Not faster than audio can be heard
                press(panel, plus);
                assertTrue(isShownInButton(panel, "4x"));
                press(panel, minus);
            });
            assertEquals(3, players.get(0).speed, 0);
            edt(() -> press(panel, shiftEquals));
            assertEquals(4, players.get(0).speed, 0);
        }
        // With video
        players.get(1).listener.opened(VIDEO);
        edt(() -> press(window, plus));
        assertEquals(8, players.get(1).speed, 0);
    }

    private static boolean isShownInButton(Container container, String text) {
        for (Component component : container.getComponents()) {
            if (component instanceof JButton && text.equals(((JButton) component).getText())
                    || component instanceof Container && isShownInButton((Container) component, text)) {
                return true;
            }
        }
        return false;
    }

    /**
     * While the window is open, the items selected are played in it, not in the
     * viewers.
     */
    @Test
    public void testAutoPlayWithWindow() throws Exception {
        FakeWindow fakeWindow = new FakeWindow();
        MediaPlayerPanel viewer = createPanel();
        MediaPlayerPanel inWindow = createPanel();
        edt(() -> {
            viewer.setWindow(fakeWindow, false);
            inWindow.setWindow(fakeWindow, true);
            MediaPlayerPanel.setAutoPlay(true);
            fakeWindow.open = true;
            viewer.setSource(SOURCE, "a.mp4", 0, null);
            viewer.showFirstFrame();
        });
        waitAutoPlay();
        // At most its first frame, paused
        assertFalse(viewer.isPlaying());
        assertTrue(players.isEmpty() || !players.get(0).takeCalls().contains("open a.mp4 0.0 true"));
        edt(() -> inWindow.setSource(SOURCE, "b.mp4", 0, null));
        waitAutoPlay();
        assertTrue(inWindow.isPlaying());
        // Without it, in the viewer
        edt(() -> {
            fakeWindow.open = false;
            viewer.setSource(SOURCE, "c.mp4", 0, null);
        });
        waitAutoPlay();
        assertTrue(viewer.isPlaying());
    }

    /**
     * The item of a viewer is played in the window from where it was, and the
     * window is closed from the menu of any of them.
     */
    @Test
    public void testPlayInWindow() throws Exception {
        FakeWindow fakeWindow = new FakeWindow();
        MediaPlayerPanel viewer = createPanel();
        edt(() -> {
            viewer.setWindow(fakeWindow, false);
            viewer.setSource(item("a.mp4"), "a.mp4", 0, null);
            viewer.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 12.5, false);
        edt(player::takeCalls);
        edt(() -> viewer.setPlayInWindow(true));
        assertEquals(List.of("play a.mp4 12.5"), fakeWindow.calls);
        assertEquals("stop", player.takeCalls());
        assertFalse(viewer.isPlaying());
        fakeWindow.calls.clear();
        edt(() -> viewer.setPlayInWindow(false));
        assertEquals(List.of("close"), fakeWindow.calls);
        assertFalse(fakeWindow.open);
    }

    /**
     * Asked to be played from its start before it is set, e.g. double-clicked while
     * it is loaded.
     */
    @Test
    public void testPlayFromStart() throws Exception {
        MediaPlayerPanel panel = createPanel();
        IStreamSource first = source();
        IStreamSource second = source();
        edt(() -> {
            panel.playFromStart(first);
            panel.setSource(first, "a.mp4", 0, null);
        });
        assertTrue(panel.isPlaying());
        FakePlayer player = players.get(0);
        assertEquals("open a.mp4 0.0 true ", player.takeCalls());
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 30, false);
        // Already set: from its start at once
        edt(() -> panel.playFromStart(first));
        assertEquals("seek 0.0 true, play", player.takeCalls());
        // Not if another one is set before it
        edt(() -> {
            panel.playFromStart(second);
            panel.setSource(SOURCE, "b.mp4", 0, null);
            panel.setSource(second, "c.mp4", 0, null);
        });
        assertFalse(panel.isPlaying());
    }

    private static boolean hasText(Container container, String text) {
        for (Component component : container.getComponents()) {
            if ((component instanceof JLabel && text.equals(((JLabel) component).getText()))
                    || (component instanceof Container && hasText((Container) component, text))) {
                return true;
            }
        }
        return false;
    }

    /**
     * An item without its content, as those of a report with only the thumbs: the
     * image given in its place must not be played.
     */
    @Test
    public void testItemWithoutContent() throws Exception {
        String message = Messages.getString("MediaPlayer.NoContent");
        MediaPlayerPanel panel = createPanel();
        IItem exported = item("a.mp4");
        IItem notExported = item("b.mp4");
        MediaPlayerPanel.setContentCheck(item -> item != notExported);
        try {
            edt(() -> {
                // Also if it was asked to be played before it is set
                panel.playFromStart(notExported);
                panel.setSource(notExported, "b.mp4", 12, null);
                panel.togglePlay();
                panel.play(3);
                panel.playFromStart(notExported);
                panel.showFirstFrame();
                assertFalse(panel.isPlaying());
                assertTrue(hasText(panel, message));
            });
            assertTrue(players.isEmpty());
            edt(() -> {
                panel.setSource(exported, "a.mp4", 12, null);
                assertFalse(hasText(panel, message));
                panel.togglePlay();
                assertTrue(panel.isPlaying());
            });
            assertEquals("open a.mp4 0.0 true ", players.get(0).takeCalls());
        } finally {
            MediaPlayerPanel.setContentCheck(item -> true);
        }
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

    /**
     * A video whose sound can't be played is told from one that has none.
     */
    @Test
    public void testSoundFailure() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        edt(() -> assertFalse(panel.isSoundFailed()));
        // The audio device failed
        player.listener.opened(new Info(100, 640, 480, 25, "mp4", "h264", VIDEO.audioTracks(), -1));
        edt(() -> {
            assertTrue(panel.isSoundFailed());
            assertTrue(isShown(panel, Messages.getString("MediaPlayer.NoSound")));
        });
        player.listener.opened(new Info(100, 640, 480, 25, "mp4", "h264", List.of(), -1));
        edt(() -> {
            assertFalse(panel.isSoundFailed());
            assertFalse(isShown(panel, Messages.getString("MediaPlayer.NoSound")));
        });
    }

    /**
     * In a narrow panel the message is cut, instead of leaving the last buttons out,
     * also with the look and feel of IPED.
     */
    @Test
    public void testSoundFailureInNarrowPanel() throws Exception {
        LookAndFeel old = UIManager.getLookAndFeel();
        try {
            edt(() -> {
                try {
                    UIManager.setLookAndFeel(new NimbusLookAndFeel());
                } catch (UnsupportedLookAndFeelException e) {
                    throw new AssertionError(e);
                }
            });
            MediaPlayerPanel panel = createPanel();
            edt(() -> {
                panel.setSource(SOURCE, "a.mp4", 0, null);
                panel.play(0);
            });
            players.get(0).listener.opened(new Info(100, 640, 480, 25, "mp4", "h264", VIDEO.audioTracks(), -1));
            edt(() -> {
                panel.setSize(1000, 300);
                layOut(panel);
                JToolBar bar = find(panel, JToolBar.class);
                JLabel label = find(bar, JLabel.class);
                int whole = label.getWidth();
                assertTrue("width " + whole, whole > 50);
                // Until there is space just for the buttons and a part of it
                int buttons = 0;
                for (Component component : bar.getComponents()) {
                    buttons += component.isVisible() && component != label ? component.getPreferredSize().width : 0;
                }
                panel.setSize(panel.getWidth() - bar.getWidth() + bar.getInsets().left + bar.getInsets().right + buttons
                        + whole / 2, 300);
                layOut(panel);
                assertEquals(whole / 2, label.getWidth());
                for (Component component : bar.getComponents()) {
                    if (component.isVisible()) {
                        assertTrue(component.getX() + " + " + component.getWidth() + " of " + bar.getWidth(),
                                component.getX() + component.getWidth() <= bar.getWidth());
                    }
                }
            });
        } finally {
            edt(() -> {
                try {
                    UIManager.setLookAndFeel(old);
                } catch (UnsupportedLookAndFeelException e) {
                    throw new AssertionError(e);
                }
            });
        }
    }

    private static void layOut(Container container) {
        container.doLayout();
        for (Component component : container.getComponents()) {
            if (component instanceof Container) {
                layOut((Container) component);
            }
        }
    }

    /**
     * @return the first component of a type in another one.
     */
    private static <T> T find(Container container, Class<T> type) {
        for (Component component : container.getComponents()) {
            T found = type.isInstance(component) ? type.cast(component)
                    : component instanceof Container ? find((Container) component, type) : null;
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * @return if there is a visible label with a text in a component.
     */
    private static boolean isShown(Container container, String text) {
        for (Component component : container.getComponents()) {
            if (component.isVisible() && (component instanceof JLabel && text.equals(((JLabel) component).getText())
                    || component instanceof Container && isShown((Container) component, text))) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return how much of the white line in the middle of the picture shown is still
     *         there, from 0 to 255.
     */
    private static int getContrast(MediaPlayerPanel panel) throws Exception {
        List<BufferedImage> copies = new ArrayList<>();
        edt(() -> assertTrue(panel.copyFrame(copies::add)));
        BufferedImage copy = copies.get(0);
        return (copy.getRGB(320, 240) & 0xff) - (copy.getRGB(310, 240) & 0xff);
    }

    private static BufferedImage createLine() {
        BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 480; y++) {
            image.setRGB(320, y, 0xffffff);
        }
        return image;
    }

    /**
     * No other frame comes after a failure: the last one gets the filters that are set
     * after it, or that were not in it yet.
     */
    @Test
    public void testFiltersAfterFailure() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.frame(createLine(), 0);
        player.listener.failed("error");
        assertEquals(255, getContrast(panel));
        edt(() -> MediaPlayerPanel.setFilters(false, true));
        assertTrue("not blurred", getContrast(panel) < 60);
        edt(() -> MediaPlayerPanel.setFilters(false, false));
        assertEquals(255, getContrast(panel));

        edt(() -> {
            MediaPlayerPanel.setFilters(false, true);
            panel.play(0);
        });
        // One made before the filter was known
        player.listener.frame(createLine(), 0);
        player.listener.failed("error");
        assertTrue("not blurred", getContrast(panel) < 60);
    }

    /**
     * The picture is asked with its original size, and another video is selected before
     * it comes: what is copied is of the first one.
     */
    @Test
    public void testCopyBeforeOtherSource() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.frame(new BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB), 0);
        player.listener.status(State.PAUSED, 0, false);
        List<BufferedImage> copies = new ArrayList<>();
        edt(() -> assertTrue(panel.copyFrame(copies::add)));
        assertEquals(0, copies.size());
        edt(() -> {
            panel.setSource(source(), "b.mp4", 0, null);
            panel.play(0);
        });
        player.listener.opened(VIDEO);
        assertNull(player.listener.frame(new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB), 0));
        edt(() -> {
        });
        assertEquals(1, copies.size());
        assertEquals(320, copies.get(0).getWidth());

        // The one shown is rotated: it has the original size, nothing is waited for
        player.listener.frame(new BufferedImage(480, 640, BufferedImage.TYPE_INT_RGB), 0);
        player.listener.status(State.PAUSED, 0, false);
        edt(() -> assertTrue(panel.copyFrame(copies::add)));
        assertEquals(2, copies.size());
        assertEquals(480, copies.get(1).getWidth());
    }
}
