package iped.viewers;

import java.awt.BorderLayout;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Image;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.ResourceBundle;
import java.util.Set;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;

import org.icepdf.core.pobjects.Catalog;
import org.icepdf.core.pobjects.Document;
import org.icepdf.core.pobjects.Page;
import org.icepdf.core.pobjects.PageTree;
import org.icepdf.core.search.DocumentSearchController;
import org.icepdf.core.util.GraphicsRenderingHints;
import org.icepdf.ri.common.SwingController;
import org.icepdf.ri.common.SwingViewBuilder;
import org.icepdf.ri.common.views.DocumentViewController;
import org.icepdf.ri.common.views.DocumentViewControllerImpl;
import org.icepdf.ri.common.views.DocumentViewModelImpl;
import org.icepdf.ri.util.ViewerPropertiesManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.io.IStreamSource;
import iped.viewers.api.AbstractViewer;
import iped.viewers.localization.Messages;

public class IcePDFViewer extends AbstractViewer {

    private static final Logger LOGGER = LoggerFactory.getLogger(IcePDFViewer.class);

    private volatile SwingController pdfController;
    private volatile JPanel viewerPanel;
    private volatile JLabel labelMsg;

    volatile int fitMode = DocumentViewController.PAGE_FIT_WINDOW_WIDTH;
    volatile int viewMode = DocumentViewControllerImpl.ONE_COLUMN_VIEW;

    private final Object lock = new Object();
    private volatile IStreamSource lastContent;

    @Override
    public boolean isSupportedType(String contentType) {
        return contentType.equals("application/pdf");
    }

    @Override
    public String getName() {
        return "Pdf";
    }

    // Override toolbar tooltips only. ICEpdf supplies all other messages.
    private static final class PdfMessages extends ResourceBundle {
        private final ResourceBundle viewer = Messages.getBundle();

        PdfMessages() {
            setParent(ResourceBundle.getBundle("org.icepdf.ri.resources.MessageBundle"));
        }

        @Override
        protected Object handleGetObject(String key) {
            if (key.startsWith("viewer.toolbar.") && key.endsWith(".tooltip")) {
                String externalKey = "PDFViewer." + key.substring("viewer.".length());
                if (viewer.containsKey(externalKey)) {
                    return viewer.getString(externalKey);
                }
            }
            return null;
        }

        @Override
        public Enumeration<String> getKeys() {
            return parent.getKeys();
        }
    }

    public IcePDFViewer() {
        super(new BorderLayout());
        long t = System.currentTimeMillis();

        isToolbarVisible = true;

        System.setProperty("org.icepdf.core.minMemory", "150M");
        System.setProperty("org.icepdf.core.views.page.text.highlightColor", "0xFFFF00");

        // Set rendering hints to improve rendering quality
        System.setProperty("org.icepdf.core.screen.alphaInterpolation", "VALUE_ALPHA_INTERPOLATION_QUALITY");
        System.setProperty("org.icepdf.core.screen.colorRender", "VALUE_COLOR_RENDER_QUALITY");
        System.setProperty("org.icepdf.core.screen.interpolation", "VALUE_INTERPOLATION_BILINEAR");
        System.setProperty("org.icepdf.core.screen.render", "VALUE_RENDER_QUALITY");

        this.labelMsg = new JLabel(Messages.getString("PDFViewer.OpenError"), JLabel.CENTER);
        this.labelMsg.setVisible(false);
        this.labelMsg.setPreferredSize(new Dimension(0, 50));

        pdfController = new SwingController(new PdfMessages()) {
            // Override openDocument to avoid opening modal dialog messages
            @Override
            public void openDocument(String pathname) {
                if (pathname != null && !pathname.isEmpty()) {
                    try {
                        closeDocument();
                        setDisplayTool(DocumentViewModelImpl.DISPLAY_TOOL_WAIT);
                        document = new Document();
                        setupSecurityHandler(document, null);
                        document.setFile(pathname);
                        commonNewDocumentHandling(pathname);
                    } catch (Exception e) {
                        LOGGER.debug("Failed to open PDF document: {}", pathname, e);
                        closeDocument();
                    } finally {
                        setDisplayTool(DocumentViewModelImpl.DISPLAY_TOOL_PAN);
                    }
                }
            }

            @Override
            public void closeDocument() {
                try {
                    if (document != null) {
                        super.closeDocument();
                    }
                } catch (Exception e) {
                }
            }

            @Override
            public void setToolBarVisible(boolean isVisible) {
                if (document != null) {
                    try {
                        super.setToolBarVisible(isVisible);
                    } catch (Exception e) {
                    }
                }
            }
        };

        pdfController.setIsEmbeddedComponent(true);
        pdfController.getDocumentViewController().getViewContainer().setFocusable(false);
        pdfController.getDocumentViewController().setAnnotationCallback(
                new org.icepdf.ri.common.MyAnnotationCallback(pdfController.getDocumentViewController()));

        ViewerPropertiesManager propManager = ViewerPropertiesManager.getInstance();
        propManager.set(ViewerPropertiesManager.PROPERTY_SHOW_TOOLBAR_ANNOTATION, "false");
        propManager.set(ViewerPropertiesManager.PROPERTY_SHOW_TOOLBAR_TOOL, "false");
        propManager.set(ViewerPropertiesManager.PROPERTY_SHOW_TOOLBAR_ZOOM, "true");
        propManager.set(ViewerPropertiesManager.PROPERTY_SHOW_STATUSBAR, "false");
        propManager.set(ViewerPropertiesManager.PROPERTY_HIDE_UTILITYPANE, "true");
        propManager.set(ViewerPropertiesManager.PROPERTY_DEFAULT_PAGEFIT, Integer.toString(fitMode));
        propManager.set(ViewerPropertiesManager.PROPERTY_SHOW_TOOLBAR_SEARCH, "false");

        SwingViewBuilder factory = new SwingViewBuilder(pdfController, viewMode, fitMode);
        viewerPanel = factory.buildViewerPanel();

        JPanel panel = this.getPanel();
        panel.add(labelMsg, BorderLayout.NORTH);
        panel.add(viewerPanel, BorderLayout.CENTER);
        panel.setMinimumSize(new Dimension());

        LOGGER.info("{} took {}ms to be initialized.", this.getClass().getSimpleName(), System.currentTimeMillis() - t);
    }

    @Override
    public void init() {
        // no op
    }

    @Override
    public void copyScreen() {
        try {
            // Copy the current displayed page, with the current rotation applied.
            int currPage = pdfController.getDocumentViewController().getCurrentPageIndex();
            float currRot = pdfController.getDocumentViewController().getRotation();
            float zoom = 2; // Use 2 for a better quality

            Image image = pdfController.getDocument().getPageImage(currPage, GraphicsRenderingHints.PRINT,
                    Page.BOUNDARY_CROPBOX, currRot, zoom);
            if (image != null) {
                TransferableImage trans = new TransferableImage(image);
                Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
                clipboard.setContents(trans, trans);
                return;
            }
        } catch (Exception e) {
        }

        // Fallback method, just copy the view content
        super.copyScreen(pdfController.getDocumentViewController().getViewContainer());
    }

    @Override
    public void dispose() {
        if (pdfController != null) {
            pdfController.dispose();
        }
    }

    @Override
    public void loadFile(final IStreamSource content, final Set<String> highlightTerms) {

        lastContent = content;

        if (content == null) {
            pdfController.closeDocument();
            SwingUtilities.invokeLater(() -> {
                labelMsg.setVisible(false);
                viewerPanel.setVisible(false);
                resetCursor();
            });
            return;
        }

        new Thread() {
            @Override
            public void run() {
                synchronized (lock) {
                    if (!content.equals(lastContent))
                        return;

                    SwingUtilities.invokeLater(() -> {
                        labelMsg.setVisible(false);
                        viewerPanel.setVisible(false);
                    });

                    try {
                        pdfController.openDocument(content.getTempFile().getAbsolutePath());
                        if (!content.equals(lastContent))
                            return;

                        if (!isDocumentValid()) {
                            pdfController.closeDocument();
                            showErrorOnEDT(content);
                            return;
                        }

                        SwingUtilities.invokeLater(() -> {
                            if (!content.equals(lastContent))
                                return;

                            pdfController.setToolBarVisible(isToolbarVisible());

                            if (fitMode != pdfController.getDocumentViewController().getFitMode()) {
                                pdfController.setPageFitMode(fitMode, true);
                            }

                            if (pdfController.isUtilityPaneVisible()) {
                                pdfController.setUtilityPaneVisible(false);
                            }

                            viewerPanel.setVisible(true);
                            viewerPanel.revalidate();
                            getPanel().revalidate();

                            resetScrollToTop();
                            SwingUtilities.invokeLater(() -> {
                                if (content.equals(lastContent)) {
                                    resetScrollToTop();
                                }
                            });
                        });

                        highlightText(highlightTerms, content);
                    } catch (Exception e) {
                        pdfController.closeDocument();
                        showErrorOnEDT(content);
                    } finally {
                        SwingUtilities.invokeLater(() -> resetCursor());
                    }
                }
            }
        }.start();
    }

    private void resetScrollToTop() {
        pdfController.getDocumentViewController().setCurrentPageIndex(0);
        Container viewContainer = pdfController.getDocumentViewController().getViewContainer();
        if (viewContainer != null) {
            if (viewContainer.getParent() instanceof JViewport) {
                ((JViewport) viewContainer.getParent()).setViewPosition(new Point(0, 0));
            } else if (viewContainer instanceof JComponent) {
                ((JComponent) viewContainer).scrollRectToVisible(new Rectangle(0, 0, 1, 1));
            }
        }
    }

    private void showErrorOnEDT(final IStreamSource content) {
        SwingUtilities.invokeLater(() -> {
            if (content == null || content.equals(lastContent)) {
                viewerPanel.setVisible(false);
                labelMsg.setVisible(true);
                getPanel().revalidate();
                getPanel().repaint();
                resetCursor();
            }
        });
    }

    private void resetCursor() {
        pdfController.setDisplayTool(DocumentViewModelImpl.DISPLAY_TOOL_PAN);
        getPanel().setCursor(Cursor.getDefaultCursor());
        if (viewerPanel != null) {
            viewerPanel.setCursor(Cursor.getDefaultCursor());
        }
    }

    private boolean isDocumentValid() {
        try {
            Document document = pdfController.getDocument();
            if (document == null)
                return false;
            Catalog catalog = document.getCatalog();
            if (catalog == null)
                return false;
            PageTree tree = catalog.getPageTree();
            if (tree == null)
                return false;
            Page page = tree.getPage(0);
            return page != null;
        } catch (Exception e) {
        }
        return false;
    }

    private ArrayList<Integer> hitPages;

    private void highlightText(Set<String> highlightTerms, IStreamSource content) {
        try {
            DocumentSearchController search = pdfController.getDocumentSearchController();
            search.clearAllSearchHighlight();
            if (highlightTerms == null || highlightTerms.isEmpty()) {
                return;
            }

            // Workaround to rendering problem with the first page with hits
            Thread.sleep(500);

            boolean caseSensitive = false, wholeWord = true;
            for (String term : highlightTerms) {
                search.addSearchTerm(term, caseSensitive, wholeWord);
            }

            currentHit = -1;
            totalHits = 0;
            hitPages = new ArrayList<Integer>();
            for (int i = 0; i < pdfController.getDocument().getNumberOfPages(); i++) {
                if (content != lastContent) {
                    break;
                }
                int hits = search.searchHighlightPage(i);
                if (hits > 0) {
                    totalHits++;
                    hitPages.add(i);
                    if (totalHits == 1) {
                        final int firstHit = i;
                        SwingUtilities.invokeLater(
                                () -> pdfController.getDocumentViewController().setCurrentPageIndex(firstHit));
                        currentHit = 0;
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.info("Error/Highlight interrupted");
        }
    }

    @Override
    public void scrollToNextHit(boolean forward) {
        if (forward) {
            if (currentHit < totalHits - 1) {
                pdfController.getDocumentViewController().setCurrentPageIndex(hitPages.get(++currentHit));
            }
        } else {
            if (currentHit > 0) {
                pdfController.getDocumentViewController().setCurrentPageIndex(hitPages.get(--currentHit));
            }
        }
    }

    @Override
    public void setToolbarVisible(boolean isVisible) {
        super.setToolbarVisible(isVisible);
        pdfController.setToolBarVisible(isVisible);
    }

    @Override
    public int getToolbarSupported() {
        return 1;
    }
}
