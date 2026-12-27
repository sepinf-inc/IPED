package iped.viewers.components;

import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.Image;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.border.BevelBorder;
import javax.swing.plaf.basic.BasicHTML;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItem;
import iped.io.IStreamSource;
import iped.utils.IconUtil;
import iped.utils.UiUtil;
import iped.viewers.api.MediaPlayer;
import iped.viewers.api.MediaPlayer.AudioTrack;
import iped.viewers.api.MediaPlayer.Info;
import iped.viewers.api.MediaPlayer.State;
import iped.viewers.localization.Messages;

/**
 * The media player: its controls and, if wanted, where the video is shown. A
 * file is opened just when it is played. Must be used from the event dispatch
 * thread, where not told otherwise.
 */
public class MediaPlayerPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(MediaPlayerPanel.class);

    private static final String RES_PATH = "/iped/viewers/res/";

    private static final double[] SPEEDS = { 0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 3, 4, 8, 16 };

    /**
     * Volume at the end of its bar: it can be amplified, e.g. for faint recordings.
     */
    private static final double MAX_VOLUME = 2;

    /**
     * Time that an item must be selected to be played at once, in milliseconds, not
     * to open all of those that the user passes by.
     */
    private static final int AUTO_PLAY_DELAY = 250;

    /**
     * Time waiting for something to play, in milliseconds, after which it is told.
     */
    private static final int WAITING_DELAY = 700;

    /**
     * What is captured around the video when the screen is scaled, to be cut.
     */
    private static final int MARGIN = 2;

    private static final String VIDEO = "video";
    private static final String IDLE = "idle";

    // The options, the same in all the players: in the viewers and in the window.
    // Changed in one of them, they are changed in all
    private static double volume = 1;
    private static boolean muted;
    private static volatile boolean autoPlay;
    private static double speed = 1;
    private static boolean loop;
    private static boolean gray;
    private static boolean blur;

    // All of them, to show the options changed in another one
    private static final Set<MediaPlayerPanel> panels = Collections
            .synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    // Tells if an item has its content
    private static volatile Predicate<IItem> contentCheck = item -> true;

    // The last one that played: just one does at a time
    private static MediaPlayerPanel active;

    /**
     * The window of the media player, which plays the items of the viewers when it
     * is open.
     */
    public interface PlayerWindow {

        /**
         * @return if it is shown.
         */
        boolean isOpen();

        /**
         * Plays in it, from a time in seconds, the item that a viewer had.
         */
        void play(IItem item, double from);

        /**
         * Closes it, which ends what it plays.
         */
        void close();
    }

    private final Function<MediaPlayer.Listener, MediaPlayer> factory;
    private final VideoCanvas canvas;
    // Gives the id of the window of the video
    private final LongSupplier windows;
    private final JPanel content = new JPanel(new BorderLayout());
    private final CardLayout cards = new CardLayout();
    private final JPanel cardPanel = new JPanel(cards);
    // Shown instead of the video until it is played, or null
    private Component idleComponent;
    private boolean videoShown = true;
    private BiConsumer<Boolean, Boolean> filterListener;
    // Null if there is none
    private PlayerWindow window;
    // If it is the panel of the window
    private boolean inWindow;
    // What was told of the parts of the file that can't be read, or null
    private String unreadable;

    private final JButton playButton;
    private final JButton stopButton;
    private final JButton previousButton;
    private final JButton nextButton;
    private final JButton speedButton;
    private final JButton muteButton;
    private final JButton grayButton;
    private final JButton blurButton;
    private final JButton fullScreenButton;
    private final JButton menuButton;
    private final MediaBar positionBar;
    private final MediaBar volumeBar;
    // In place of the volume, if the audio of the file can't be played
    private final JLabel noAudioLabel = new JLabel(Messages.getString("MediaPlayer.NoAudio"));
    private final JLabel unreadableLabel = new JLabel(MediaIcon.WARNING, SwingConstants.LEFT);
    private final JLabel timeLabel = new JLabel();
    private final JLabel durationLabel = new JLabel();

    private MediaPlayer player;
    private JFrame fullScreenFrame;
    private final Timer autoPlayTimer;
    private final Timer waitingTimer;

    // The file, and what is known about it before opening it
    private IStreamSource source;
    // If the last item set does not have its content: then there is no source
    private boolean withoutContent;
    private String name;
    private double knownDuration = Double.NaN;
    private Runnable externalOpener;
    // To be played from its start when it is set, or null
    private IStreamSource toPlay;

    // To be opened again when the window of the video is shown, at that time
    private boolean resume;
    private double resumeTime;
    private boolean resumePlaying;

    // If the player has it, and what it told
    private boolean opened;
    private Info info;
    private State state = State.PAUSED;
    private double time;
    private boolean failed;
    private boolean waiting;
    private String message;
    // Changes when what the player tells is about another file
    private volatile int generation;
    // Number of things asked to the player. What it told before the last one is not
    // considered
    private volatile int commands;

    // Of the file played
    private int rotation;

    /**
     * @param factory
     *            creates the player.
     * @param withVideo
     *            if it shows the video, else just the controls.
     */
    public MediaPlayerPanel(Function<MediaPlayer.Listener, MediaPlayer> factory, boolean withVideo) {
        this(factory, withVideo, null);
    }

    /**
     * @param windows
     *            gives the id of the window of the video, for tests, or null for
     *            the one of the panel.
     */
    MediaPlayerPanel(Function<MediaPlayer.Listener, MediaPlayer> factory, boolean withVideo, LongSupplier windows) {
        super(new BorderLayout());
        this.factory = factory;

        playButton = createButton(MediaIcon.PLAY, "MediaPlayer.Play", null, e -> togglePlay());
        stopButton = createButton(MediaIcon.STOP, "MediaPlayer.Stop", null, e -> stop());
        previousButton = createButton(MediaIcon.PREVIOUS_FRAME, "MediaPlayer.PreviousFrame", ",", e -> step(false));
        nextButton = createButton(MediaIcon.NEXT_FRAME, "MediaPlayer.NextFrame", ".", e -> step(true));
        speedButton = createButton(null, "MediaPlayer.Speed", "- +", e -> showSpeeds());
        muteButton = createButton(MediaIcon.VOLUME, "MediaPlayer.Mute", "M", e -> setMuted(!muted));
        grayButton = createButton(IconUtil.getIcon("gray-scale", RES_PATH, MediaIcon.SIZE), "ImageViewer.GrayScale",
                null, e -> setFilters(!gray, blur));
        blurButton = createButton(IconUtil.getIcon("blur-image", RES_PATH, MediaIcon.SIZE), "ImageViewer.Blur", null,
                e -> setFilters(gray, !blur));
        fullScreenButton = createButton(MediaIcon.FULL_SCREEN, "MediaPlayer.FullScreen", "F", e -> toggleFullScreen());
        menuButton = createButton(MediaIcon.MENU, "MediaPlayer.Menu", null, null);
        menuButton.addActionListener(e -> createMenu().show(menuButton, 0, menuButton.getHeight()));
        positionBar = new MediaBar(this::positionChanged, v -> formatTime(v * getDuration(), true), 60);
        volumeBar = new MediaBar((v, adjusting) -> setVolume(v * MAX_VOLUME),
                v -> Messages.getString("MediaPlayer.Volume") + " " + Math.round(getVolume(v) * 100) + "%", 60);

        autoPlayTimer = new Timer(AUTO_PLAY_DELAY, e -> open(0, isAutoPlayHere()));
        autoPlayTimer.setRepeats(false);
        waitingTimer = new Timer(WAITING_DELAY, e -> setMessage(Messages.getString("MediaPlayer.Loading"), null));
        waitingTimer.setRepeats(false);

        if (withVideo) {
            canvas = new VideoCanvas(new VideoCanvas.Listener() {
                @Override
                public void windowCreated() {
                    MediaPlayerPanel.this.windowCreated();
                }

                @Override
                public void windowDestroyed() {
                    MediaPlayerPanel.this.windowDestroyed();
                }

                @Override
                public void zoomChanged(VideoZoom zoom) {
                    updateZoom();
                }
            });
            canvas.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getButton() == MouseEvent.BUTTON1 && source != null) {
                        togglePlay();
                        if (e.getClickCount() == 2) {
                            toggleFullScreen();
                        }
                    }
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    content.requestFocusInWindow();
                    showMenu(e);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    showMenu(e);
                }

                private void showMenu(MouseEvent e) {
                    if (e.isPopupTrigger() && source != null) {
                        createMenu().show(canvas, e.getX(), e.getY());
                    }
                }
            });
            cardPanel.add(canvas, VIDEO);
            content.add(cardPanel, BorderLayout.CENTER);
            this.windows = windows != null ? windows : canvas::getWindowId;
        } else {
            canvas = null;
            this.windows = null;
        }
        content.add(createControls(), BorderLayout.SOUTH);
        add(content, BorderLayout.CENTER);
        // To use the keyboard after clicking the controls
        content.setFocusable(true);
        content.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                content.requestFocusInWindow();
            }
        });
        createShortcuts();
        updateControls();
        panels.add(this);
    }

    // The controls

    private JButton createButton(Icon icon, String tooltipKey, String shortcut, Consumer<ActionEvent> action) {
        JButton button = new JButton(icon);
        button.setFocusable(false);
        button.setFocusPainted(false);
        button.setOpaque(false);
        button.setMargin(new Insets(2, 2, 2, 2));
        String tooltip = Messages.getString(tooltipKey);
        button.setToolTipText(shortcut == null ? tooltip : tooltip + " (" + shortcut + ")");
        if (action != null) {
            button.addActionListener(action::accept);
        }
        return button;
    }

    private JPanel createControls() {
        JPanel position = new JPanel(new BorderLayout(4, 0));
        position.setBorder(BorderFactory.createEmptyBorder(2, 6, 0, 6));
        position.add(timeLabel, BorderLayout.WEST);
        position.add(positionBar, BorderLayout.CENTER);
        position.add(durationLabel, BorderLayout.EAST);

        JToolBar bar = new JToolBar();
        // Its own layout never makes a component smaller
        bar.setLayout(new BoxLayout(bar, BoxLayout.X_AXIS));
        bar.setFloatable(false);
        bar.setBorder(BorderFactory.createEmptyBorder(0, 2, 2, 2));
        bar.add(playButton);
        bar.add(stopButton);
        if (canvas != null) {
            bar.add(previousButton);
            bar.add(nextButton);
        }
        bar.add(speedButton);
        bar.add(muteButton);
        // These two get smaller in a narrow viewer, not to push the last buttons out
        volumeBar.setMinimumSize(new Dimension(20, 18));
        volumeBar.setMaximumSize(new Dimension(80, 18));
        bar.add(volumeBar);
        noAudioLabel.setToolTipText(Messages.getString("MediaPlayer.NoAudioReason"));
        noAudioLabel.setMinimumSize(new Dimension(0, noAudioLabel.getPreferredSize().height));
        bar.add(noAudioLabel);
        bar.add(Box.createHorizontalGlue());
        if (canvas != null) {
            for (JButton button : List.of(grayButton, blurButton)) {
                button.setBorder(BorderFactory.createSoftBevelBorder(BevelBorder.LOWERED));
                bar.add(button);
            }
            bar.add(fullScreenButton);
        }
        bar.add(menuButton);

        unreadableLabel.setBorder(BorderFactory.createEmptyBorder(3, 6, 1, 6));
        unreadableLabel.setVisible(false);

        JPanel controls = new JPanel(new BorderLayout());
        controls.add(unreadableLabel, BorderLayout.NORTH);
        controls.add(position, BorderLayout.CENTER);
        controls.add(bar, BorderLayout.SOUTH);
        return controls;
    }

    /**
     * Shows that parts of the file can't be read, until another one is set or it is
     * played again.
     *
     * @param text
     *            or null if there are none.
     */
    private void setUnreadable(String text) {
        unreadable = text;
        unreadableLabel.setText(getPlainText(text));
        unreadableLabel.setToolTipText(getPlainText(text));
        unreadableLabel.setVisible(text != null);
        if (text != null && inWindow && (canvas == null || !cardPanel.isVisible())) {
            // The window of audio has just the size of the controls
            Window dialog = SwingUtilities.getWindowAncestor(content);
            int missing = content.getPreferredSize().height - content.getHeight();
            if (dialog != null && missing > 0) {
                dialog.setSize(dialog.getWidth(), dialog.getHeight() + missing);
            }
        }
    }

    private void createShortcuts() {
        addShortcut(KeyEvent.VK_SPACE, 0, this::togglePlay);
        addShortcut(KeyEvent.VK_K, 0, this::togglePlay);
        addShortcut(KeyEvent.VK_LEFT, 0, () -> jump(-5));
        addShortcut(KeyEvent.VK_RIGHT, 0, () -> jump(5));
        addShortcut(KeyEvent.VK_LEFT, KeyEvent.SHIFT_DOWN_MASK, () -> jump(-1));
        addShortcut(KeyEvent.VK_RIGHT, KeyEvent.SHIFT_DOWN_MASK, () -> jump(1));
        addShortcut(KeyEvent.VK_LEFT, KeyEvent.CTRL_DOWN_MASK, () -> jump(-60));
        addShortcut(KeyEvent.VK_RIGHT, KeyEvent.CTRL_DOWN_MASK, () -> jump(60));
        addShortcut(KeyEvent.VK_HOME, 0, () -> seek(0, false));
        addShortcut(KeyEvent.VK_END, 0, () -> seek(getDuration(), false));
        addShortcut(KeyEvent.VK_UP, 0, () -> setVolume(volume + 0.1));
        addShortcut(KeyEvent.VK_DOWN, 0, () -> setVolume(volume - 0.1));
        addShortcut(KeyEvent.VK_M, 0, () -> setMuted(!muted));
        addShortcut(KeyEvent.VK_MINUS, 0, () -> changeSpeed(-1));
        addShortcut(KeyEvent.VK_SUBTRACT, 0, () -> changeSpeed(-1));
        addShortcut(KeyEvent.VK_PLUS, 0, () -> changeSpeed(1));
        // In some keyboards the "+" is in the key of the "="
        addShortcut(KeyEvent.VK_EQUALS, 0, () -> changeSpeed(1));
        addShortcut(KeyEvent.VK_EQUALS, KeyEvent.SHIFT_DOWN_MASK, () -> changeSpeed(1));
        addShortcut(KeyEvent.VK_ADD, 0, () -> changeSpeed(1));
        if (canvas != null) {
            addShortcut(KeyEvent.VK_COMMA, 0, () -> step(false));
            addShortcut(KeyEvent.VK_PERIOD, 0, () -> step(true));
            addShortcut(KeyEvent.VK_F, 0, this::toggleFullScreen);
            addShortcut(KeyEvent.VK_ESCAPE, 0, this::exitFullScreen);
        }
    }

    private void addShortcut(int key, int modifiers, Runnable action) {
        KeyStroke stroke = KeyStroke.getKeyStroke(key, modifiers);
        content.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(stroke, stroke);
        content.getActionMap().put(stroke, new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                if (source != null) {
                    action.run();
                }
            }
        });
    }

    /**
     * @return a menu that is shown above the video, which is a native window.
     */
    private static JPopupMenu createPopupMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.setLightWeightPopupEnabled(false);
        return menu;
    }

    private void showSpeeds() {
        createSpeedMenu().show(speedButton, 0, speedButton.getHeight());
    }

    JPopupMenu createSpeedMenu() {
        JPopupMenu menu = createPopupMenu();
        ButtonGroup group = new ButtonGroup();
        for (double value : SPEEDS) {
            if (value > getMaxSpeed()) {
                break;
            }
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(formatSpeed(value), value == getShownSpeed());
            if (value > MediaPlayer.MAX_AUDIO_SPEED) {
                // Without audio
                item.setIcon(MediaIcon.MUTED);
            }
            item.addActionListener(e -> setSpeed(value));
            group.add(item);
            menu.add(item);
        }
        return menu;
    }

    private JPopupMenu createMenu() {
        JPopupMenu menu = createPopupMenu();
        addCheck(menu, "MediaPlayer.AutoPlay", autoPlay, MediaPlayerPanel::setAutoPlay);
        addCheck(menu, "MediaPlayer.Repeat", loop, MediaPlayerPanel::setLoop);
        if (window != null) {
            addCheck(menu, "MediaPlayer.PlayInWindow", window.isOpen(), this::setPlayInWindow)
                    .setEnabled(inWindow || window.isOpen() || source instanceof IItem);
        }
        if (canvas != null && cardPanel.isVisible()) {
            menu.addSeparator();
            addItem(menu, "MediaPlayer.RotateLeft", () -> rotate(-1));
            addItem(menu, "MediaPlayer.RotateRight", () -> rotate(1));
        }
        if (info != null && info.audioTracks().size() > 1) {
            menu.addSeparator();
            JMenu tracks = new JMenu(Messages.getString("MediaPlayer.AudioTrack"));
            ButtonGroup group = new ButtonGroup();
            for (int i = 0; i < info.audioTracks().size(); i++) {
                int track = i;
                JRadioButtonMenuItem item = new JRadioButtonMenuItem(getDescription(i, info.audioTracks().get(i)),
                        i == info.audioTrack());
                item.addActionListener(e -> ask(p -> p.setAudioTrack(track)));
                group.add(item);
                tracks.add(item);
            }
            menu.add(tracks);
        }
        if (externalOpener != null) {
            menu.addSeparator();
            addItem(menu, "MediaPlayer.OpenExternally", () -> {
                pause();
                externalOpener.run();
            });
        }
        return menu;
    }

    private static void addItem(JPopupMenu menu, String key, Runnable action) {
        JMenuItem item = new JMenuItem(Messages.getString(key));
        item.addActionListener(e -> action.run());
        menu.add(item);
    }

    private static JMenuItem addCheck(JPopupMenu menu, String key, boolean selected, Consumer<Boolean> action) {
        JCheckBoxMenuItem item = new JCheckBoxMenuItem(Messages.getString(key), selected);
        item.addActionListener(e -> action.accept(item.isSelected()));
        menu.add(item);
        return item;
    }

    static String getDescription(int index, AudioTrack track) {
        StringBuilder text = new StringBuilder().append(index + 1);
        if (track.title() != null) {
            text.append(" - ").append(track.title());
        }
        if (track.language() != null && !track.language().equals("und")) {
            text.append(" [").append(track.language()).append(']');
        }
        if (track.codec() != null) {
            text.append(" (").append(track.codec()).append(')');
        }
        return text.toString();
    }

    private void updateControls() {
        boolean playing = isPlaying();
        boolean any = source != null;
        playButton.setIcon(playing ? MediaIcon.PAUSE : MediaIcon.PLAY);
        playButton.setToolTipText(Messages.getString(playing ? "MediaPlayer.Pause" : "MediaPlayer.Play"));
        playButton.setEnabled(any);
        stopButton.setEnabled(opened || resume);
        boolean frames = opened && !failed && info != null && info.hasVideo();
        previousButton.setEnabled(frames);
        nextButton.setEnabled(frames && state != State.ENDED);
        fullScreenButton.setEnabled(any);
        menuButton.setEnabled(any);
        speedButton.setText(formatSpeed(getShownSpeed()));
        boolean audioLost = isAudioLost();
        muteButton.setIcon(muted || volume == 0 || audioLost ? MediaIcon.MUTED : MediaIcon.VOLUME);
        muteButton.setEnabled(!audioLost);
        volumeBar.setValue(muted ? 0 : volume / MAX_VOLUME);
        volumeBar.setVisible(!audioLost);
        noAudioLabel.setVisible(audioLost);
        grayButton.setBorderPainted(gray);
        blurButton.setBorderPainted(blur);
        positionBar.setEnabled(any && !failed && getDuration() > 0 && (info == null || info.seekable()));
        updateTime();
    }

    private void updateTime() {
        // Then nothing else can be shown in its place. After the end, its last frame
        boolean videoActive = opened && !failed && info != null && info.hasVideo();
        if (canvas != null) {
            canvas.setVideoActive(videoActive);
        }
        double duration = getDuration();
        boolean messageInVideo = canvas != null && cardPanel.isVisible() && !videoActive;
        timeLabel.setText(
                message != null && (failed || withoutContent || !messageInVideo) ? message : formatTime(time, true));
        durationLabel.setText(duration > 0 ? formatTime(duration, false) : "");
        positionBar.setValue(duration > 0 ? time / duration : 0);
    }

    /**
     * @return if the file has audio that can't be played, e.g. as there is no audio
     *         device: that must be told, or the file seems to have none.
     */
    boolean isAudioLost() {
        return opened && !failed && info != null && !info.audioTracks().isEmpty() && info.audioTrack() < 0;
    }

    /**
     * @return the time being played, in seconds.
     */
    double getTime() {
        return time;
    }

    /**
     * @return what is shown in the place of the time: it, or a message.
     */
    String getTimeText() {
        return timeLabel.getText();
    }

    private double getDuration() {
        return info != null && info.duration() > 0 ? info.duration() : knownDuration > 0 ? knownDuration : 0;
    }

    static String formatTime(double seconds, boolean millis) {
        long ms = Math.max(0, Math.round(seconds * 1000));
        String text = String.format(Locale.ROOT, "%02d:%02d:%02d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60);
        return millis ? text + String.format(Locale.ROOT, ".%03d", ms % 1000) : text;
    }

    /**
     * Swing shows a text that begins with "<html>" as a page, and loads the images
     * that it names, also from the network. What is told about a file may have text
     * written in it.
     */
    static String getPlainText(String text) {
        return BasicHTML.isHTMLString(text) ? " " + text : text;
    }

    private static String formatSpeed(double speed) {
        return (speed == Math.rint(speed) ? String.valueOf((int) speed) : String.valueOf(speed)) + "x";
    }

    static Color mixWithBackground(Component c, double weight) {
        Color background = c.getBackground();
        Component parent = c;
        while (!parent.isOpaque() && parent.getParent() != null) {
            parent = parent.getParent();
            background = parent.getBackground();
        }
        return UiUtil.mix(c.getForeground(), background, weight);
    }

    static Color getHighlight() {
        Color color = UIManager.getColor("nimbusSelectionBackground");
        return color != null ? color : new Color(57, 105, 138);
    }

    /**
     * Sets a component shown instead of the video while it is not played.
     */
    public void setIdleComponent(Component component) {
        idleComponent = component;
        cardPanel.add(component, IDLE);
        showVideo(false);
    }

    private void showVideo(boolean show) {
        if (idleComponent != null && videoShown != show) {
            videoShown = show;
            cards.show(cardPanel, show ? VIDEO : IDLE);
        }
    }

    /**
     * @param visible
     *            if the place of the video is shown, else just the controls, e.g.
     *            for audio.
     */
    public void setVideoVisible(boolean visible) {
        if (!visible) {
            exitFullScreen();
        }
        cardPanel.setVisible(visible);
        for (Component c : new Component[] { previousButton, nextButton, grayButton, blurButton, fullScreenButton }) {
            c.setVisible(visible);
        }
    }

    @Override
    public boolean requestFocusInWindow() {
        return content.requestFocusInWindow();
    }

    /**
     * @return if the panel is in the window that has the focus, its own when in full
     *         screen.
     */
    public boolean isInFocusedWindow() {
        java.awt.Window window = fullScreenFrame != null ? fullScreenFrame : SwingUtilities.getWindowAncestor(this);
        return window != null && window.isFocused();
    }

    /**
     * @return if the video is shown, not the component set to be shown before it is
     *         played.
     */
    public boolean isVideoShown() {
        return videoShown;
    }

    /**
     * @param window
     *            where the items can be played instead, or null.
     * @param inWindow
     *            if it is the panel of the window.
     */
    public void setWindow(PlayerWindow window, boolean inWindow) {
        this.window = window;
        this.inWindow = inWindow;
    }

    /**
     * Plays the item in the window, from the time it was played here, or closes
     * the window.
     */
    void setPlayInWindow(boolean value) {
        if (!value) {
            window.close();
        } else if (!inWindow && source instanceof IItem) {
            IItem item = (IItem) source;
            double from = resume ? resumeTime : opened && !failed && state != State.ENDED ? time : 0;
            stop();
            window.play(item, from);
        }
    }

    // What is played

    /**
     * Sets the file to be played, in place of the current one, which is stopped.
     *
     * @param source
     *            or null for none.
     * @param duration
     *            in seconds, if it is known, else 0.
     * @param externalOpener
     *            opens it with the external program, or null if it can't be.
     */
    public void setSource(IStreamSource source, String name, double duration, Runnable externalOpener) {
        close();
        withoutContent = source instanceof IItem && !contentCheck.test((IItem) source);
        if (withoutContent) {
            source = null;
            toPlay = null;
        }
        this.source = source;
        this.name = name;
        this.knownDuration = duration;
        this.externalOpener = externalOpener;
        rotation = 0;
        setUnreadable(null);
        clearVideo();
        boolean play = source != null && source == toPlay;
        if (source != null) {
            toPlay = null;
        }
        if (source == null) {
            exitFullScreen();
        } else if (!play && (isShowing() && player != null || isAutoPlayHere())) {
            getPlayer().prepare();
        }
        if (play) {
            play(0);
        } else if (source != null && isAutoPlayHere()) {
            autoPlayTimer.restart();
        }
        if (withoutContent) {
            setMessage(Messages.getString("MediaPlayer.NoContent"), null);
        }
        updateControls();
    }

    /**
     * Sets what tells if an item has its content. If not, e.g. in a report with only the
     * thumbs, where the image with the frames is given in its place, it can't be
     * played: that is told instead.
     */
    public static void setContentCheck(Predicate<IItem> check) {
        contentCheck = check;
    }

    /**
     * @return if the items are played here when they are selected: not in the
     *         viewers while the window plays them.
     */
    private boolean isAutoPlayHere() {
        return autoPlay && (inWindow || window == null || !window.isOpen());
    }

    /**
     * @return if the items are played when they are selected. Can be called from
     *         any thread.
     */
    public static boolean isAutoPlay() {
        return autoPlay;
    }

    /**
     * Plays a file from its start: now, if it is the one set, else when it is set,
     * if it is the next one.
     */
    public void playFromStart(IStreamSource source) {
        if (source != null && source == this.source) {
            toPlay = null;
            play(0);
        } else {
            toPlay = source;
        }
    }

    /**
     * Closes the current file, keeping it to be opened again.
     */
    private void close() {
        autoPlayTimer.stop();
        resume = false;
        if (opened) {
            // After it the player tells nothing until another one is opened
            player.stop();
            generation++;
            opened = false;
        }
        info = null;
        state = State.PAUSED;
        time = 0;
        failed = false;
        setWaiting(false);
        setMessage(null, null);
        if (canvas != null) {
            canvas.setIcon(null);
        }
    }

    private void clearVideo() {
        showVideo(false);
        if (canvas != null) {
            canvas.getZoom().reset();
        }
    }

    private MediaPlayer getPlayer() {
        if (player == null) {
            player = factory.apply(new PlayerListener());
            player.setSpeed(speed);
            player.setLoop(loop);
            player.setView(rotation, gray, blur);
        }
        player.setVolume(muted ? 0 : volume);
        return player;
    }

    /**
     * Plays the file from a time, in seconds.
     */
    public void play(double from) {
        open(from, true);
    }

    /**
     * Shows the first frame of the file, after it is selected for a while, or that it
     * does not have its content.
     */
    public void showFirstFrame() {
        if (withoutContent) {
            // There is nothing but the message
            showVideo(true);
        } else if (source != null && !opened && !resume) {
            autoPlayTimer.restart();
        }
    }

    private void open(double from, boolean play) {
        autoPlayTimer.stop();
        if (source == null) {
            return;
        }
        if (play) {
            setActive();
        }
        showVideo(true);
        if (opened && !failed) {
            ask(p -> p.seek(from, true));
            if (play) {
                ask(MediaPlayer::play);
            }
        } else {
            close();
            setUnreadable(null);
            time = from;
            // Just the audio, if the place of the video is hidden
            LongSupplier window = cardPanel.isVisible() ? windows : null;
            if (window != null && window.getAsLong() == 0) {
                // Opened when its window is shown
                resume = true;
                resumeTime = from;
                resumePlaying = play;
            } else {
                opened = true;
                setWaiting(true);
                MediaPlayer p = getPlayer();
                // The rotation is of each file
                updateView();
                p.open(source, name, from, play, window);
                if (canvas != null && canvas.getZoom().getZoom() > 1) {
                    // Opened again in another window
                    updateZoom();
                }
            }
        }
        state = play ? State.PLAYING : State.PAUSED;
        updateControls();
    }

    /**
     * The window of the video is going to be destroyed, e.g. as the viewer is
     * moved: the player is stopped, to be started again at the same time when it
     * is shown.
     */
    void windowDestroyed() {
        if (opened && !failed && (state != State.ENDED || info != null && info.hasVideo())) {
            boolean playing = isPlaying();
            // If it ended, at the last frame
            double at = state != State.ENDED ? time
                    : Math.max(0, time - 0.5 / (info.frameRate() > 0 ? info.frameRate() : 25));
            close();
            resume = true;
            resumeTime = at;
            resumePlaying = playing;
            time = at;
            updateControls();
        }
    }

    /**
     * The window of the video was created: the player is started, if it was asked
     * before.
     */
    void windowCreated() {
        if (resume && source != null && videoShown) {
            resume = false;
            // For the user it is the same file: until its parts are read again
            String known = unreadable;
            open(resumeTime, resumePlaying);
            setUnreadable(known);
        }
    }

    /**
     * Asks something to the player about the file it has opened.
     */
    private void ask(Consumer<MediaPlayer> command) {
        commands++;
        command.accept(player);
    }

    /**
     * Just one plays at a time.
     */
    private void setActive() {
        if (active != null && active != this) {
            active.pause();
        }
        active = this;
    }

    /**
     * Plays the file, or pauses it.
     */
    public void togglePlay() {
        if (isPlaying()) {
            pause();
        } else if (resume) {
            resume = false;
            open(resumeTime, true);
        } else if (!opened || failed) {
            play(0);
        } else {
            setActive();
            showVideo(true);
            if (state == State.ENDED) {
                // From the start
                time = 0;
            }
            ask(MediaPlayer::play);
            state = State.PLAYING;
            updateControls();
        }
    }

    public boolean isPlaying() {
        return opened && !failed && state == State.PLAYING || resume && resumePlaying;
    }

    /**
     * @return if it is playing the first second of the file.
     */
    boolean isStarting() {
        return opened && !failed && state == State.PLAYING && time < 1;
    }

    /**
     * @return if the last file played, in any panel, is the current one: it is
     *         played, or was paused or ended.
     */
    public boolean isLastPlayed() {
        return active == this && (opened && !failed || resume);
    }

    public void pause() {
        autoPlayTimer.stop();
        if (resume) {
            resumePlaying = false;
            updateControls();
        } else if (isPlaying()) {
            ask(MediaPlayer::pause);
            state = State.PAUSED;
            updateControls();
        }
    }

    private void stop() {
        close();
        clearVideo();
        updateControls();
    }

    private void step(boolean forward) {
        // After the end, back to the last frames. The keys are also there for audio
        boolean frames = info == null || info.hasVideo();
        if (opened && !failed && frames && (state != State.ENDED || !forward)) {
            showVideo(true);
            ask(p -> p.step(forward));
            state = State.PAUSED;
            updateControls();
        }
    }

    private void jump(double seconds) {
        if (opened) {
            seek(time + seconds, false);
        }
    }

    private void positionChanged(double position, boolean adjusting) {
        seek(position * getDuration(), adjusting);
    }

    private void seek(double to, boolean adjusting) {
        double limited = Math.max(0, getDuration() > 0 ? Math.min(getDuration(), to) : to);
        if (opened && !failed) {
            time = limited;
            showVideo(true);
            ask(p -> p.seek(limited, !adjusting));
            updateTime();
        } else if (resume) {
            resumeTime = limited;
            time = limited;
            updateTime();
        } else if (!adjusting) {
            play(limited);
        }
    }

    /**
     * @return the highest speed of the file: audio alone is not played faster than
     *         it can be heard.
     */
    private double getMaxSpeed() {
        boolean video = canvas != null && cardPanel.isVisible() && (info == null || info.hasVideo());
        return video ? MediaPlayer.MAX_SPEED : MediaPlayer.MAX_AUDIO_SPEED;
    }

    /**
     * @return the speed of the file: the one chosen, which may be of a video in
     *         another panel, if it can have it.
     */
    double getShownSpeed() {
        return Math.min(getMaxSpeed(), speed);
    }

    /**
     * Does something in all the panels, to apply an option changed in one of them.
     */
    private static void forEachPanel(Consumer<MediaPlayerPanel> action) {
        List<MediaPlayerPanel> list;
        synchronized (panels) {
            list = new ArrayList<>(panels);
        }
        list.forEach(action);
    }

    static void setAutoPlay(boolean value) {
        autoPlay = value;
    }

    static void setSpeed(double value) {
        speed = value;
        forEachPanel(p -> {
            if (p.player != null) {
                p.player.setSpeed(value);
            }
            p.updateControls();
        });
    }

    private void changeSpeed(int direction) {
        int index = 0;
        while (index < SPEEDS.length - 1 && SPEEDS[index] < getShownSpeed()) {
            index++;
        }
        index += direction;
        if (index >= 0 && index < SPEEDS.length && SPEEDS[index] <= getMaxSpeed()) {
            setSpeed(SPEEDS[index]);
        }
    }

    private static double getVolume(double value) {
        double v = value * MAX_VOLUME;
        // The normal volume is easy to find
        return Math.abs(v - 1) < 0.06 ? 1 : v;
    }

    static void setVolume(double value) {
        volume = Math.max(0, Math.min(MAX_VOLUME, getVolume(value / MAX_VOLUME)));
        setMuted(false);
    }

    static void setMuted(boolean value) {
        muted = value;
        forEachPanel(p -> {
            if (p.player != null) {
                p.player.setVolume(muted ? 0 : volume);
            }
            p.updateControls();
        });
    }

    static void setLoop(boolean value) {
        loop = value;
        forEachPanel(p -> {
            if (p.player != null) {
                p.player.setLoop(value);
            }
        });
    }

    // How the video is shown

    /**
     * Shows the videos without colors, or blurred, in all the players.
     */
    public static void setFilters(boolean grayValue, boolean blurValue) {
        if (gray != grayValue || blur != blurValue) {
            gray = grayValue;
            blur = blurValue;
            forEachPanel(p -> {
                p.updateView();
                p.updateControls();
                if (p.filterListener != null) {
                    p.filterListener.accept(grayValue, blurValue);
                }
            });
        }
    }

    /**
     * @param listener
     *            told when the filters change: if the video is shown without
     *            colors, and if it is blurred.
     */
    public void setFilterListener(BiConsumer<Boolean, Boolean> listener) {
        filterListener = listener;
    }

    void rotate(int quarterTurns) {
        rotation = (rotation + quarterTurns) & 3;
        updateView();
        if (canvas != null) {
            canvas.getZoom().turn(quarterTurns);
            updateZoom();
        }
    }

    private void updateView() {
        if (player != null && canvas != null) {
            player.setView(rotation, gray, blur);
        }
    }

    private void updateZoom() {
        if (player != null) {
            VideoZoom zoom = canvas.getZoom();
            player.setZoom(zoom.getZoom(), zoom.getCenterX(), zoom.getCenterY());
        }
    }

    /**
     * Gives the frame shown: at once as it is on the screen and, if it is paused,
     * soon after it with all its pixels, as another MPlayer must search it.
     *
     * @param consumer
     *            called from the event dispatch thread, once or twice.
     * @return false if no video is shown.
     */
    public boolean copyFrame(Consumer<BufferedImage> consumer) {
        BufferedImage shown = videoShown && opened && !failed ? captureVideo() : null;
        if (shown == null) {
            return false;
        }
        consumer.accept(shown);
        if (state == State.PAUSED && !blur) {
            VideoZoom zoom = canvas.getZoom().copy();
            player.copyFrame(frame -> {
                if (frame != null) {
                    boolean same = isSeen(frame, shown, zoom);
                    BufferedImage image = frame.getImage();
                    SwingUtilities.invokeLater(() -> {
                        if (same || isShown(frame)) {
                            consumer.accept(image);
                        } else {
                            LOGGER.info("The frame found is not the one on the screen: {}", name);
                        }
                    });
                }
            });
        }
        return true;
    }

    /**
     * @return if a frame is the one on the screen now: it may still have been
     *         searched when it was copied.
     */
    private boolean isShown(MediaPlayer.Frame frame) {
        BufferedImage shown = videoShown && state == State.PAUSED ? captureVideo() : null;
        return shown != null && isSeen(frame, shown, canvas.getZoom());
    }

    private static boolean isSeen(MediaPlayer.Frame frame, BufferedImage screen, VideoZoom zoom) {
        return frame.isSeen(screen, zoom.getZoom(), zoom.getCenterX(), zoom.getCenterY());
    }

    /**
     * @return what is on the screen where the video is, or null.
     */
    BufferedImage captureVideo() {
        if (canvas == null || !canvas.isShowing()) {
            return null;
        }
        try {
            Rectangle place = new Rectangle(canvas.getLocationOnScreen(), canvas.getSize());
            Rectangle pixels = canvas.getPixelBounds();
            AffineTransform scale = canvas.getGraphicsConfiguration().getDefaultTransform();
            boolean cut = pixels != null && !scale.isIdentity();
            if (cut) {
                // Its place in the pixels was rounded, and in another way than what is captured
                place.grow(MARGIN, MARGIN);
            }
            // The last one has all the pixels of the screen, also if it is scaled
            List<Image> images = new Robot(canvas.getGraphicsConfiguration().getDevice())
                    .createMultiResolutionScreenCapture(place).getResolutionVariants();
            BufferedImage image = (BufferedImage) images.get(images.size() - 1);
            return cut ? cut(image, place, scale, pixels) : image;
        } catch (AWTException | RuntimeException e) {
            return null;
        }
    }

    /**
     * @param image
     *            the capture of a place.
     * @param pixels
     *            what is wanted of it, in the pixels of the screens.
     */
    static BufferedImage cut(BufferedImage image, Rectangle place, AffineTransform scale, Rectangle pixels) {
        Rectangle wanted = new Rectangle(pixels);
        // Where Robot begins
        wanted.translate(-(int) Math.floor(place.x * scale.getScaleX()),
                -(int) Math.floor(place.y * scale.getScaleY()));
        wanted = wanted.intersection(new Rectangle(image.getWidth(), image.getHeight()));
        return image.getSubimage(wanted.x, wanted.y, wanted.width, wanted.height);
    }

    private void toggleFullScreen() {
        if (fullScreenFrame != null) {
            exitFullScreen();
            return;
        }
        GraphicsConfiguration configuration = getGraphicsConfiguration();
        if (configuration == null || source == null || !cardPanel.isVisible()) {
            return;
        }
        // The player goes on in its new window, or plays it again where it can't be
        // moved
        remove(content);
        repaint();
        fullScreenFrame = new JFrame(name, configuration);
        fullScreenFrame.setUndecorated(true);
        fullScreenFrame.setBounds(configuration.getBounds());
        fullScreenFrame.setIconImages(IconUtil.getIconImages("video", "/iped/app/ui"));
        fullScreenFrame.getContentPane().add(content);
        fullScreenFrame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                exitFullScreen();
            }
        });
        fullScreenFrame.setExtendedState(Frame.MAXIMIZED_BOTH);
        fullScreenFrame.setVisible(true);
        fullScreenButton.setIcon(MediaIcon.EXIT_FULL_SCREEN);
        content.requestFocusInWindow();
    }

    private void exitFullScreen() {
        if (fullScreenFrame != null) {
            JFrame frame = fullScreenFrame;
            fullScreenFrame = null;
            fullScreenButton.setIcon(MediaIcon.FULL_SCREEN);
            frame.getContentPane().remove(content);
            frame.dispose();
            add(content, BorderLayout.CENTER);
            revalidate();
            repaint();
            content.requestFocusInWindow();
        }
    }

    /**
     * Tells that the player waits for something to play, if it takes long.
     */
    private void setWaiting(boolean waiting) {
        if (waiting == this.waiting) {
            return;
        }
        this.waiting = waiting;
        if (waiting) {
            waitingTimer.restart();
        } else {
            waitingTimer.stop();
            if (!failed) {
                setMessage(null, null);
            }
        }
    }

    private void setMessage(String text, String details) {
        message = text;
        if (canvas != null) {
            boolean videoLost = text == null && info != null && info.isVideoLost();
            canvas.setMessage(videoLost ? Messages.getString("MediaPlayer.NoPictures")
                    : details == null ? text : text + "\n" + details);
        }
        timeLabel.setToolTipText(getPlainText(details));
        updateTime();
    }

    /**
     * Ends the player. Another one is created if this is used again.
     */
    public void dispose() {
        setSource(null, null, 0, null);
        if (player != null) {
            player.close();
            player = null;
        }
        if (active == this) {
            active = null;
        }
    }

    /**
     * Takes what the player tells, from its threads, to the event dispatch thread.
     */
    private final class PlayerListener implements MediaPlayer.Listener {

        private void later(Runnable action) {
            int current = generation;
            SwingUtilities.invokeLater(() -> {
                if (current == generation) {
                    action.run();
                }
            });
        }

        @Override
        public void opened(Info newInfo) {
            later(() -> {
                info = newInfo;
                if (canvas != null) {
                    canvas.setIcon(info.hasVideo() ? null : MediaIcon.VOLUME);
                    if (info.isVideoLost() && message == null) {
                        setMessage(null, null);
                    }
                    boolean turned = rotation % 2 != 0;
                    canvas.getZoom().setPicture(turned ? info.height() : info.width(),
                            turned ? info.width() : info.height());
                }
                updateControls();
            });
        }

        @Override
        public void status(State newState, double newTime, boolean isWaiting) {
            int told = commands;
            later(() -> {
                if (told != commands) {
                    // Something was asked meanwhile: another status comes after it
                    return;
                }
                boolean changed = state != newState;
                state = newState;
                time = newTime;
                setWaiting(isWaiting);
                if (changed && state == State.ENDED && (info == null || !info.hasVideo())) {
                    // There is no last frame to go on seeing
                    exitFullScreen();
                    showVideo(false);
                }
                if (changed) {
                    updateControls();
                } else {
                    updateTime();
                }
            });
        }

        @Override
        public void unreadable(String text) {
            later(() -> setUnreadable(text));
        }

        @Override
        public void hidePicture(boolean hide) {
            // At once, whatever else is done now
            if (canvas != null) {
                canvas.setCovered(hide);
            }
        }

        @Override
        public void failed(String details) {
            later(() -> {
                failed = true;
                state = State.PAUSED;
                setWaiting(false);
                setMessage(Messages.getString("MediaPlayer.Failed"), details);
                updateControls();
            });
        }
    }
}
