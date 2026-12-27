package iped.app.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.mime.MediaType;

import bibliothek.extension.gui.dock.theme.eclipse.stack.EclipseTabPaneContent;
import bibliothek.gui.dock.common.CControl;
import bibliothek.gui.dock.common.DefaultSingleCDockable;
import bibliothek.gui.dock.common.action.CButton;
import bibliothek.gui.dock.common.mode.ExtendedMode;
import iped.app.ui.controls.CSelButton;
import iped.app.ui.viewers.AttachmentSearcherImpl;
import iped.app.ui.viewers.HexSearcherImpl;
import iped.app.ui.viewers.RtlHelpViewer;
import iped.app.ui.viewers.TextViewer;
import iped.data.IItem;
import iped.engine.config.AgeEstimationConfig;
import iped.engine.config.AIFiltersConfig;
import iped.engine.config.Configuration;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.FaceRecognitionConfig;
import iped.engine.data.SimpleFilterNode;
import iped.engine.localization.CategoryLocalization;
import iped.engine.preview.PreviewInputStreamFactory;
import iped.engine.task.index.IndexItem;
import iped.io.ISeekableInputStreamFactory;
import iped.io.IStreamSource;
import iped.io.URLUtil;
import iped.content.TikaManager;
import iped.properties.ExtraProperties;
import iped.utils.IOUtil;
import iped.utils.UiUtil;
import iped.viewers.ATextViewer;
import iped.viewers.AudioViewer;
import iped.viewers.CADViewer;
import iped.viewers.EmailViewer;
import iped.viewers.HexViewerPlus;
import iped.viewers.HtmlLinkViewer;
import iped.viewers.HtmlViewer;
import iped.viewers.IcePDFViewer;
import iped.viewers.ImageViewer;
import iped.viewers.LibreOfficeViewer;
import iped.viewers.LibreOfficeViewer.NotSupported32BitPlatformExcepion;
import iped.viewers.MetadataViewer;
import iped.viewers.MsgViewer;
import iped.viewers.MultiViewer;
import iped.viewers.ReferencedFileViewer;
import iped.viewers.SummaryViewer;
import iped.viewers.TiffViewer;
import iped.viewers.VideoViewer;
import iped.viewers.api.AbstractViewer;
import iped.viewers.api.MediaPlayer;
import iped.viewers.api.MessageNavigator;
import iped.viewers.components.HitsTable;
import iped.viewers.components.MediaPlayerPanel;
import iped.viewers.components.MediaPlayerWindow;
import iped.viewers.mplayer.MPlayerClient;
import iped.viewers.mplayer.MPlayerSetup;
import iped.viewers.util.LibreOfficeFinder;

/**
 * Central controller for all viewers. To add a new viewer it should be added in
 * createViewers() method.
 * 
 * @author Wladimir
 */
public class ViewerController {
    private final List<AbstractViewer> viewers = new ArrayList<>();
    private final ATextViewer textViewer;
    private final MetadataViewer metadataViewer;
    private final HtmlLinkViewer linkViewer;
    private final MultiViewer viewersRepository;
    // Null if audio and video can't be played
    private final MediaPlayerWindow playerWindow;
    private final Map<AbstractViewer, DefaultSingleCDockable> dockPerViewer = new HashMap<>();
    private final Set<AbstractViewer> updatedViewers = new HashSet<>();
    private LibreOfficeViewer officeViewer;
    private IStreamSource file;
    private IStreamSource viewFile;
    private String contentType;
    private String viewType;
    private Set<String> highlightTerms;
    private boolean init;
    private boolean isFixed;
    private final Object lock = new Object();
    // The item shown of the last one selected, with its id in the index (-1 if it
    // is not one, e.g. the help), and the one to be played from its start when it
    // is shown, or that was asked to be played in the window of the media player.
    // Guarded by playLock
    private IStreamSource shownFile;
    private int shownDoc = -1;
    private int playWhenShown = -1;
    private int playedInWindow = -1;
    // Number of the last selection: one before it, maybe of the same item, may still
    // be loaded
    private int selection;
    private final Object playLock = new Object();
    // Counts the items opened in the window of the media player, in the event
    // dispatch thread, as only the last one is played
    private volatile int windowRequests;

    public ViewerController() {
        Window owner = App.get();

        // These viewers will have their own docking frame
        viewers.add(new HexViewerPlus(owner, new HexSearcherImpl()));
        viewers.add(textViewer = new TextViewer());
        viewers.add(metadataViewer = new MetadataViewer() {
            @Override
            public boolean isFixed() {
                return isFixed;
            }

            @Override
            public boolean isNumeric(String field) {
                return IndexItem.isNumeric(field);
            }

            @Override
            protected String getLocalizedCategory(String category) {
                return CategoryLocalization.getInstance().getLocalizedCategory(category);
            }
        });
        SummaryViewer summaryViewer = new SummaryViewer();
        summaryViewer.setMessageNavigator(new MessageNavigator() {
            @Override
            public void navigateToMessage(String messageId) {
                ViewerController.this.navigateToMessage(messageId);
            }
        });
        summaryViewer.setAnalysisLevels(loadAnalysisLevels());
        viewers.add(summaryViewer);
        viewers.add(viewersRepository = new MultiViewer());

        // These are content-specific viewers (inside a single ViewersRepository)
        viewersRepository.addViewer(new ImageViewer());
        viewersRepository.addViewer(new CADViewer());
        viewersRepository.addViewer(new HtmlViewer());
        if (UiUtil.isRightToLeft()) {
            viewersRepository.addViewer(new RtlHelpViewer());
        }
        EmailViewer emailViewer = new EmailViewer(new AttachmentSearcherImpl());
        viewersRepository.addViewer(emailViewer);
        viewersRepository.addViewer(new MsgViewer());
        linkViewer = new HtmlLinkViewer(new AttachmentSearcherImpl(), new MessageSelectorImpl());
        viewersRepository.addViewer(linkViewer);
        viewersRepository.addViewer(new IcePDFViewer());
        viewersRepository.addViewer(new TiffViewer());
        MPlayerSetup mplayer = MPlayerSetup.find(new File(Configuration.getInstance().appRoot));
        if (mplayer != null) {
            Function<MediaPlayer.Listener, MediaPlayer> players = listener -> new MPlayerClient(mplayer, listener);
            MediaPlayerPanel.setContentCheck(ViewerController::hasContent);
            playerWindow = new MediaPlayerWindow(owner, players, ExternalFileOpen::open, this::copyOf);
            // Before the one of audio: some types of audio are children of types of video
            viewersRepository.addViewer(new VideoViewer(players, ExternalFileOpen::open, playerWindow));
            viewersRepository.addViewer(
                    new AudioViewer(new AttachmentSearcherImpl(), players, ExternalFileOpen::open, playerWindow));
            linkViewer.setMediaOpener(playerWindow::play);
            emailViewer.setMediaOpener(playerWindow::play);
        } else {
            playerWindow = null;
            viewersRepository.addViewer(new AudioViewer(new AttachmentSearcherImpl()));
        }
        viewersRepository.addViewer(new ReferencedFileViewer(viewersRepository, new AttachmentSearcherImpl(), () -> {
            changeToViewer(metadataViewer);
        }));

        new Thread() {
            public void run() {
                try {
                    for (AbstractViewer viewer : viewers) {
                        viewer.init();
                    }

                    // LibreOffice viewer initialization
                    URI jarUri = URLUtil.getURL(LibreOfficeViewer.class).toURI();
                    File moduledir = new File(jarUri).getParentFile().getParentFile();
                    LibreOfficeFinder loFinder = new LibreOfficeFinder(moduledir);
                    final String pathLO = loFinder.getLOPath(false);
                    if (pathLO != null) {
                        SwingUtilities.invokeAndWait(new Runnable() {
                            @Override
                            public void run() {
                                String nativeLibFolder = new File(moduledir, "lib/nativeview").getAbsolutePath();
                                officeViewer = new LibreOfficeViewer(nativeLibFolder, pathLO); // $NON-NLS-1$
                                viewersRepository.addViewer(officeViewer);
                            }
                        });
                        officeViewer.init();
                    }

                } catch (NotSupported32BitPlatformExcepion e) {
                    JOptionPane.showMessageDialog(null, Messages.getString("ViewerController.OfficeViewerUnSupported")); //$NON-NLS-1$
                    viewersRepository.removeViewer(officeViewer);
                } catch (Throwable e) {
                    // catches NoClassDefFoundError on Linux if libreoffice-java is not installed
                    // and if debugging UI: custom class loader is not used to load libreoffice jars
                    e.printStackTrace();
                } finally {
                    synchronized (lock) {
                        init = true;
                        lock.notifyAll();
                    }
                }
            }
        }.start();
    }

    public void setFixed(boolean isFixed) {
        this.isFixed = isFixed;
    }

    public void put(AbstractViewer viewer, DefaultSingleCDockable viewerDock) {
        dockPerViewer.put(viewer, viewerDock);
    }

    public List<AbstractViewer> getViewers() {
        return Collections.unmodifiableList(viewers);
    }

    public void setHitsTableInTextViewer(HitsTable hitsTable) {
        textViewer.setHitsTable(hitsTable);
    }

    public ATextViewer getTextViewer() {
        return textViewer;
    }

    public MultiViewer getMultiViewer() {
        return viewersRepository;
    }

    /**
     * @return if audio and video can be played.
     */
    public boolean hasMediaPlayer() {
        return playerWindow != null;
    }

    /**
     * Plays an item of audio or video from its start: in the window of the media
     * player if it is open, else in the preview, where it is shown, or is going to
     * be, as it was selected. Must be called from the event dispatch thread.
     *
     * @param docId
     *            of the item in the index.
     * @return false if it is not of audio or video, or they can't be played.
     */
    public boolean playMedia(int docId) {
        if (playerWindow == null || docId < 0 || !MediaPlayerWindow.isMedia(getMediaType(docId))) {
            return false;
        }
        if (playerWindow.isOpen() || !canShow(viewersRepository)) {
            // Not here: loading an item may have to wait for another thread that is
            // loading one, which may wait for this one to ask where the evidence is
            int request = ++windowRequests;
            synchronized (playLock) {
                playedInWindow = docId;
            }
            Thread thread = new Thread(() -> {
                IItem item = App.get().appCase.getItemByLuceneID(docId);
                if (request == windowRequests) {
                    playerWindow.play(item);
                }
            }, "Media item loader");
            thread.setDaemon(true);
            thread.start();
            return true;
        }
        IStreamSource shown;
        synchronized (playLock) {
            shown = shownDoc == docId ? shownFile : null;
            playWhenShown = shown == null ? docId : -1;
        }
        if (shown == null && App.get().getLastSelectedDoc() != docId) {
            // It was already selected in one of the tables of related items, and one of
            // another table was shown after it: nothing else is going to show it
            new FileProcessor(docId, false).execute();
        }
        if (!viewersRepository.getPanel().isShowing()) {
            // Another tab is in front: the item was already selected, or the viewers
            // are fixed
            changeToViewer(viewersRepository);
        }
        if (shown != null) {
            // After the viewers were given it
            viewersRepository.playFromStart(shown);
        }
        return true;
    }

    /**
     * @return the type of an item, as it is in the index, or null.
     */
    private static MediaType getMediaType(int docId) {
        try {
            String type = App.get().appCase.storedFields().document(docId, Set.of(IndexItem.CONTENTTYPE))
                    .get(IndexItem.CONTENTTYPE);
            return type == null ? null : MediaType.parse(type);
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    /**
     * @return if an item has its content, and not nothing, or just the image with its
     *         frames, in place of it, as in the reports with only the thumbs.
     */
    public static boolean hasContent(IItem item) {
        ISeekableInputStreamFactory factory = item.getInputStreamFactory();
        if (factory == null || factory instanceof PreviewInputStreamFactory) {
            return false;
        }
        File file = IOUtil.getFile(item);
        return file == null || !file.equals(item.getViewFile());
    }

    /**
     * The items of a case and of its reports have the same evidences, but their ids
     * are of other items there.
     *
     * @return if two objects are of the same item, with its content in the same
     *         place.
     */
    static boolean isSameItem(IItem a, IItem b) {
        return a.getId() == b.getId() && Objects.equals(a.getPath(), b.getPath())
                && Objects.equals(a.getIdInDataSource(), b.getIdInDataSource())
                && Objects.equals(getDataSourceURI(a), getDataSourceURI(b));
    }

    private static URI getDataSourceURI(IItem item) {
        ISeekableInputStreamFactory factory = item.getInputStreamFactory();
        return factory == null ? null : factory.getDataSourceURI();
    }

    /**
     * @return if a viewer is shown, or is going to be brought to the front when an
     *         item of its types is selected.
     */
    private boolean canShow(AbstractViewer viewer) {
        if (viewer.getPanel().isShowing()) {
            return true;
        }
        DefaultSingleCDockable dock = dockPerViewer.get(viewer);
        return dock != null && !dock.getExtendedMode().equals(ExtendedMode.MINIMIZED) && isContainerVisibleTab(dock);
    }

    /**
     * @return another object of an item of the viewers, which dispose of theirs
     *         when they show another one, while the window of the media player may
     *         still play it.
     */
    private IItem copyOf(IItem item) {
        int doc;
        synchronized (playLock) {
            doc = item == shownFile ? shownDoc : -1;
        }
        try {
            if (doc >= 0) {
                return App.get().appCase.getItemByLuceneID(doc);
            }
            if (item.getDataSource() != null) {
                // A case and its reports may be opened together
                for (IItem copy : new AttachmentSearcherImpl().getItems(IndexItem.ID + ":" + item.getId() + " && "
                        + IndexItem.EVIDENCE_UUID + ":" + item.getDataSource().getUUID())) {
                    if (isSameItem(copy, item)) {
                        return copy;
                    }
                }
            }
        } catch (RuntimeException e) {
            e.printStackTrace();
        }
        return item;
    }

    /**
     * Plays the audio or video being shown, or the one in the window of the media
     * player, or pauses it.
     */
    public void togglePlay() {
        // The window plays the items selected while it is open, unless the user
        // played one in the preview after it
        if (playerWindow != null && playerWindow.isOpen()
                && (playerWindow.isFocused() || !viewersRepository.isLastPlayed())) {
            playerWindow.togglePlay();
        } else {
            viewersRepository.togglePlay();
        }
    }

    public HtmlLinkViewer getHtmlLinkViewer() {
        return linkViewer;
    }

    private void navigateToMessage(String messageId) {
        if (messageId == null || messageId.isBlank() || file == null || contentType == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            boolean loaded;
            synchronized (updatedViewers) {
                loaded = updatedViewers.contains(viewersRepository);
            }
            if (!loaded) {
                // load it as when the preview is shown, so it is not loaded again by changeToViewer()
                linkViewer.setElementIDToScroll(messageId);
                loadInViewer(viewersRepository);
            } else if (viewersRepository.getCurrentViewer() == linkViewer) {
                // the chat is already in the preview (or being loaded): just scroll, as
                // loading large chats again takes a while
                linkViewer.scrollToElementID(messageId);
            } else {
                linkViewer.setElementIDToScroll(messageId);
                viewersRepository.loadFile(file, contentType, highlightTerms);
            }
            changeToViewer(viewersRepository);
        });
    }

    private List<SummaryViewer.AnalysisLevel> loadAnalysisLevels() {
        Map<String, Integer> thresholds = new HashMap<>();
        ConfigurationManager configManager = ConfigurationManager.get();
        AIFiltersConfig config = configManager == null ? null : configManager.findObject(AIFiltersConfig.class);
        if (config != null) {
            SimpleFilterNode analysisNode = findAnalysisNode(config.getRootAIFilter());
            if (analysisNode != null) {
                for (SimpleFilterNode child : analysisNode.getChildren()) {
                    Integer minimumScore = parseMinimumScore(child.getValue());
                    if (minimumScore != null) {
                        thresholds.put(child.getFullName(), minimumScore);
                    }
                }
            }
        }
        thresholds.putIfAbsent("Analysis.Very High", 800);
        thresholds.putIfAbsent("Analysis.High", 600);
        thresholds.putIfAbsent("Analysis.Medium", 300);
        thresholds.putIfAbsent("Analysis.Low", 150);
        thresholds.putIfAbsent("Analysis.Very Low", Integer.MIN_VALUE);

        List<SummaryViewer.AnalysisLevel> levels = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : thresholds.entrySet()) {
            levels.add(new SummaryViewer.AnalysisLevel(entry.getValue(), entry.getKey()));
        }
        levels.sort((a, b) -> Integer.compare(b.getMinimumScore(), a.getMinimumScore()));
        return levels;
    }

    private SimpleFilterNode findAnalysisNode(SimpleFilterNode node) {
        if (node == null) {
            return null;
        }
        if ("Analysis.Analyzed Chats".equals(node.getFullName())) {
            return node;
        }
        for (SimpleFilterNode child : node.getChildren()) {
            SimpleFilterNode found = findAnalysisNode(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private Integer parseMinimumScore(String range) {
        if (range == null) {
            return null;
        }
        String trimmedRange = range.trim();
        if (!trimmedRange.startsWith("[") || !trimmedRange.endsWith("]")) {
            return null;
        }
        String body = trimmedRange.substring(1, trimmedRange.length() - 1).trim();
        int separator = body.indexOf(" TO ");
        if (separator < 0) {
            return null;
        }
        String lowerBound = body.substring(0, separator).trim();
        if ("*".equals(lowerBound)) {
            return Integer.MIN_VALUE;
        }
        try {
            return Integer.valueOf(lowerBound);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public void dispose() {
        itemSelected(-1);
        while (!viewers.isEmpty()) {
            AbstractViewer viewer = viewers.remove(viewers.size() - 1);
            viewer.dispose();
        }
        if (playerWindow != null) {
            playerWindow.dispose();
        }
    }

    public void clear() {
        itemSelected(-1);
        loadFile(null, null, null, null);
    }

    /**
     * Another item is going to be shown, or none: the object of the last one is not
     * used by the viewers anymore, even if the same item is selected again.
     *
     * @param docId
     *            of the item in the index, or -1 if it is not one.
     * @return the number of this selection.
     */
    int itemSelected(int docId) {
        synchronized (playLock) {
            shownFile = null;
            shownDoc = -1;
            // What was asked for another one is not wanted anymore
            playWhenShown = playWhenShown == docId ? docId : -1;
            playedInWindow = playedInWindow == docId ? docId : -1;
            return ++selection;
        }
    }

    /**
     * @param number
     *            of a selection, see {@link #itemSelected}.
     * @return if nothing else was selected after it, nor the selection was cleared.
     */
    boolean isSelected(int number) {
        synchronized (playLock) {
            return number == selection;
        }
    }

    public void validateViewers() {
        for (AbstractViewer viewer : viewers) {
            validateViewer(viewer);
        }
    }

    public boolean validateViewer(AbstractViewer viewer) {
        if (viewer.equals(viewersRepository)) {
            if (viewersRepository.getPanel().isShowing()) {
                if (officeViewer != null && viewersRepository.getCurrentViewer() != null && viewersRepository.getCurrentViewer().equals(officeViewer)) {
                    new Thread() {
                        public void run() {
                            officeViewer.constructLOFrame();
                            officeViewer.reloadLastFile(true);
                        }
                    }.start();
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isInitialized() {
        synchronized (lock) {
            return init;
        }
    }

    /**
     * Waits until the viewers are ready, which takes some seconds after the window is
     * opened. Must not be called from the event dispatch thread.
     */
    void awaitInitialized() throws InterruptedException {
        synchronized (lock) {
            while (!init) {
                lock.wait();
            }
        }
    }

    public void reload() {
        boolean currFixed = isFixed;
        isFixed = true;
        loadFile(this.file, this.viewFile, this.contentType, this.highlightTerms);
        isFixed = currFixed;
    }

    /**
     * Shows an item selected.
     *
     * @param docId
     *            of the item in the index, or -1 if it is not one, e.g. the help.
     * @param number
     *            of its selection, see {@link #itemSelected}.
     * @return false if it was not shown because the viewers are not ready yet.
     */
    public boolean loadFile(int docId, int number, IStreamSource file, IStreamSource viewFile, String contentType,
            Set<String> highlightTerms) {
        if (!isInitialized()) {
            return false;
        }
        loadFile(file, viewFile, contentType, highlightTerms);
        boolean play;
        boolean inWindow;
        synchronized (playLock) {
            if (number != selection) {
                // There is a newer one, maybe of the same item: that is the one to be played
                return true;
            }
            // After the viewers were given it
            shownFile = file;
            shownDoc = docId;
            play = docId >= 0 && playWhenShown == docId;
            playWhenShown = -1;
            inWindow = docId >= 0 && playedInWindow == docId;
            playedInWindow = -1;
        }
        if (play) {
            viewersRepository.playFromStart(file);
        } else if (docId >= 0 && !inWindow && playerWindow != null && playerWindow.isOpen()
                && MediaPlayerPanel.isAutoPlay() && file instanceof IItem
                && MediaPlayerWindow.isMedia((IItem) file)) {
            // Played in the window, with an item of its own: this one is disposed when
            // another is selected
            playerWindow.select(App.get().appCase.getItemByLuceneID(docId));
        }
        return true;
    }

    public void loadFile(IStreamSource file, IStreamSource viewFile, String contentType, Set<String> highlightTerms) {
        if (!isInitialized()) {
            return;
        }
        this.file = file;
        this.viewFile = viewFile;
        this.contentType = contentType;
        this.viewType = null;
        this.highlightTerms = highlightTerms;
        synchronized (updatedViewers) {
            updatedViewers.clear();
        }
        AbstractViewer requested = null;
        if (file != null && !isFixed) {
            updateViewType();
            AbstractViewer bestViewer = getBestViewer(viewType);
            if (!bestViewer.getPanel().isShowing()) {
                DefaultSingleCDockable viewerDock = dockPerViewer.get(bestViewer);
                if (!viewerDock.getExtendedMode().equals(ExtendedMode.MINIMIZED) && isContainerVisibleTab(viewerDock)) {
                    if (viewerDock != null) {
                        bestViewer.loadFile(null);
                        Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                        viewerDock.toFront();
                        requested = bestViewer;
                        if (focus != null) {
                            focus.requestFocusInWindow();
                        }
                    }
                }
            }
        }
        for (AbstractViewer viewer : viewers) {
            if (!viewer.equals(requested)) {
                updateViewer(viewer, true, false);
            }
        }
    }

    private boolean isContainerVisibleTab(DefaultSingleCDockable dock) {
        Container cont = dock.getContentPane();
        if (cont != null) {
            Container parent;
            while ((parent = cont.getParent()) != null) {
                if (parent instanceof EclipseTabPaneContent) {
                    return parent.isShowing();
                }
                cont = parent;
            }
        }
        return false;
    }

    public void changeToViewer(AbstractViewer viewer) {
        DefaultSingleCDockable viewerDock = dockPerViewer.get(viewer);
        if (viewerDock != null) {
            Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            viewerDock.toFront();
            if (focus != null) {
                focus.requestFocusInWindow();
            }
        }
    }

    public boolean hasHits() {
        return highlightTerms != null && !highlightTerms.isEmpty();
    }

    public void updateViewer(AbstractViewer viewer, boolean clean, boolean forceLoad) {
        if (viewer.getPanel().isShowing() || (viewer.equals(textViewer) && hasHits()) || forceLoad) {
            if (isInitialized())
                loadInViewer(viewer);
            DefaultSingleCDockable dock = dockPerViewer.get(viewer);
            if (dock != null) {
                boolean hitsEnabled = viewFile != null && ((hasHits() && viewer.getHitsSupported() == 0) || (viewer.getHitsSupported() == 1));

                ((CButton) dock.getAction("prevHit")).setEnabled(hitsEnabled);
                ((CButton) dock.getAction("nextHit")).setEnabled(hitsEnabled);

                int toolbarSupport = viewer.getToolbarSupported();
                if (toolbarSupport >= 0) {
                    CSelButton butToolbar = (CSelButton) dock.getAction("toolbar");
                    butToolbar.setEnabled(toolbarSupport == 1);
                    butToolbar.setSelected(toolbarSupport == 1 && viewer.isToolbarVisible());
                }

                CButton butSearch = (CButton) dock.getAction("searchInViewer");
                if (butSearch != null) {
                    butSearch.setEnabled(viewer.isSearchSupported());
                }
            }
        } else {
            if (clean) {
                if (isInitialized())
                    viewer.loadFile(null);
            }
        }
    }

    private void loadInViewer(AbstractViewer viewer) {
        synchronized (updatedViewers) {
            if (!updatedViewers.add(viewer))
                return;
        }
        if (viewFile == null) {
            viewer.loadFile(null);
        } else {
            if (viewer.equals(viewersRepository)) {
                updateViewType();
                if (viewer.isSupportedType(viewType, true)) {
                    viewer.loadFile(viewersRepository.needsOriginal(contentType) ? file : viewFile, viewType,
                            highlightTerms);
                } else {
                    viewer.loadFile(null);
                }
            } else {
                if (viewer.isSupportedType(contentType, true)) {
                    viewer.loadFile(file, contentType, highlightTerms);
                } else {
                    viewer.loadFile(null);
                }
            }
        }
    }

    private void updateViewType() {
        if (viewType != null)
            return;
        if (!file.equals(viewFile) && !viewersRepository.needsOriginal(contentType)) {
            try {
                try (TikaInputStream stream = TikaInputStream.get(viewFile.getSeekableInputStream())) {
                    viewType = TikaManager.getTika().detect(stream);
                }
                return;
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        viewType = contentType;
    }

    private AbstractViewer getBestViewer(String contentType) {
        AbstractViewer result = null;
        for (AbstractViewer viewer : viewers) {

            // Never make Summary the default tab
            if (viewer instanceof SummaryViewer) continue;

            if (viewer.isSupportedType(contentType, true)) {
                if (viewer instanceof MetadataViewer) {
                    if (((MetadataViewer) viewer).isMetadataEntry(contentType)) {
                        result = viewer;
                    }
                } else
                    result = viewer;
            }
        }
        return result;
    }

    public void notifyAppLoaded() {

        boolean faceRecognitionEnabled = Optional
                .ofNullable(ConfigurationManager.get())
                .map(cm -> cm.getEnableTaskConfigurable(FaceRecognitionConfig.enableParam))
                .map(e -> e.isEnabled())
                .orElse(false);
        boolean hasFaceRecognitionInIndex = App.get().appCase.getLeafReader().getFieldInfos().fieldInfo(ExtraProperties.FACE_COUNT) != null;
        boolean enableHighlightFacesButton = faceRecognitionEnabled || hasFaceRecognitionInIndex;

        boolean ageEstimationEnabled = Optional
                .ofNullable(ConfigurationManager.get())
                .map(cm -> cm.getEnableTaskConfigurable(AgeEstimationConfig.enableParam))
                .map(e -> e.isEnabled())
                .orElse(false);
        boolean hasAgeEstimationInIndex = App.get().appCase.getLeafReader().getFieldInfos().fieldInfo(ExtraProperties.FACE_AGE_LABELS) != null;
        boolean enableAgeEstimationCombo = ageEstimationEnabled || hasAgeEstimationInIndex;

        viewersRepository
                .getViewerList()
                .stream()
                .filter(ImageViewer.class::isInstance)
                .map(ImageViewer.class::cast)
                .forEach(viewer -> {
                    viewer.setEnableHighlightFacesButton(enableHighlightFacesButton);
                    viewer.setEnableAgeEstimationCombo(enableAgeEstimationCombo);
                });
        viewersRepository
                .getViewerList()
                .stream()
                .filter(VideoViewer.class::isInstance)
                .map(VideoViewer.class::cast)
                .forEach(viewer -> {
                    viewer.setEnableHighlightFacesButton(enableHighlightFacesButton);
                    viewer.setEnableAgeEstimationCombo(enableAgeEstimationCombo);
                });

        // Remove Summary viewer and dock if no summary was found.
        boolean hasSummaryInIndex = App.get().appCase.getLeafReader().getFieldInfos()
                .fieldInfo(ExtraProperties.SUMMARY) != null;
        if (!hasSummaryInIndex) {
            for (int i = 0; i < viewers.size(); i++) {
                AbstractViewer viewer = viewers.get(i);
                if (viewer instanceof SummaryViewer) {
                    DefaultSingleCDockable dock = dockPerViewer.remove(viewer);
                    viewers.remove(i);
                    if (dock != null) {
                        CControl cControl = dock.getControl();
                        if (cControl != null) {
                            cControl.removeDockable(dock);
                        }
                    }
                    break;
                }
            }
        }
    }
}
