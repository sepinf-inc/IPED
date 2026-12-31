package iped.viewers.components;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

import org.apache.tika.mime.MediaType;

import iped.data.IItem;
import iped.io.IStreamSource;
import iped.parsers.util.MetadataUtil;
import iped.utils.IconUtil;
import iped.viewers.api.MediaPlayer;
import iped.viewers.localization.Messages;

/**
 * A window that plays audio and video, read directly from the evidence: those
 * opened from other viewers, e.g. attached to the messages of a chat, and,
 * while it is open, the items selected. There is one, which is reused.
 */
public class MediaPlayerWindow implements MediaPlayerPanel.PlayerWindow {

    private final Window owner;
    private final Function<MediaPlayer.Listener, MediaPlayer> playerFactory;
    private final Consumer<IItem> externalOpener;
    private final UnaryOperator<IItem> copier;

    private JDialog dialog;
    private MediaPlayerPanel panel;
    // The last one opened in it, or null if it was closed
    private IItem current;
    // Set in the event dispatch thread
    private volatile boolean open;
    // Kept apart, as audio just needs the controls
    private Dimension videoSize = new Dimension(720, 520);
    private Dimension audioSize;
    private boolean video;

    /**
     * @param owner
     *            the window stays above it.
     * @param playerFactory
     *            creates the player.
     * @param externalOpener
     *            opens an item with an external program.
     * @param copier
     *            gives another object of an item of a viewer, as those are disposed
     *            when another one is shown, while the window may still play it.
     */
    public MediaPlayerWindow(Window owner, Function<MediaPlayer.Listener, MediaPlayer> playerFactory,
            Consumer<IItem> externalOpener, UnaryOperator<IItem> copier) {
        this.owner = owner;
        this.playerFactory = playerFactory;
        this.externalOpener = externalOpener;
        this.copier = copier;
    }

    /**
     * @return if an item is of audio or video.
     */
    public static boolean isMedia(IItem item) {
        return item != null && isMedia(item.getMediaType());
    }

    /**
     * @param type
     *            of an item, or null.
     */
    public static boolean isMedia(MediaType type) {
        return isAudio(type) || MetadataUtil.isVideoType(type);
    }

    private static boolean isAudio(MediaType type) {
        return type != null && "audio".equals(type.getType());
    }

    /**
     * Plays an item from its start, if it is of audio or video. Can be called from
     * any thread.
     *
     * @return false if it is not.
     */
    public boolean play(IItem item) {
        if (!isMedia(item)) {
            return false;
        }
        SwingUtilities.invokeLater(() -> show(item, 0, true));
        return true;
    }

    /**
     * Plays an item that a viewer had, from a time in seconds. Can be called from
     * any thread.
     */
    @Override
    public void play(IItem item, double from) {
        // Searched out of the event dispatch thread
        Thread thread = new Thread(() -> {
            IItem copy = copier.apply(item);
            SwingUtilities.invokeLater(() -> show(copy, from, true));
        }, "Media player window");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Shows an item selected, if the window is open: the player plays it if it
     * plays the items when they are selected. Can be called from any thread.
     */
    public void select(IItem item) {
        if (isMedia(item)) {
            SwingUtilities.invokeLater(() -> {
                if (open) {
                    show(item, 0, false);
                }
            });
        }
    }

    /**
     * @param play
     *            if it is played at once and the window is brought to the front,
     *            else the window is left where it is, not to take the focus from
     *            where the item was selected.
     */
    private void show(IItem item, double from, boolean play) {
        boolean isVideo = !isAudio(item.getMediaType());
        boolean first = dialog == null;
        if (first) {
            create();
        }
        panel.setVideoVisible(isVideo);
        if (dialog.isVisible()) {
            saveSize();
        }
        if (!dialog.isVisible() || video != isVideo) {
            video = isVideo;
            if (isVideo) {
                dialog.setSize(videoSize);
            } else if (audioSize != null) {
                dialog.setSize(audioSize);
            } else {
                dialog.pack();
                dialog.setSize(Math.max(480, dialog.getWidth()), dialog.getHeight());
            }
        }
        dialog.setTitle(item.getName() + " - " + Messages.getString("MediaPlayer.Title"));
        if (first) {
            dialog.setLocationRelativeTo(owner);
        }
        open = true;
        if (play || !dialog.isVisible()) {
            // Brings it to the front if it is shown
            dialog.setVisible(true);
            dialog.toFront();
        }
        if (!play || from > 0 || !isSame(item, current) || !panel.isStarting()) {
            // Else the first click of a slow double click already started it
            current = item;
            panel.setSource((IStreamSource) item, item.getName(), 0, () -> externalOpener.accept(item));
            if (play) {
                panel.play(from);
            }
        }
        if (play) {
            panel.requestFocusInWindow();
        }
    }

    private static boolean isSame(IItem a, IItem b) {
        return b != null && a.getId() == b.getId() && Objects.equals(a.getPath(), b.getPath());
    }

    private void saveSize() {
        if (video) {
            videoSize = dialog.getSize();
        } else {
            audioSize = dialog.getSize();
        }
    }

    private void create() {
        panel = new MediaPlayerPanel(playerFactory, true);
        panel.setWindow(this, true);
        dialog = new JDialog(owner);
        dialog.setIconImages(IconUtil.getIconImages("video", "/iped/app/ui"));
        dialog.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        dialog.getContentPane().add(panel, BorderLayout.CENTER);
        // With space for all the buttons
        dialog.setMinimumSize(new Dimension(350, 80));
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                closed();
            }
        });
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public void close() {
        if (dialog != null && dialog.isVisible()) {
            closed();
            dialog.setVisible(false);
        }
    }

    private void closed() {
        open = false;
        saveSize();
        current = null;
        panel.setSource(null, null, 0, null);
    }

    /**
     * Plays the last item opened, if the window is not closed, or pauses it. Must
     * be called from the event dispatch thread.
     */
    public void togglePlay() {
        if (dialog != null && dialog.isVisible()) {
            panel.togglePlay();
        }
    }

    /**
     * @return if the user is using the window.
     */
    public boolean isFocused() {
        return dialog != null && dialog.isVisible() && dialog.isFocused();
    }

    public void dispose() {
        SwingUtilities.invokeLater(() -> {
            open = false;
            if (dialog != null) {
                panel.dispose();
                dialog.dispose();
                dialog = null;
                panel = null;
            }
        });
    }
}
