package iped.viewers.components;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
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
import java.util.function.Predicate;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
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
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.border.BevelBorder;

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

    private static final String RES_PATH = "/iped/viewers/res/";

    private static final double[] SPEEDS = { 0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 3, 4, 8, 16 };

    /**
     * Volume at the end of its bar: it can be amplified, e.g. for faint recordings.
     */
    private static final double MAX_VOLUME = 2;

    /**
     * Most pixels of the frames while playing: bigger ones are enlarged here, as
     * they take long to be received.
     */
    private static final int MAX_PLAYING_PIXELS = 2560 * 1440;

    /**
     * Largest side of the frames while paused.
     */
    private static final int MAX_SIDE = 4096;

    /**
     * Time that an item must be selected to be played at once, in milliseconds, not
     * to open all of those that the user passes by.
     */
    private static final int AUTO_PLAY_DELAY = 250;

    /**
     * Time waiting for something to play, in milliseconds, after which it is told.
     */
    private static final int WAITING_DELAY = 700;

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
    private final VideoSurface surface;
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
    // Shown instead of the volume if the sound can't be played
    private final JLabel noSoundLabel = new JLabel() {
        private static final long serialVersionUID = 1L;

        @Override
        public Dimension getPreferredSize() {
            // Cut if there is no space for it and for all the buttons: the layout of the
            // toolbar would leave the last ones out
            Dimension size = super.getPreferredSize();
            Container bar = getParent();
            if (bar != null && bar.getWidth() > 0) {
                int space = bar.getWidth() - bar.getInsets().left - bar.getInsets().right;
                for (Component component : bar.getComponents()) {
                    if (component != this && component.isVisible()) {
                        space -= component.getPreferredSize().width;
                    }
                }
                size.width = Math.max(0, Math.min(size.width, space));
            }
            return size;
        }
    };
    private final JLabel timeLabel = new JLabel();
    private final JLabel durationLabel = new JLabel();

    private MediaPlayer player;
    private JFrame fullScreenFrame;
    private final Timer viewTimer;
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

    // A frame with its original size was asked to be copied. Guarded by it
    private final Object copyLock = new Object();
    private Consumer<BufferedImage> copyConsumer;
    // Given to it if the bigger one does not come
    private BufferedImage smallCopy;

    /**
     * @param factory
     *            creates the player.
     * @param withVideo
     *            if it shows the video, else just the controls.
     */
    public MediaPlayerPanel(Function<MediaPlayer.Listener, MediaPlayer> factory, boolean withVideo) {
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
        String noSound = Messages.getString("MediaPlayer.NoSound");
        noSoundLabel.setText(noSound);
        noSoundLabel.setToolTipText(noSound);
        noSoundLabel.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        noSoundLabel.setMinimumSize(new Dimension(0, 0));

        viewTimer = new Timer(80, e -> updateView());
        viewTimer.setRepeats(false);
        autoPlayTimer = new Timer(AUTO_PLAY_DELAY, e -> open(0, isAutoPlayHere()));
        autoPlayTimer.setRepeats(false);
        waitingTimer = new Timer(WAITING_DELAY, e -> setMessage(Messages.getString("MediaPlayer.Loading"), null));
        waitingTimer.setRepeats(false);

        if (withVideo) {
            surface = new VideoSurface(viewTimer::restart);
            surface.setFilters(gray, blur);
            surface.addMouseListener(new MouseAdapter() {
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
                    showMenu(e);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    showMenu(e);
                }

                private void showMenu(MouseEvent e) {
                    if (e.isPopupTrigger() && source != null) {
                        createMenu().show(surface, e.getX(), e.getY());
                    }
                }
            });
            cardPanel.add(surface, VIDEO);
            content.add(cardPanel, BorderLayout.CENTER);
        } else {
            surface = null;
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
        bar.setFloatable(false);
        bar.setBorder(BorderFactory.createEmptyBorder(0, 2, 2, 2));
        bar.add(playButton);
        bar.add(stopButton);
        if (surface != null) {
            bar.add(previousButton);
            bar.add(nextButton);
        }
        bar.add(speedButton);
        bar.add(muteButton);
        volumeBar.setMaximumSize(new Dimension(80, 18));
        bar.add(volumeBar);
        bar.add(noSoundLabel);
        bar.add(Box.createHorizontalGlue());
        if (surface != null) {
            for (JButton button : List.of(grayButton, blurButton)) {
                button.setBorder(BorderFactory.createSoftBevelBorder(BevelBorder.LOWERED));
                bar.add(button);
            }
            bar.add(fullScreenButton);
        }
        bar.add(menuButton);

        JPanel controls = new JPanel(new BorderLayout());
        controls.add(position, BorderLayout.CENTER);
        controls.add(bar, BorderLayout.SOUTH);
        return controls;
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
        if (surface != null) {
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

    private void showSpeeds() {
        JPopupMenu menu = new JPopupMenu();
        ButtonGroup group = new ButtonGroup();
        for (double value : SPEEDS) {
            if (value > getMaxSpeed()) {
                break;
            }
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(formatSpeed(value), value == getShownSpeed());
            item.addActionListener(e -> setSpeed(value));
            group.add(item);
            menu.add(item);
        }
        menu.show(speedButton, 0, speedButton.getHeight());
    }

    private JPopupMenu createMenu() {
        JPopupMenu menu = new JPopupMenu();
        addCheck(menu, "MediaPlayer.AutoPlay", autoPlay, MediaPlayerPanel::setAutoPlay);
        addCheck(menu, "MediaPlayer.Repeat", loop, MediaPlayerPanel::setLoop);
        if (window != null) {
            addCheck(menu, "MediaPlayer.PlayInWindow", window.isOpen(), this::setPlayInWindow)
                    .setEnabled(inWindow || window.isOpen() || source instanceof IItem);
        }
        if (surface != null && cardPanel.isVisible()) {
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

    private static String getDescription(int index, AudioTrack track) {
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
        stopButton.setEnabled(opened);
        boolean frames = opened && !failed && info != null && info.hasVideo();
        previousButton.setEnabled(frames);
        nextButton.setEnabled(frames);
        fullScreenButton.setEnabled(any);
        menuButton.setEnabled(any);
        speedButton.setText(formatSpeed(getShownSpeed()));
        boolean noSound = isSoundFailed();
        muteButton.setIcon(noSound || muted || volume == 0 ? MediaIcon.MUTED : MediaIcon.VOLUME);
        muteButton.setEnabled(!noSound);
        volumeBar.setValue(muted ? 0 : volume / MAX_VOLUME);
        volumeBar.setVisible(!noSound);
        noSoundLabel.setVisible(noSound);
        grayButton.setBorderPainted(gray);
        blurButton.setBorderPainted(blur);
        positionBar.setEnabled(any && !failed && getDuration() > 0);
        updateTime();
    }

    /**
     * @return if the file has sound that can't be played, e.g. there is no audio
     *         device: else it would seem to have none.
     */
    boolean isSoundFailed() {
        return info != null && !failed && !info.audioTracks().isEmpty() && info.audioTrack() < 0;
    }

    private void updateTime() {
        double duration = getDuration();
        boolean withVideo = surface != null && cardPanel.isVisible();
        timeLabel.setText(
                message != null && (failed || withoutContent || !withVideo) ? message : formatTime(time, true));
        durationLabel.setText(duration > 0 ? formatTime(duration, false) : "");
        positionBar.setValue(duration > 0 ? time / duration : 0);
    }

    /**
     * @return the time being played, in seconds.
     */
    double getTime() {
        return time;
    }

    private double getDuration() {
        return info != null && info.duration() > 0 ? info.duration() : knownDuration > 0 ? knownDuration : 0;
    }

    private static String formatTime(double seconds, boolean millis) {
        long ms = Math.max(0, Math.round(seconds * 1000));
        String text = String.format(Locale.ROOT, "%02d:%02d:%02d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60);
        return millis ? text + String.format(Locale.ROOT, ".%03d", ms % 1000) : text;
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
        return surface != null && cardPanel.isVisible() ? surface.requestFocusInWindow()
                : content.requestFocusInWindow();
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
            double from = opened && !failed && state != State.ENDED ? time : 0;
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
        // The next frames may be of another video
        finishCopy(null);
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
        if (surface != null) {
            surface.setIcon(null);
        }
    }

    private void clearVideo() {
        showVideo(false);
        if (surface != null) {
            surface.setImage(null);
            surface.resetZoom();
        }
    }

    private MediaPlayer getPlayer() {
        if (player == null) {
            player = factory.apply(new PlayerListener());
            player.setSpeed(speed);
            player.setLoop(loop);
            updateView();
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
        } else if (source != null && !opened) {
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
            opened = true;
            time = from;
            setWaiting(true);
            getPlayer().open(source, name, from, play);
        }
        state = play ? State.PLAYING : State.PAUSED;
        updateControls();
        viewTimer.restart();
    }

    /**
     * Asks something to the player about the file it has opened.
     */
    private void ask(Consumer<MediaPlayer> command) {
        command.accept(player);
        commands++;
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
        } else if (!opened || failed) {
            play(0);
        } else {
            setActive();
            showVideo(true);
            ask(MediaPlayer::play);
            state = State.PLAYING;
            updateControls();
            updateView();
        }
    }

    public boolean isPlaying() {
        return opened && !failed && state == State.PLAYING;
    }

    /**
     * @return if it is playing the first second of the file.
     */
    boolean isStarting() {
        return isPlaying() && time < 1;
    }

    public void pause() {
        autoPlayTimer.stop();
        if (isPlaying()) {
            ask(MediaPlayer::pause);
            state = State.PAUSED;
            updateControls();
            updateView();
        }
    }

    private void stop() {
        close();
        clearVideo();
        updateControls();
    }

    private void step(boolean forward) {
        if (opened && !failed) {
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
            ask(p -> p.seek(limited, !adjusting));
            updateTime();
        } else if (!adjusting) {
            play(limited);
        }
    }

    private double getMaxSpeed() {
        // Audio without video is not played faster than it can be heard
        boolean audio = surface == null || !cardPanel.isVisible() || (info != null && !info.hasVideo());
        return audio ? MediaPlayer.MAX_AUDIO_SPEED : MediaPlayer.MAX_SPEED;
    }

    /**
     * @return the speed at which this file is played: the one chosen, which may be of a
     *         video, or the highest one that it can have.
     */
    private double getShownSpeed() {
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
        double from = getShownSpeed();
        int index = 0;
        while (index < SPEEDS.length - 1 && SPEEDS[index] < from) {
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
                if (p.surface != null) {
                    p.surface.setFilters(grayValue, blurValue);
                }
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

    private void rotate(int quarterTurns) {
        rotation = (rotation + quarterTurns) & 3;
        updateView();
    }

    /**
     * Tells the player how big the frames are wanted.
     */
    private void updateView() {
        viewTimer.stop();
        if (player == null || surface == null) {
            return;
        }
        Dimension size = surface.getWantedSize();
        int width = Math.max(1, size.width);
        int height = Math.max(1, size.height);
        double scale = Math.min(1, Math.min(MAX_SIDE / (double) width, MAX_SIDE / (double) height));
        if (isPlaying()) {
            scale = Math.min(scale, Math.sqrt(MAX_PLAYING_PIXELS / ((double) width * height)));
        }
        player.setView((int) Math.ceil(width * scale), (int) Math.ceil(height * scale), rotation, gray, blur);
    }

    /**
     * Gives the frame shown, with its original size if it is paused.
     *
     * @param consumer
     *            called from the event dispatch thread, maybe later.
     * @return false if there is none.
     */
    public boolean copyFrame(Consumer<BufferedImage> consumer) {
        BufferedImage shown = surface == null || !videoShown ? null : surface.copyImage();
        if (shown == null) {
            return false;
        }
        // The one shown may be rotated
        int width = shown.getWidth();
        int height = shown.getHeight();
        if (isPlaying() || blur || info == null
                || (Math.max(info.width(), info.height()) <= Math.max(width, height)
                        && Math.min(info.width(), info.height()) <= Math.min(width, height))) {
            consumer.accept(shown);
            return true;
        }
        finishCopy(null);
        synchronized (copyLock) {
            copyConsumer = consumer;
            smallCopy = shown;
        }
        player.setView(MAX_SIDE, MAX_SIDE, rotation, gray, blur);
        Timer timeout = new Timer(1500, e -> {
            if (finishCopy(consumer)) {
                updateView();
            }
        });
        timeout.setRepeats(false);
        timeout.start();
        return true;
    }

    /**
     * Gives the frame shown when a copy was asked, if a bigger one did not come yet.
     *
     * @param consumer
     *            who asked for it, or null for any.
     * @return if it was given.
     */
    private boolean finishCopy(Consumer<BufferedImage> consumer) {
        Consumer<BufferedImage> waiting;
        BufferedImage copy;
        synchronized (copyLock) {
            if (copyConsumer == null || (consumer != null && copyConsumer != consumer)) {
                return false;
            }
            waiting = copyConsumer;
            copy = smallCopy;
            copyConsumer = null;
            smallCopy = null;
        }
        waiting.accept(copy);
        return true;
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
        surface.requestFocusInWindow();
    }

    private void exitFullScreen() {
        if (fullScreenFrame != null) {
            fullScreenFrame.dispose();
            fullScreenFrame = null;
            fullScreenButton.setIcon(MediaIcon.FULL_SCREEN);
            add(content, BorderLayout.CENTER);
            revalidate();
            repaint();
            surface.requestFocusInWindow();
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
            setMessage(null, null);
        }
    }

    private void setMessage(String text, String details) {
        message = text;
        if (surface != null) {
            surface.setMessage(details == null ? text : text + "\n" + details);
        }
        timeLabel.setToolTipText(details);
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
                boolean first = info == null;
                info = newInfo;
                if (first && surface != null && !info.hasVideo()) {
                    surface.setIcon(MediaIcon.VOLUME);
                }
                // Told again if something of it changes, e.g. the sound failed
                updateControls();
            });
        }

        @Override
        public BufferedImage frame(BufferedImage image, double frameTime) {
            Consumer<BufferedImage> consumer = null;
            synchronized (copyLock) {
                if (copyConsumer != null && surface != null && isBiggerThanShown(image)) {
                    consumer = copyConsumer;
                    copyConsumer = null;
                    smallCopy = null;
                }
            }
            if (consumer != null) {
                Consumer<BufferedImage> copied = consumer;
                SwingUtilities.invokeLater(() -> {
                    copied.accept(image);
                    updateView();
                });
                // Used by the consumer
                return null;
            }
            return surface == null ? image : surface.setImage(image);
        }

        private boolean isBiggerThanShown(BufferedImage image) {
            Dimension shown = surface.getImageSize();
            return shown == null || image.getWidth() > shown.width || image.getHeight() > shown.height;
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
                if (changed) {
                    updateControls();
                    updateView();
                } else {
                    updateTime();
                }
            });
        }

        @Override
        public void failed(String details) {
            later(() -> {
                failed = true;
                state = State.PAUSED;
                if (surface != null) {
                    surface.setLastImage();
                }
                setWaiting(false);
                setMessage(Messages.getString("MediaPlayer.Failed"), details);
                updateControls();
            });
        }
    }
}
