package iped.viewers.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.MenuElement;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicHTML;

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
        String view = "";
        double speed = 1;
        double volume = 1;
        boolean loop;
        Consumer<MediaPlayer.Frame> copier;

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
        public void setView(int rotation, boolean gray, boolean blur) {
            view = (gray ? "gray" : "") + (blur ? "blur" : "") + (rotation != 0 ? "rotation" + rotation : "");
        }

        @Override
        public void setZoom(double zoom, double centerX, double centerY) {
            calls.add(String.format(Locale.ROOT, "zoom %.2f %.2f %.2f", zoom, centerX, centerY));
        }

        @Override
        public void copyFrame(Consumer<MediaPlayer.Frame> consumer) {
            calls.add("copy");
            copier = consumer;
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
        edt(() -> panels.add(new MediaPlayerPanel(this::createPlayer, withVideo, window::get)));
        return panels.get(panels.size() - 1);
    }

    private MediaPlayer createPlayer(MediaPlayer.Listener listener) {
        FakePlayer player = new FakePlayer(listener);
        players.add(player);
        return player;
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
        // Its last frame goes on being shown
        edt(() -> assertTrue(panel.isVideoShown()));
        edt(() -> panel.play(20));
        assertEquals("seek 20.0 true, play", player.takeCalls());
    }

    /**
     * The keys of the frames do nothing in a file without video, e.g. audio typed as
     * video: it goes on playing.
     */
    @Test
    public void testStepWithoutVideo() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.3gp", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(new Info(100, 0, 0, 0, "lavf", null, VIDEO.audioTracks(), 0, true));
        player.listener.status(State.PLAYING, 1.5, false);
        edt(player::takeCalls);
        edt(() -> {
            press(panel, KeyEvent.VK_COMMA);
            press(panel, KeyEvent.VK_PERIOD);
        });
        assertEquals("", player.takeCalls());
        assertTrue(panel.isPlaying());
    }

    /**
     * @return the first component of a type that has something, or null.
     */
    private static <T extends Component> T find(Container parent, Class<T> type, Predicate<T> filter) {
        for (Component c : parent.getComponents()) {
            if (type.isInstance(c) && filter.test(type.cast(c))) {
                return type.cast(c);
            }
            T inside = c instanceof Container container ? find(container, type, filter) : null;
            if (inside != null) {
                return inside;
            }
        }
        return null;
    }

    private static JButton button(MediaPlayerPanel panel, String tooltipKey) {
        return find(panel, JButton.class,
                b -> b.getToolTipText() != null && b.getToolTipText().startsWith(Messages.getString(tooltipKey)));
    }

    /**
     * @return if a text can be seen in the controls.
     */
    private static boolean isShown(MediaPlayerPanel panel, String text) {
        return find(panel, JLabel.class, label -> label.isVisible() && text.equals(label.getText())) != null;
    }

    /**
     * @return if the interface paints where the video is, over what the player
     * draws.
     */
    private static boolean isPainted(Component canvas) {
        BufferedImage image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        Graphics g = image.getGraphics();
        g.setColor(Color.MAGENTA);
        g.fillRect(0, 0, 8, 8);
        canvas.setSize(8, 8);
        canvas.paint(g);
        g.dispose();
        return image.getRGB(1, 1) != Color.MAGENTA.getRGB();
    }

    /**
     * After the end of a video its last frame can still be seen, and it is played
     * again from the start.
     */
    @Test
    public void testEnd() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setIdleComponent(new JPanel());
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        VideoCanvas canvas = find(panel, VideoCanvas.class, c -> true);
        edt(() -> assertTrue(isPainted(canvas)));
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 99, false);
        edt(() -> assertFalse(isPainted(canvas)));
        player.listener.status(State.ENDED, 100, false);
        edt(() -> {
            assertTrue(panel.isVideoShown());
            assertFalse(isPainted(canvas));
            assertTrue(isShown(panel, MediaPlayerPanel.formatTime(100, true)));
            player.takeCalls();
            panel.togglePlay();
            assertEquals("play", player.takeCalls());
            // Before the player tells it
            assertTrue(isShown(panel, MediaPlayerPanel.formatTime(0, true)));
        });
    }

    /**
     * That parts of a file can't be read is told for as long as it is open: when
     * they are read, after them, after the end, and if the video goes to another
     * window.
     */
    @Test
    public void testUnreadable() throws Exception {
        MediaPlayerPanel panel = createPanel();
        String some = "Parts of this file could not be read (8 KB): Data error";
        String more = "Parts of this file could not be read (72 KB): Data error";
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 1.5, false);
        // Nor an empty line
        Predicate<JLabel> warning = label -> label.getIcon() == MediaIcon.WARNING && label.isVisible();
        edt(() -> assertNull(find(panel, JLabel.class, warning)));
        player.listener.unreadable(some);
        edt(() -> assertEquals(some, find(panel, JLabel.class, warning).getText()));
        player.listener.unreadable(more);
        player.listener.status(State.ENDED, 100, false);
        edt(() -> {
            assertFalse(isShown(panel, some));
            assertTrue(isShown(panel, more));
            window.set(0);
            panel.windowDestroyed();
            assertTrue(isShown(panel, more));
            window.set(9);
            panel.windowCreated();
            assertTrue(isShown(panel, more));
        });
        // They could be read after all
        player.listener.unreadable(null);
        edt(() -> assertNull(find(panel, JLabel.class, warning)));
        player.listener.unreadable(some);
        edt(() -> {
            assertTrue(isShown(panel, some));
            // Stopped, it is still the item open. Then it is read again from the start
            button(panel, "MediaPlayer.Stop").doClick(0);
            assertTrue(isShown(panel, some));
            panel.play(0);
            assertFalse(isShown(panel, some));
        });
        player.listener.unreadable(some);
        edt(() -> {
            assertTrue(isShown(panel, some));
            panel.setSource(source(), "b.mp4", 0, null);
            assertFalse(isShown(panel, some));
        });
    }

    /**
     * A picture that must not be seen is covered at once, also while the interface
     * is busy. Without a window of the player that can be hidden, all of it is.
     */
    @Test
    public void testPictureHidden() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        VideoCanvas canvas = find(panel, VideoCanvas.class, c -> true);
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 1, false);
        edt(() -> assertFalse(isPainted(canvas)));
        edt(() -> {
            CompletableFuture.runAsync(() -> player.listener.hidePicture(true)).join();
            assertTrue(isPainted(canvas));
        });
        edt(() -> {
            assertFalse(canvas.isVisible());
            // Shown again with its panel
            canvas.setVisible(true);
            assertFalse(canvas.isVisible());
        });
        player.listener.status(State.PLAYING, 1.1, false);
        edt(() -> assertTrue(isPainted(canvas)));
        player.listener.hidePicture(false);
        edt(() -> {
            assertFalse(isPainted(canvas));
            assertTrue(canvas.isVisible());
        });
    }

    /**
     * If no picture of a video can be decoded, it is told while its sound is played.
     */
    @Test
    public void testVideoLost() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        VideoCanvas canvas = find(panel, VideoCanvas.class, c -> true);
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        edt(() -> assertNull(canvas.getMessage()));
        player.listener.opened(new Info(100, 640, 480, 25, "lavf", null, VIDEO.audioTracks(), 0, true));
        player.listener.status(State.PLAYING, 1.5, false);
        edt(() -> assertEquals(Messages.getString("MediaPlayer.NoPictures"), canvas.getMessage()));
        // Also after it had to wait
        player.listener.status(State.PLAYING, 1.5, true);
        waitMessage();
        edt(() -> assertEquals(Messages.getString("MediaPlayer.Loading"), canvas.getMessage()));
        player.listener.status(State.PLAYING, 1.6, false);
        edt(() -> assertEquals(Messages.getString("MediaPlayer.NoPictures"), canvas.getMessage()));
        // Audio typed as video has no pictures to be lost
        player.listener.opened(new Info(100, 0, 0, 0, "lavf", null, VIDEO.audioTracks(), 0, true));
        edt(() -> {
            panel.setSource(SOURCE, "b.3gp", 0, null);
            panel.play(0);
        });
        player.listener.opened(new Info(100, 0, 0, 0, "lavf", null, VIDEO.audioTracks(), 0, true));
        edt(() -> assertNull(canvas.getMessage()));
    }

    /**
     * After the end of a file without video, the image of the frames is shown
     * again.
     */
    @Test
    public void testEndWithoutVideo() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setIdleComponent(new JPanel());
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(new Info(100, 0, 0, 0, "lavf", null, VIDEO.audioTracks(), 0, true));
        player.listener.status(State.PLAYING, 1.5, false);
        edt(() -> assertTrue(panel.isVideoShown()));
        player.listener.status(State.ENDED, 100, false);
        edt(() -> assertFalse(panel.isVideoShown()));
    }

    /**
     * Uses a key as when a component of the panel has the focus.
     */
    private static void press(MediaPlayerPanel panel, int key) {
        press(panel, key, 0);
    }

    private static void press(MediaPlayerPanel panel, int key, int modifiers) {
        JComponent content = (JComponent) panel.getComponent(0);
        Object action = content.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .get(KeyStroke.getKeyStroke(key, modifiers));
        content.getActionMap().get(action).actionPerformed(null);
    }

    @Test
    public void testStep() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setIdleComponent(new JPanel());
            panel.setSource(SOURCE, "a.mp4", 0, null);
            // Nothing is opened just to show its next frame
            press(panel, KeyEvent.VK_PERIOD);
            press(panel, KeyEvent.VK_COMMA);
        });
        assertTrue(players.isEmpty());
        edt(() -> panel.play(0));
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 1.5, false);
        edt(player::takeCalls);
        edt(() -> press(panel, KeyEvent.VK_COMMA));
        assertEquals("step false", player.takeCalls());
        assertFalse(panel.isPlaying());
        edt(() -> press(panel, KeyEvent.VK_PERIOD));
        assertEquals("step true", player.takeCalls());
        JButton previous = button(panel, "MediaPlayer.PreviousFrame");
        JButton next = button(panel, "MediaPlayer.NextFrame");
        edt(() -> previous.doClick(0));
        assertEquals("step false", player.takeCalls());
        edt(() -> next.doClick(0));
        assertEquals("step true", player.takeCalls());
        // After the end there is no next frame, but the last ones can be seen
        player.listener.status(State.ENDED, 100, false);
        edt(() -> {
            assertTrue(previous.isEnabled());
            assertFalse(next.isEnabled());
        });
        edt(() -> press(panel, KeyEvent.VK_PERIOD));
        assertEquals("", player.takeCalls());
        edt(() -> press(panel, KeyEvent.VK_COMMA));
        assertEquals("step false", player.takeCalls());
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
            MediaPlayerPanel.setFilters(true, true);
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

    /**
     * @return the component where the video is.
     */
    private static VideoCanvas getCanvas(Container container) {
        for (Component child : container.getComponents()) {
            VideoCanvas found = child instanceof VideoCanvas ? (VideoCanvas) child
                    : child instanceof Container ? getCanvas((Container) child) : null;
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static void wheel(VideoCanvas canvas, int notches, int x, int y) {
        canvas.dispatchEvent(new MouseWheelEvent(canvas, MouseEvent.MOUSE_WHEEL, 0, 0, x, y, x, y, 0, false,
                MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, notches, notches));
    }

    private static void mouse(VideoCanvas canvas, int id, int button, int x, int y) {
        int modifiers = button == MouseEvent.BUTTON1 ? InputEvent.BUTTON1_DOWN_MASK : InputEvent.BUTTON3_DOWN_MASK;
        canvas.dispatchEvent(new MouseEvent(canvas, id, 0, modifiers, x, y, 1, false,
                id == MouseEvent.MOUSE_DRAGGED ? MouseEvent.NOBUTTON : button));
    }

    /**
     * Enlarged with the mouse wheel and dragged, until another file is set.
     */
    @Test
    public void testZoom() throws Exception {
        MediaPlayerPanel panel = createPanel();
        VideoCanvas canvas = getCanvas(panel);
        edt(() -> {
            canvas.setSize(640, 480);
            canvas.dispatchEvent(new ComponentEvent(canvas, ComponentEvent.COMPONENT_RESIZED));
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.takeCalls();
        // There is no video yet
        edt(() -> wheel(canvas, -1, 320, 240));
        assertEquals("", player.takeCalls());
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 1, false);
        edt(() -> {
        });
        edt(() -> {
            // All of it is seen: nothing to move
            mouse(canvas, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1, 0, 0);
            mouse(canvas, MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON1, 50, 50);
            mouse(canvas, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1, 50, 50);
            wheel(canvas, 2, 320, 240);
        });
        assertEquals("", player.takeCalls());
        edt(() -> wheel(canvas, -4, 320, 240));
        assertEquals("zoom 2.07 0.50 0.50", player.takeCalls());
        edt(() -> {
            mouse(canvas, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1, 300, 200);
            mouse(canvas, MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON1, 433, 200);
            mouse(canvas, MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON1, 433, 101);
            mouse(canvas, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1, 433, 101);
        });
        assertEquals("zoom 2.07 0.40 0.50, zoom 2.07 0.40 0.60", player.takeCalls());
        // The menu button does not
        edt(() -> {
            mouse(canvas, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON3, 300, 200);
            mouse(canvas, MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON3, 400, 300);
        });
        assertEquals("", player.takeCalls());
        // Kept when the window of the video is replaced
        edt(() -> {
            window.set(0);
            panel.windowDestroyed();
            window.set(9);
            panel.windowCreated();
        });
        assertEquals("stop, open a.mp4 1.0 true  window 9, zoom 2.07 0.40 0.60", player.takeCalls());
        edt(() -> {
            panel.setSource(SOURCE, "b.mp4", 0, null);
            panel.play(0);
        });
        assertEquals("stop, open b.mp4 0.0 true  window 9", player.takeCalls());
        assertEquals(1, canvas.getZoom().getZoom(), 0);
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

    /**
     * What Ctrl+K pauses, and goes on with after it.
     */
    @Test
    public void testLastPlayed() throws Exception {
        MediaPlayerPanel viewer = createPanel();
        MediaPlayerPanel inWindow = createPanel();
        edt(() -> {
            viewer.setSource(SOURCE, "a.mp4", 0, null);
            inWindow.setSource(SOURCE, "b.mp4", 0, null);
        });
        assertFalse(viewer.isLastPlayed());
        edt(() -> viewer.play(0));
        edt(viewer::pause);
        assertTrue(viewer.isLastPlayed());
        assertFalse(inWindow.isLastPlayed());
        edt(() -> inWindow.play(0));
        assertFalse(viewer.isLastPlayed());
        assertTrue(inWindow.isLastPlayed());
        edt(viewer::togglePlay);
        assertTrue(viewer.isLastPlayed());
        // Not another item shown in its place, nor one that failed
        edt(() -> viewer.setSource(SOURCE, "c.mp4", 0, null));
        assertFalse(viewer.isLastPlayed());
        edt(() -> viewer.play(0));
        assertTrue(viewer.isLastPlayed());
        players.get(0).listener.failed("error");
        edt(() -> assertFalse(viewer.isLastPlayed()));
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
        // After the end, the last frame
        player.listener.opened(VIDEO);
        player.listener.status(State.ENDED, 100, false);
        edt(() -> {
            window.set(0);
            panel.windowDestroyed();
            window.set(11);
            panel.windowCreated();
        });
        assertEquals("stop, open a.mp4 99.98 false  window 11", player.takeCalls());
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
        edt(() -> assertFalse(panel.copyFrame(image -> fail())));
    }

    private static BufferedImage createImage(int width, int height, Color color) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        return image;
    }

    /**
     * On a screen scaled to 125% the window of a component of 641x361 has 801x451
     * pixels, and what is captured of its place 802x452.
     */
    @Test
    public void testCut() {
        Rectangle place = new Rectangle(101, 57, 641, 361);
        place.grow(2, 2);
        BufferedImage image = new BufferedImage((int) Math.ceil(645 * 1.25), (int) Math.ceil(365 * 1.25),
                BufferedImage.TYPE_INT_RGB);
        // The screen from 123, 68
        image.setRGB(3, 3, 0xFF0000);
        image.setRGB(803, 453, 0x00FF00);
        BufferedImage cut = MediaPlayerPanel.cut(image, place, AffineTransform.getScaleInstance(1.25, 1.25),
                new Rectangle(126, 71, 801, 451));
        assertEquals(801, cut.getWidth());
        assertEquals(451, cut.getHeight());
        assertEquals(0xFFFF0000, cut.getRGB(0, 0));
        assertEquals(0xFF00FF00, cut.getRGB(800, 450));
        // Just what was captured of it
        cut = MediaPlayerPanel.cut(image, place, AffineTransform.getScaleInstance(1.25, 1.25),
                new Rectangle(120, 60, 2000, 1000));
        assertEquals(image.getWidth(), cut.getWidth());
        assertEquals(image.getHeight(), cut.getHeight());
    }

    /**
     * @return a frame that is seen where the screen has the same color.
     */
    private static MediaPlayer.Frame copy(BufferedImage image) {
        return new MediaPlayer.Frame() {
            @Override
            public BufferedImage getImage() {
                return image;
            }

            @Override
            public boolean isSeen(BufferedImage screen, double zoom, double centerX, double centerY) {
                assertEquals("1.0 0.5 0.5", zoom + " " + centerX + " " + centerY);
                return screen.getRGB(1, 1) == image.getRGB(1, 1);
            }
        };
    }

    /**
     * What is on the screen is given at once and, if it is paused, the frame with
     * all its pixels after it.
     */
    @Test
    public void testCopyFrame() throws Exception {
        BufferedImage screen = createImage(320, 240, Color.GRAY);
        BufferedImage frame = createImage(640, 480, Color.GRAY);
        BufferedImage other = createImage(640, 480, Color.WHITE);
        AtomicReference<BufferedImage> shown = new AtomicReference<>(screen);
        List<BufferedImage> copied = new ArrayList<>();
        MediaPlayerPanel[] created = new MediaPlayerPanel[1];
        edt(() -> {
            created[0] = new MediaPlayerPanel(this::createPlayer, true, window::get) {
                private static final long serialVersionUID = 1L;

                @Override
                BufferedImage captureVideo() {
                    return shown.get();
                }
            };
            panels.add(created[0]);
        });
        MediaPlayerPanel panel = created[0];
        VideoCanvas canvas = getCanvas(panel);
        edt(() -> {
            canvas.setSize(320, 240);
            canvas.dispatchEvent(new ComponentEvent(canvas, ComponentEvent.COMPONENT_RESIZED));
            assertFalse(panel.copyFrame(copied::add));
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 1, false);
        edt(player::takeCalls);
        edt(() -> assertTrue(panel.copyFrame(copied::add)));
        assertEquals("", player.takeCalls());
        assertEquals(List.of(screen), copied);
        player.listener.status(State.PAUSED, 2, false);
        edt(() -> assertTrue(panel.copyFrame(copied::add)));
        assertEquals("copy", player.takeCalls());
        assertEquals(List.of(screen, screen), copied);
        player.copier.accept(copy(frame));
        edt(() -> assertEquals(List.of(screen, screen, frame), copied));
        // The player can't give it
        edt(() -> assertTrue(panel.copyFrame(copied::add)));
        player.copier.accept(null);
        edt(() -> assertEquals(List.of(screen, screen, frame, screen), copied));
        // Another frame than the one seen, as the times of some files are wrong
        edt(() -> assertTrue(panel.copyFrame(copied::add)));
        player.copier.accept(copy(other));
        edt(() -> assertEquals(5, copied.size()));
        // It was still searched when it was copied
        edt(() -> {
            assertTrue(panel.copyFrame(copied::add));
            shown.set(createImage(320, 240, Color.WHITE));
        });
        player.copier.accept(copy(other));
        edt(() -> assertEquals(List.of(screen, other), copied.subList(5, copied.size())));
        shown.set(screen);
        copied.clear();
        // Blurred: just what is seen
        player.takeCalls();
        edt(() -> {
            MediaPlayerPanel.setFilters(false, true);
            assertTrue(panel.copyFrame(copied::add));
            MediaPlayerPanel.setFilters(false, false);
        });
        assertEquals("", player.takeCalls());
        assertEquals(List.of(screen), copied);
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
            assertEquals("open a.mp4 0.0 true  window 7", players.get(0).takeCalls());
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
        assertEquals("stop, open a.mp4 0.0 true  window 7", player.takeCalls());
    }

    /**
     * What the file wrote in an error must not load images from the network.
     */
    @Test
    public void testErrorIsNotShownAsPage() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        players.get(0).listener.failed("<HTML><img src=\"http://localhost/a.png\">error");
        edt(() -> {
            String tip = getToolTips(panel).stream().filter(t -> t.contains("a.png")).findFirst().orElseThrow();
            assertFalse(tip, BasicHTML.isHTMLString(tip));
        });
        assertEquals("error", MediaPlayerPanel.getPlainText("error"));
        assertNull(MediaPlayerPanel.getPlainText(null));
    }

    private static List<String> getToolTips(Container container) {
        List<String> tips = new ArrayList<>();
        for (Component c : container.getComponents()) {
            if (c instanceof JComponent && ((JComponent) c).getToolTipText() != null) {
                tips.add(((JComponent) c).getToolTipText());
            }
            if (c instanceof Container) {
                tips.addAll(getToolTips((Container) c));
            }
        }
        return tips;
    }

    /**
     * That the evidence is slow to read is told also over a video, where nothing can
     * be shown but the video itself.
     */
    @Test
    public void testWaiting() throws Exception {
        String loading = Messages.getString("MediaPlayer.Loading");
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
        });
        FakePlayer player = players.get(0);
        // While it starts, in the place of the video
        waitMessage();
        edt(() -> assertEquals("00:00:00.000", panel.getTimeText()));
        player.listener.opened(VIDEO);
        player.listener.status(State.PLAYING, 5, false);
        edt(() -> assertEquals("00:00:05.000", panel.getTimeText()));
        player.listener.status(State.PLAYING, 5, true);
        // Not at once
        edt(() -> assertEquals("00:00:05.000", panel.getTimeText()));
        waitMessage();
        edt(() -> assertEquals(loading, panel.getTimeText()));
        player.listener.status(State.PLAYING, 5.5, false);
        edt(() -> assertEquals("00:00:05.500", panel.getTimeText()));
    }

    /**
     * A file whose audio can't be played is not shown as one without audio.
     */
    @Test
    public void testAudioLost() throws Exception {
        MediaPlayerPanel panel = createPanel();
        edt(() -> {
            panel.setSource(SOURCE, "a.mp4", 0, null);
            panel.play(0);
            assertFalse(panel.isAudioLost());
        });
        FakePlayer player = players.get(0);
        player.listener.opened(new Info(100, 640, 480, 25, "lavf", "ffh264", VIDEO.audioTracks(), -1, true));
        JButton mute = button(panel, "MediaPlayer.Mute");
        edt(() -> {
            assertTrue(panel.isAudioLost());
            assertTrue(isShown(panel, Messages.getString("MediaPlayer.NoAudio")));
            assertFalse(mute.isEnabled());
        });
        // Another track could be played
        player.listener.opened(VIDEO);
        edt(() -> {
            assertFalse(panel.isAudioLost());
            assertFalse(isShown(panel, Messages.getString("MediaPlayer.NoAudio")));
            assertTrue(mute.isEnabled());
        });
        player.listener.opened(new Info(100, 640, 480, 25, "lavf", "ffh264", List.of(), -1, true));
        edt(() -> assertFalse(panel.isAudioLost()));
    }

    private static void waitMessage() throws Exception {
        Thread.sleep(1000);
        edt(() -> {
        });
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
        assertEquals("open c.mp4 0.0 true gray window 7", otherPlayer.takeCalls());
    }

    private static String getSpeeds(MediaPlayerPanel panel) {
        List<String> speeds = new ArrayList<>();
        for (MenuElement element : panel.createSpeedMenu().getSubElements()) {
            JMenuItem item = (JMenuItem) element;
            speeds.add(item.getText() + (item.getIcon() == MediaIcon.MUTED ? " muted" : ""));
        }
        return speeds.toString();
    }

    /**
     * Audio alone is not played faster than it can be heard, also if a video was.
     */
    @Test
    public void testSpeeds() throws Exception {
        MediaPlayerPanel video = createPanel();
        MediaPlayerPanel audio = createPanel(false);
        edt(() -> {
            video.setSource(SOURCE, "a.mp4", 0, null);
            audio.setSource(SOURCE, "b.mp3", 0, null);
            for (int i = 0; i < 20; i++) {
                press(audio, KeyEvent.VK_PLUS);
            }
            assertEquals(MediaPlayer.MAX_AUDIO_SPEED, video.getShownSpeed(), 0);
            for (int i = 0; i < 20; i++) {
                press(video, KeyEvent.VK_PLUS);
            }
            assertEquals(MediaPlayer.MAX_SPEED, video.getShownSpeed(), 0);
            assertEquals(MediaPlayer.MAX_AUDIO_SPEED, audio.getShownSpeed(), 0);
            // From the speed that it has
            press(audio, KeyEvent.VK_MINUS);
            assertEquals(3, audio.getShownSpeed(), 0);
            assertEquals(3, video.getShownSpeed(), 0);
            // The "+" of many keyboards
            press(audio, KeyEvent.VK_EQUALS, KeyEvent.SHIFT_DOWN_MASK);
            assertEquals(4, audio.getShownSpeed(), 0);
        });
        edt(() -> {
            // Those without audio are marked, and those that audio can't have are not there
            String heard = "0.25x, 0.5x, 0.75x, 1x, 1.25x, 1.5x, 1.75x, 2x, 3x, 4x";
            assertEquals("[" + heard + ", 8x muted, 16x muted]", getSpeeds(video));
            assertEquals("[" + heard + "]", getSpeeds(audio));
        });
        // A file of audio in the player of videos, and in its window without the video
        edt(() -> {
            MediaPlayerPanel.setSpeed(8);
            video.play(0);
        });
        players.get(0).listener.opened(new Info(100, 0, 0, 0, "lavf", null, List.of(), -1, true));
        edt(() -> {
            assertEquals(MediaPlayer.MAX_AUDIO_SPEED, video.getShownSpeed(), 0);
            video.setSource(SOURCE, "c.mp4", 0, null);
            assertEquals(8, video.getShownSpeed(), 0);
            video.setVideoVisible(false);
            assertEquals(MediaPlayer.MAX_AUDIO_SPEED, video.getShownSpeed(), 0);
        });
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
        assertEquals("open a.mp4 0.0 true  window 7", player.takeCalls());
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
        // But the viewer may be emptied before
        edt(() -> {
            panel.playFromStart(first);
            panel.setSource(null, null, 0, null);
            panel.setSource(first, "a.mp4", 0, null);
        });
        assertTrue(panel.isPlaying());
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
