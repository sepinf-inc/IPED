package iped.viewers.components;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

import iped.data.IItem;
import iped.io.IStreamSource;
import iped.parsers.util.MetadataUtil;
import iped.utils.IconUtil;
import iped.viewers.api.MediaPlayer;
import iped.viewers.localization.Messages;

/**
 * A window that plays audio and video opened from other viewers, e.g. those
 * attached to the messages of a chat, read directly from the evidence. There is
 * one, which is reused.
 */
public class MediaPlayerWindow {

    private final Window owner;
    private final Function<MediaPlayer.Listener, MediaPlayer> playerFactory;
    private final Consumer<IItem> externalOpener;

    private JDialog dialog;
    private MediaPlayerPanel panel;
    // Kept apart, as audio just needs the controls
    private Dimension videoSize = new Dimension(720, 520);
    private Dimension audioSize;
    private boolean video;
    private boolean gray;
    private boolean blur;

    /**
     * @param owner
     *            the window stays above it.
     * @param playerFactory
     *            creates the player.
     * @param externalOpener
     *            opens an item with an external program.
     */
    public MediaPlayerWindow(Window owner, Function<MediaPlayer.Listener, MediaPlayer> playerFactory,
            Consumer<IItem> externalOpener) {
        this.owner = owner;
        this.playerFactory = playerFactory;
        this.externalOpener = externalOpener;
    }

    /**
     * Plays an item, if it is of audio or video. Can be called from any thread.
     *
     * @return false if it is not.
     */
    public boolean play(IItem item) {
        if (!isAudio(item) && !MetadataUtil.isVideoType(item.getMediaType())) {
            return false;
        }
        tryToPlay(item);
        return true;
    }

    /**
     * Plays an item whatever its type is, e.g. raw video streams that were not
     * recognized. Can be called from any thread.
     */
    public void tryToPlay(IItem item) {
        boolean isVideo = !isAudio(item);
        SwingUtilities.invokeLater(() -> play(item, isVideo));
    }

    private static boolean isAudio(IItem item) {
        return item.getMediaType() != null && "audio".equals(item.getMediaType().getType());
    }

    private void play(IItem item, boolean isVideo) {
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
        dialog.setVisible(true);
        dialog.toFront();
        panel.setSource((IStreamSource) item, item.getName(), 0, () -> externalOpener.accept(item));
        panel.play(0);
        panel.requestFocusInWindow();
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
        panel.setFilters(gray, blur);
        dialog = new JDialog(owner);
        dialog.setIconImages(IconUtil.getIconImages("video", "/iped/app/ui"));
        dialog.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        dialog.getContentPane().add(panel, BorderLayout.CENTER);
        dialog.setMinimumSize(new Dimension(300, 80));
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                saveSize();
                panel.setSource(null, null, 0, null);
            }
        });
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
        return dialog != null && dialog.isVisible() && (dialog.isFocused() || panel.isInFocusedWindow());
    }

    /**
     * Shows the video without colors, or blurred.
     */
    public void setFilters(boolean gray, boolean blur) {
        SwingUtilities.invokeLater(() -> {
            this.gray = gray;
            this.blur = blur;
            if (panel != null) {
                panel.setFilters(gray, blur);
            }
        });
    }

    public void dispose() {
        SwingUtilities.invokeLater(() -> {
            if (dialog != null) {
                panel.dispose();
                dialog.dispose();
                dialog = null;
                panel = null;
            }
        });
    }
}
