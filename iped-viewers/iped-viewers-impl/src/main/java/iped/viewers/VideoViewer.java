package iped.viewers;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.Transferable;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.swing.SwingUtilities;

import iped.data.IItem;
import iped.data.IItemReader;
import iped.io.IStreamSource;
import iped.parsers.util.MetadataUtil;
import iped.properties.ExtraProperties;
import iped.utils.FileContentSource;
import iped.utils.PreviewStreamSource;
import iped.viewers.api.AbstractViewer;
import iped.viewers.api.MediaPlayer;
import iped.viewers.components.MediaPlayerPanel;

/**
 * Viewer of videos: shows the image with their frames, made when they were
 * processed, if there is one, and plays them in its place, read directly from
 * the evidence, without temporary files.
 */
public class VideoViewer extends AbstractViewer {

    private final FramesViewer framesViewer = new FramesViewer();
    private final MediaPlayerPanel playerPanel;
    private final Consumer<IItem> externalOpener;
    // Told when the user changes the filters here
    private BiConsumer<Boolean, Boolean> filterListener;

    // Changes with the item, to ignore what is done late about another one
    private volatile Object current;

    // Of the last frame copied
    private FrameCopier lastCopier;

    /**
     * Viewer of the image with the frames. Its filters are also those of the video:
     * one that must not be seen as it is must not be when it is played either.
     */
    private final class FramesViewer extends ImageViewer {

        // The video: the faces found in its frames are kept in it
        private volatile IItemReader item;

        FramesViewer() {
            imagePanel.addImageMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getButton() == MouseEvent.BUTTON1 && e.getClickCount() == 2) {
                        // As it was before the clicks
                        imagePanel.fitToWindow();
                        playerPanel.play(0);
                    }
                }
            });
        }

        @Override
        protected void cleanState(boolean cleanRotation) {
            super.cleanState(cleanRotation);
            // Called first when an image is loaded: the frames are not an item
            IItemReader video = item;
            if (video != null) {
                loadFacesAttributes(video);
            }
        }

        @Override
        public void setGrayFilter(boolean enableGray) {
            updatePlayer();
            super.setGrayFilter(enableGray);
        }

        @Override
        public void setBlurFilter(boolean enableBlur) {
            updatePlayer();
            super.setBlurFilter(enableBlur);
        }

        /**
         * Gives the player the filters that are being set. Asked before them, as it must
         * get them even if the image fails.
         */
        private void updatePlayer() {
            SwingUtilities.invokeLater(() -> MediaPlayerPanel.setFilters(applyGrayScale, applyBlurFilter));
        }
    }

    /**
     * @param playerFactory
     *            creates the player.
     * @param externalOpener
     *            opens an item with an external program.
     * @param window
     *            where the items can be played instead, or null.
     */
    public VideoViewer(Function<MediaPlayer.Listener, MediaPlayer> playerFactory, Consumer<IItem> externalOpener,
            MediaPlayerPanel.PlayerWindow window) {
        super(new BorderLayout());
        this.externalOpener = externalOpener;
        playerPanel = new MediaPlayerPanel(playerFactory, true);
        playerPanel.setWindow(window, false);
        playerPanel.setIdleComponent(framesViewer.getPanel());
        playerPanel.setFilterListener(this::filtersChanged);
        getPanel().add(playerPanel, BorderLayout.CENTER);
    }

    @Override
    public String getName() {
        return "Video";
    }

    @Override
    public boolean isSupportedType(String contentType) {
        return MetadataUtil.isVideoType(contentType);
    }

    /**
     * Pictures may be of a child of a type of video, as those of Canon cameras, CR3,
     * which have the structure of QuickTime.
     */
    @Override
    public boolean isSupportedType(String contentType, boolean testParentTypes) {
        return !contentType.startsWith("image/") && super.isSupportedType(contentType, testParentTypes);
    }

    @Override
    public boolean needsOriginal() {
        return true;
    }

    @Override
    public void init() {
        framesViewer.init();
    }

    @Override
    public void dispose() {
        SwingUtilities.invokeLater(playerPanel::dispose);
        framesViewer.dispose();
    }

    @Override
    public void loadFile(IStreamSource content, Set<String> highlightTerms) {
        Object token = new Object();
        current = token;
        IStreamSource frames = getFrames(content);
        framesViewer.item = frames != null && content instanceof IItemReader ? (IItemReader) content : null;
        SwingUtilities.invokeLater(() -> {
            if (current == token) {
                setSource(playerPanel, content, externalOpener);
                if (frames == null) {
                    playerPanel.showFirstFrame();
                }
            }
        });
        framesViewer.loadFile(frames, highlightTerms);
    }

    /**
     * Gives an item to a player.
     */
    static void setSource(MediaPlayerPanel panel, IStreamSource content, Consumer<IItem> externalOpener) {
        if (content instanceof IItem) {
            IItem item = (IItem) content;
            panel.setSource(item, item.getName(), getDuration(item), () -> externalOpener.accept(item));
        } else {
            panel.setSource(content, "", 0, null);
        }
    }

    /**
     * @return the duration of an audio or video that its metadata tells, in
     *         seconds, or 0.
     */
    private static double getDuration(IItem item) {
        for (String prefix : new String[] { ExtraProperties.VIDEO_META_PREFIX, ExtraProperties.AUDIO_META_PREFIX }) {
            String duration = item.getMetadata() == null ? null : item.getMetadata().get(prefix + "xmpDM:duration");
            if (duration != null) {
                try {
                    return Double.parseDouble(duration.trim());
                } catch (NumberFormatException e) {
                    // Known when it is played
                }
            }
        }
        return 0;
    }

    /**
     * @return the image with the frames of a video, or null if it has none.
     */
    private static IStreamSource getFrames(IStreamSource content) {
        if (content instanceof IItem) {
            IItem item = (IItem) content;
            if (item.getViewFile() != null) {
                return new FileContentSource(item.getViewFile());
            }
            if (item.hasPreview()) {
                return new PreviewStreamSource(item);
            }
        }
        return null;
    }

    /**
     * @see ImageViewer#setFilterListener(BiConsumer)
     */
    void setFilterListener(BiConsumer<Boolean, Boolean> listener) {
        filterListener = listener;
        framesViewer.setFilterListener(listener);
    }

    /**
     * The filters were changed in one of the players.
     */
    private void filtersChanged(boolean gray, boolean blur) {
        if (filterListener != null) {
            filterListener.accept(gray, blur);
        }
        setFilters(gray, blur);
    }

    /**
     * Sets the filters that changed.
     */
    void setFilters(boolean gray, boolean blur) {
        framesViewer.setFilters(gray, blur);
    }

    public void setBlurFilter(boolean enableBlur) {
        framesViewer.setBlurFilter(enableBlur);
    }

    /**
     * As in the viewer of images, for the faces found in the frames.
     */
    public void setEnableHighlightFacesButton(boolean enable) {
        framesViewer.setEnableHighlightFacesButton(enable);
    }

    public void setEnableAgeEstimationCombo(boolean enable) {
        framesViewer.setEnableAgeEstimationCombo(enable);
    }

    public void setGrayFilter(boolean enableGray) {
        framesViewer.setGrayFilter(enableGray);
    }

    /**
     * @return if the last audio or video played, in any player, is the current one.
     */
    public boolean isLastPlayed() {
        return playerPanel.isLastPlayed();
    }

    /**
     * Plays the current video, or pauses it.
     */
    public void togglePlay() {
        playerPanel.togglePlay();
    }

    /**
     * Plays an item from its start, now if it is in the viewer, else when it is
     * loaded, if it is the next one.
     */
    public void playFromStart(IStreamSource content) {
        SwingUtilities.invokeLater(() -> playerPanel.playFromStart(content));
    }

    @Override
    public void copyScreen() {
        lastCopier = new FrameCopier();
        if (!playerPanel.copyFrame(lastCopier)) {
            framesViewer.copyScreen();
        }
    }

    /**
     * Puts in the clipboard the images of a frame, each one in the place of the one
     * before it if nothing else was copied meanwhile.
     */
    private final class FrameCopier implements Consumer<BufferedImage>, ClipboardOwner {

        private boolean replaced;

        @Override
        public void accept(BufferedImage frame) {
            // If another frame was just copied, that this one was replaced may be told
            // later than now
            if (!replaced && this == lastCopier) {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new TransferableImage(frame), this);
            }
        }

        @Override
        public void lostOwnership(Clipboard clipboard, Transferable contents) {
            replaced = true;
        }
    }

    @Override
    protected void copyScreen(Component component) {
        copyScreen();
    }

    @Override
    public void scrollToNextHit(boolean forward) {
    }

    @Override
    public int getHitsSupported() {
        return -1;
    }

    @Override
    public int getToolbarSupported() {
        return framesViewer.getToolbarSupported();
    }

    @Override
    public boolean isToolbarVisible() {
        return framesViewer.isToolbarVisible();
    }

    @Override
    public void setToolbarVisible(boolean isVisible) {
        framesViewer.setToolbarVisible(isVisible);
    }
}
