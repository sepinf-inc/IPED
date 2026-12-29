package iped.viewers;

import java.awt.Component;
import java.awt.Desktop;
import java.awt.GridLayout;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.DocumentFragment;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import iped.data.IItem;
import iped.io.IStreamSource;
import iped.parsers.util.Util;
import iped.utils.HighlightTermMatcher;
import iped.utils.IOUtil;
import iped.utils.JFXPanelErrorFilter;
import iped.utils.UiUtil;
import iped.utils.WebViewText;
import iped.viewers.api.AbstractViewer;
import iped.viewers.localization.Messages;
import iped.viewers.search.HitsUpdater;
import iped.viewers.util.WebViewContentLoader;
import iped.viewers.util.WebViewContentLoader.ContentWriter;
import iped.viewers.util.WebViewFontFallback;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.concurrent.Worker;
import javafx.embed.swing.JFXPanel;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import netscape.javascript.JSObject;

public class HtmlViewer extends AbstractViewer {

    private static Logger LOGGER = LoggerFactory.getLogger(HtmlViewer.class);

    private JFXPanel jfxPanel;
    private static int MAX_SIZE = 10000000;

    // larger files are read again from the temporary file instead of being kept in memory
    private static final int MAX_SIZE_IN_MEMORY = 1 << 25;

    /**
     * The "loading" message of chats is only shown if the page is still loading
     * after a while. Chats created by previous versions show it immediately, so
     * the rule of chat.css is also applied here.
     */
    private static final String USER_STYLE_SHEET = "[id=loading-modal] {visibility:hidden; animation:iped-show-loading 0.01s linear 0.5s forwards;}"
            + " @keyframes iped-show-loading {to {visibility:visible;}} ";

    // time writing the html before releasing the JavaFX thread to render it
    private static final long MIN_WRITE_SLICE_MILLIS = 20;
    private static final long MAX_WRITE_SLICE_MILLIS = 200;

    private static final String hitStyle = "color:#2F3603; background-color:#FDFE2D";
    private static final String selStyle = "color:#2F0201; background-color:#F79131";

    private static String LARGE_FILE_MSG = "<html><body>" //$NON-NLS-1$
            + Messages.getString("HtmlViewer.TooBigToOpen") //$NON-NLS-1$
            + "<br><br><a href=\"\" onclick=\"app.openExternal()\">" //$NON-NLS-1$
            + Messages.getString("HtmlViewer.OpenExternally") //$NON-NLS-1$
            + "</a></body></html>"; //$NON-NLS-1$

    private String idToScroll;
    private String nameToScroll;

    WebView htmlViewer;
    WebEngine webEngine;
    boolean enableJavascript = false;

    // Apply visual text decorations after matching. Restore the exact original
    // text nodes before clearing hits or matching another phrase.
    Function<WebEngine, Runnable> textDecorator;
    private Runnable undoDecoration;

    FileHandler fileHandler = new FileHandler();

    protected volatile File tmpFile;
    // content of tmpFile, if not too large
    private byte[] tmpFileBytes;
    // html waiting for the document with the content security policy to be loaded
    private ContentOpener contentToWrite;
    // html being written into that document, in slices of time
    private ContentWriter contentWriter;
    private volatile String fileName;
    protected Set<String> highlightTerms;
    private volatile boolean scrollToPositionDone = false;

    private volatile Document doc;
    private volatile String[] queryTerms;
    private volatile boolean isNavigableTree;
    private volatile int currTerm = -1;
    private volatile Object currExec;
    private volatile Object currLoad;
    // currLoad when the loaded document was ready, see scrollToElementID()
    private volatile Object loadedLoad;

    // how long highlighting may hold the JavaFX thread before letting it render and handle input
    private static final long HIGHLIGHT_SLICE_NANOS = 50_000_000;

    // TODO change viewer api and move this to loadFile method
    public void setElementIDToScroll(String id) {
        idToScroll = id;
    }

    public void setElementNameToScroll(String name) {
        nameToScroll = name;
    }

    /**
     * Scrolls to the element with the given id in the current document, without
     * loading it again. If the document is still being loaded, it is scrolled when
     * the loading is done, as with {@link #setElementIDToScroll(String)}.
     */
    public void scrollToElementID(String id) {
        Platform.runLater(() -> {
            idToScroll = id;
            nameToScroll = null;
            if (loadedLoad == currLoad) {
                scrollToPosition();
                // if not found, do not keep it to be scrolled when the next file is loaded
                idToScroll = null;
            }
        });
    }

    protected int getMaxHtmlSize() {
        return MAX_SIZE;
    }

    /** The component that shows the WebView, added to the panel of this viewer. */
    protected Component getWebViewComponent() {
        return jfxPanel;
    }

    @Override
    public boolean isSupportedType(String contentType) {
        return contentType.equals("text/html") //$NON-NLS-1$
                || contentType.equals("application/xhtml+xml") //$NON-NLS-1$
                || contentType.equals("text/asp") //$NON-NLS-1$
                || contentType.equals("text/aspdotnet"); //$NON-NLS-1$

    }

    public HtmlViewer() {
        super(new GridLayout());

        Platform.setImplicitExit(false);
        jfxPanel = new JFXPanel();
        JFXPanelErrorFilter.install();

        Platform.runLater(new Runnable() {
            @Override
            public void run() {
                WebViewFontFallback.install();
                htmlViewer = new WebView();
                webEngine = htmlViewer.getEngine();
                addHighlighter();

                StackPane root = new StackPane();
                root.getChildren().add(htmlViewer);

                Scene scene = new Scene(root);
                jfxPanel.setScene(scene);
            }
        });

        this.getPanel().add(jfxPanel);
    }

    @Override
    public void loadFile(final IStreamSource content, final Set<String> terms) {
        final Object loadToken = currLoad = new Object();
        currExec = new Object();

        Platform.runLater(new Runnable() {
            @Override
            public void run() {
                if (loadToken != currLoad) {
                    return;
                }
                scrollToPositionDone = false;
                contentToWrite = null;
                closeContentWriter();
                if (tmpFile != null) {
                    tmpFile.delete();
                    tmpFile = null;
                }
                webEngine.getLoadWorker().cancel();
                webEngine.loadContent(UiUtil.getUIEmptyHtml());

                if (content != null) {
                    File newTmpFile = getTempFile(content);
                    if (loadToken != currLoad) {
                        newTmpFile.delete();
                        return;
                    }
                    tmpFile = newTmpFile;
                    if (content instanceof IItem) {
                        fileName = ((IItem) content).getName();
                    } else {
                        fileName = tmpFile.getName();
                    }
                    highlightTerms = terms;

                    if (tmpFile.length() <= getMaxHtmlSize()) {
                        webEngine.setJavaScriptEnabled(enableJavascript);
                        String uiStyle = UiUtil.getUIHtmlStyle();
                        String css = USER_STYLE_SHEET + uiStyle.substring(uiStyle.indexOf(',') + 1)
                                + WebViewFontFallback.getFontFaceRules();
                        // WebKit gets this form as is, without percent-decoding
                        webEngine.setUserStyleSheetLocation("data:text/css;charset=utf-8;base64,"
                                + Base64.getEncoder().encodeToString(css.getBytes(StandardCharsets.UTF_8)));
                        byte[] bytes = tmpFileBytes;
                        tmpFileBytes = null;
                        if (bytes != null) {
                            load(() -> WebViewContentLoader.open(webEngine, bytes), loadToken);
                        } else {
                            loadHtmlFile(tmpFile, loadToken);
                        }

                    } else {
                        tmpFileBytes = null;
                        webEngine.setJavaScriptEnabled(true);
                        webEngine.loadContent(LARGE_FILE_MSG);
                    }
                }
            }
        });
    }

    /**
     * Loads a html file blocking all network access of its content, see
     * {@link WebViewContentLoader}. Must be called in the JavaFX thread.
     */
    protected void loadHtmlFile(File html) {
        load(() -> WebViewContentLoader.open(webEngine, html));
    }

    private void loadHtmlFile(File html, Object loadToken) {
        load(() -> WebViewContentLoader.open(webEngine, html), loadToken);
    }

    /** Same as {@link #loadHtmlFile(File)}, for html kept in memory. */
    protected void loadHtmlContent(String html) {
        load(() -> WebViewContentLoader.open(webEngine, html));
    }

    private void load(ContentOpener content) {
        // stop highlighting the previous page, as loadFile() does, when called directly by other viewers
        currExec = new Object();
        load(content, currLoad = new Object());
    }

    private void load(ContentOpener content, Object loadToken) {
        if (loadToken != currLoad) {
            return;
        }
        try {
            closeContentWriter();
            contentToWrite = content;
            webEngine.load(WebViewContentLoader.getShellFile().toURI().toURL().toString());

        } catch (IOException e) {
            // do not load the content without the policy
            contentToWrite = null;
            LOGGER.error("Error loading html", e);
        }
    }

    private interface ContentOpener {
        ContentWriter open() throws IOException;
    }

    private File getTempFile(IStreamSource content) {
        tmpFileBytes = null;
        try (InputStream in = content.getSeekableInputStream()) {
            File tmpFile = File.createTempFile("iped", ".html");
            tmpFile.deleteOnExit();
            // the content is also kept in memory, see WebViewContentLoader.open(WebEngine, byte[])
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (OutputStream out = Files.newOutputStream(tmpFile.toPath())) {
                byte[] buf = new byte[1 << 16];
                int len;
                while ((len = in.read(buf)) != -1) {
                    out.write(buf, 0, len);
                    if (bytes != null) {
                        if (bytes.size() + len <= MAX_SIZE_IN_MEMORY) {
                            bytes.write(buf, 0, len);
                        } else {
                            bytes = null;
                        }
                    }
                }
            }
            tmpFileBytes = bytes != null ? bytes.toByteArray() : null;
            return tmpFile;

        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public boolean isSearchSupported() {
        return true;
    }

    public class FileHandler {

        public void openExternal() {
            if (IOUtil.isToOpenExternally(fileName, Util.getTrueExtension(tmpFile))) {
                openFile(tmpFile);
            }
        }

        protected void openFile(final File file) {
            new Thread() {
                public void run() {
                    try {
                        Desktop.getDesktop().open(file.getCanonicalFile());

                    } catch (Throwable e) {
                        try {
                            if (System.getProperty("os.name").startsWith("Windows")) { //$NON-NLS-1$ //$NON-NLS-2$
                                Runtime.getRuntime().exec(new String[] { "rundll32", "SHELL32.DLL,ShellExec_RunDLL", //$NON-NLS-1$ //$NON-NLS-2$
                                        "\"" + file.getCanonicalFile() + "\"" }); //$NON-NLS-1$ //$NON-NLS-2$
                            } else {
                                Runtime.getRuntime()
                                        .exec(new String[] { "xdg-open", file.toURI().toURL().toString() }); //$NON-NLS-1$
                            }

                        } catch (Exception e2) {
                            e2.printStackTrace();
                        }
                    }
                }
            }.start();
        }
    }

    protected void addHighlighter() {
        Platform.runLater(new Runnable() {
            @Override
            public void run() {
                final WebEngine webEngine = htmlViewer.getEngine();
                webEngine.getLoadWorker().stateProperty().addListener(new ChangeListener<Worker.State>() {
                    @Override
                    public void changed(ObservableValue<? extends Worker.State> ov, Worker.State oldState,
                            Worker.State newState) {

                        addJavascriptListener(webEngine);

                        if (newState == Worker.State.SUCCEEDED || newState == Worker.State.FAILED) {

                            if (tmpFile != null && !WebViewContentLoader.isShell(webEngine.getLocation()))
                                return;

                            ContentOpener content = contentToWrite;
                            if (content != null && newState == Worker.State.SUCCEEDED) {
                                final Object loadToken = currLoad;
                                // writing changes the load state, do it out of this listener
                                Platform.runLater(() -> writeContent(content, loadToken));
                                return;
                            }
                            onDocumentLoaded();
                        }
                    }
                });
            }
        });
    }

    private void writeContent(ContentOpener content, Object loadToken) {
        if (loadToken != currLoad || contentToWrite != content
                || !WebViewContentLoader.isShell(webEngine.getLocation())) {
            // another file was loaded meanwhile
            return;
        }
        contentToWrite = null;
        try {
            // scripts of the content may need it while the content is parsed
            addJavascriptListener(webEngine);
            ContentWriter writer = contentWriter = content.open();
            writeNextSlice(writer, MIN_WRITE_SLICE_MILLIS, loadToken);

        } catch (IOException e) {
            LOGGER.error("Error loading html", e);
        }
    }

    /**
     * Writes the content for a slice of time and schedules the next slice,
     * releasing the JavaFX thread between them, so the content already written is
     * rendered while a large HTML is being loaded. The WebView lays out the whole
     * document after each slice, so they get longer as the document grows: the
     * beginning is shown quickly and the total time stays close to a single write.
     */
    private void writeNextSlice(ContentWriter writer, long sliceMillis, Object loadToken) {
        if (loadToken != currLoad || contentWriter != writer) {
            // another file was loaded meanwhile
            closeContentWriter(writer);
            return;
        }
        try {
            long end = System.nanoTime() + sliceMillis * 1_000_000;
            boolean hasMore = false;
            while (loadToken == currLoad && (hasMore = writer.writeNext()) && System.nanoTime() < end) {
            }
            if (loadToken != currLoad || contentWriter != writer) {
                closeContentWriter(writer);
                return;
            }
            if (hasMore) {
                long nextSlice = Math.min(sliceMillis * 2, MAX_WRITE_SLICE_MILLIS);
                Platform.runLater(() -> writeNextSlice(writer, nextSlice, loadToken));
                return;
            }
        } catch (IOException e) {
            LOGGER.error("Error loading html", e);
        }
        closeContentWriter();
        // the load state does not change to succeeded after writing the content
        onDocumentLoaded();
        onContentWritten();
    }

    private void closeContentWriter() {
        closeContentWriter(contentWriter);
    }

    private void closeContentWriter(ContentWriter writer) {
        if (writer != null) {
            if (contentWriter == writer) {
                contentWriter = null;
            }
            try {
                writer.close();
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Error closing html", e);
            }
        }
    }

    /** Called after the html content was written into the loaded document. */
    protected void onContentWritten() {
    }

    private void decorateText() {
        if (textDecorator != null) {
            undoDecoration = textDecorator.apply(webEngine);
        }
    }

    private void onDocumentLoaded() {
        loadedLoad = currLoad;
        try {
            Object exec = currExec = new Object();
            undoDecoration = null;
            doc = webEngine.getDocument();
            isNavigableTree = false;
            if (doc != null) {
                if (!webEngine.isJavaScriptEnabled()) {
                    removeChatLoadingOverlay(doc);
                }
                try {
                    Boolean nt = (Boolean) webEngine.executeScript("document.querySelector('details') != null");
                    isNavigableTree = nt.booleanValue();
                } catch (Exception e) {
                }

                currentHit = -1;
                totalHits = 0;
                hits = new ArrayList<Object>();
                HighlightTermMatcher matcher = null;
                if (highlightTerms != null && highlightTerms.size() > 0) {
                    matcher = new HighlightTermMatcher(highlightTerms);
                }
                if (matcher != null && !matcher.isEmpty()) {
                    // most pages are done in this first slice
                    new Highlighter(doc, matcher, exec, () -> scrollToPosition()).run();
                } else {
                    decorateText();
                    scrollToPosition();
                }

            } else if (tmpFile != null) {
                LOGGER.info("Null DOM to highlight!");
                queryTerms = highlightTerms.toArray(new String[0]);
                currTerm = queryTerms.length > 0 ? 0 : -1;
                if (shouldScrollToHit()) {
                    scrollToNextHit(true);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void searchInViewer(String term, HitsUpdater hitsUpdater) {
        if (doc != null) {
            Object exec = currExec = new Object();
            Platform.runLater(new Runnable() {
                @Override
                public void run() {
                    if (currExec != exec) {
                        return;
                    }
                    try {
                        currentHit = -1;
                        totalHits = 0;
                        hits = new ArrayList<Object>();
                        highlightTerms = new HashSet<String>();
                        if (term != null && !term.isBlank()) {
                            highlightTerms.add(term.toLowerCase());
                        }
                        if (undoDecoration != null) {
                            undoDecoration.run();
                            undoDecoration = null;
                        }
                        clearNode(doc, exec);
                        if (doc != null && !highlightTerms.isEmpty()) {
                            new Highlighter(doc, new HighlightTermMatcher(highlightTerms), exec, () -> {
                                scrollToPosition();
                                updateHits(hitsUpdater);
                            }).run();
                        } else {
                            decorateText();
                            updateHits(hitsUpdater);
                        }
                    } catch(Exception e) {
                        e.printStackTrace();
                    }
                }
            });
        }
    }

    /**
     * Big chat reports generated by IPED cover the page with a "Loading..." overlay
     * that their own script removes once the page has loaded. Without JavaScript,
     * e.g. when such a report was exported and processed again as a plain HTML
     * file, the overlay would never go away, so remove it here.
     */
    private static void removeChatLoadingOverlay(Document doc) {
        Element overlay = doc.getElementById("loading-modal");
        if (overlay == null || overlay.getParentNode() == null) {
            return;
        }
        // only the overlay of the chat reports: <div id="loading-modal"><div class="loader">
        for (Node child = overlay.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element && "loader".equals(((Element) child).getAttribute("class"))) {
                overlay.getParentNode().removeChild(overlay);
                return;
            }
        }
    }

    protected void addJavascriptListener(WebEngine webEngine) {
        if (webEngine.isJavaScriptEnabled()) {
            JSObject window = (JSObject) webEngine.executeScript("window"); //$NON-NLS-1$
            window.setMember("app", fileHandler); //$NON-NLS-1$
        }
    }

    private boolean shouldScrollToHit() {
        return idToScroll == null && nameToScroll == null && !scrollToPositionDone;
    }

    private String scrollIntoView(String var) {
        StringBuilder sb = new StringBuilder();

        sb.append("margin = 32;");
        sb.append("mTop = 96;");
        sb.append("r = ").append(var).append(".getBoundingClientRect();");

        sb.append("y = window.scrollY;");
        sb.append("if (r.top < mTop) ");
        sb.append("    y += r.top - mTop;");
        sb.append("else if (r.bottom > window.innerHeight - margin) ");
        sb.append("    y += r.bottom - window.innerHeight + margin;");

        sb.append("x = window.scrollX;");
        sb.append("if (r.left < margin) ");
        sb.append("    x += r.left - margin;");
        sb.append("else if (r.right > window.innerWidth - margin) ");
        sb.append("    x += r.right - window.innerWidth + margin;");

        sb.append("window.scrollTo(x, y);");

        return sb.toString();
    }

    protected void scrollToPosition() {
        boolean done = false;
        boolean exception = false;
        try {
            if (idToScroll != null) {
                done = (Boolean) webEngine.executeScript(""
                        + "function find(){"
                        + "  x = document.getElementById(\"" + idToScroll + "\");"
                        + "  if(x != null){"
                        + "    " + scrollIntoView("x")
                        + "    return true;"
                        + "  }"
                        + "  return false;"
                        + "}"
                        + "find();");

            } else if (nameToScroll != null) {
                done = (Boolean) webEngine.executeScript(""
                        + "function find(){"
                        + "  var x = document.getElementsByName(\"" + nameToScroll + "\");"
                        + "  if(x != null && x.length > 0){"
                        + "    " + scrollIntoView("x[0]")
                        + "    return true;"
                        + "  }"
                        + "  return false;"
                        + "}"
                        + "find();");
            }
            if (done) {
                scrollToPositionDone = true;
            }

        } catch (Exception e) {
            e.printStackTrace();
            exception = true;
        }
        if(done || exception) {
            idToScroll = null;
            nameToScroll = null;
        }
    }

    protected ArrayList<Object> hits;

    /**
     * Highlights the terms in a document on the JavaFX thread, a slice of time at a
     * time, so the preview stays responsive on pages with many hits. Loading a page
     * or searching again (a new currExec) cancels it.
     */
    private class Highlighter implements Runnable {

        private final Document document;
        private final HighlightTermMatcher matcher;
        private final Object exec;
        private final Runnable whenDone;

        // the nodes whose children are being visited, the innermost first
        private final ArrayDeque<Visit> visits = new ArrayDeque<>();

        private Highlighter(Document document, HighlightTermMatcher matcher, Object exec, Runnable whenDone) {
            this.document = document;
            this.matcher = matcher;
            this.exec = exec;
            this.whenDone = whenDone;
            enter(document, false);
        }

        @Override
        public void run() {
            long deadline = System.nanoTime() + HIGHLIGHT_SLICE_NANOS;
            try {
                while (exec == currExec) {
                    if (visits.isEmpty()) {
                        decorateText();
                        whenDone.run();
                        return;
                    }
                    visitNextNode();
                    if (System.nanoTime() > deadline) {
                        // let the page render and handle input, then go on
                        Platform.runLater(this);
                        return;
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        private void enter(Node node, boolean parentVisible) {
            boolean visible = parentVisible;
            if (node.getNodeType() == Node.ELEMENT_NODE) {
                String nodeName = node.getNodeName();
                if (nodeName.equalsIgnoreCase("body")) {
                    visible = true;
                } else if (nodeName.equalsIgnoreCase("script") || nodeName.equalsIgnoreCase("style")) {
                    return;
                }
            }
            Node firstChild = node.getFirstChild();
            if (firstChild != null) {
                visits.push(new Visit(node, firstChild, visible));
            }
        }

        private void visitNextNode() {
            Visit visit = visits.peek();
            Node node = visit.next;
            visit.next = node.getNextSibling();
            if (visit.next == null) {
                visits.pop();
            }
            if (node.getNodeType() == Node.TEXT_NODE) {
                if (visit.visible) {
                    highlightText(visit.parent, node);
                }
            } else {
                enter(node, visit.visible);
            }
        }

        /**
         * Wraps the matches of a text node in highlight spans. The text around them
         * stays in text nodes, one before each span and the original node after the
         * last one, as clearNode() expects.
         */
        private void highlightText(Node parent, Node textNode) {
            String value = textNode.getNodeValue();
            int[] matches = matcher.find(value);
            if (matches.length == 0) {
                return;
            }
            // build the highlighted text apart and insert it with a single DOM change
            DocumentFragment fragment = document.createDocumentFragment();
            boolean firstHit = false;
            int end = 0;
            for (int i = 0; i < matches.length; i += 2) {
                fragment.appendChild(document.createTextNode(value.substring(end, matches[i])));
                end = matches[i + 1];
                Element termNode = document.createElement("span");
                termNode.setAttribute("style", totalHits == 0 ? selStyle : hitStyle);
                termNode.setAttribute("id", "ipedHit-" + totalHits);
                termNode.appendChild(document.createTextNode(value.substring(matches[i], end)));
                if (parent instanceof Element label && label.hasAttribute("data-iped-display")) {
                    highlightOutline(label, termNode, value, matches[i], end, totalHits == 0);
                }
                fragment.appendChild(termNode);
                firstHit |= totalHits == 0;
                hits.add(termNode);
                totalHits++;
            }
            parent.insertBefore(fragment, textNode);
            textNode.setNodeValue(value.substring(end));

            if (isNavigableTree) {
                openParentDetails(parent);
            }
            if (firstHit && shouldScrollToHit()) {
                webEngine.executeScript("x = document.getElementById(\"ipedHit-" + ++currentHit + "\"); " + scrollIntoView("x"));
            }
        }
    }

    // WebViewText keeps the searchable text transparent over the visible glyphs.
    private static void highlightOutline(Element label, Element hit, String text, int start, int end, boolean selected) {
        if (!(label.getPreviousSibling() instanceof Element svg) || !"svg".equalsIgnoreCase(svg.getNodeName())) {
            return;
        }
        String path = WebViewText.highlightPath(label.getAttribute("data-iped-display"), text, start, end);
        if (!path.isEmpty()) {
            Element background = label.getOwnerDocument().createElementNS("http://www.w3.org/2000/svg", "path");
            background.setAttribute("id", "outline-" + hit.getAttribute("id"));
            background.setAttribute("d", path);
            background.setAttribute("fill", selected ? "#F79131" : "#FDFE2D");
            svg.insertBefore(background, svg.getFirstChild());
        }
    }

    private static Element hitOutline(Element hit) {
        if (hit.getParentNode() instanceof Element parent && parent.hasAttribute("data-iped-display")) {
            return hit.getOwnerDocument().getElementById("outline-" + hit.getAttribute("id"));
        }
        return null;
    }

    private static void styleHit(Element hit, boolean selected) {
        hit.setAttribute("style", selected ? selStyle : hitStyle);
        Element background = hitOutline(hit);
        if (background != null) {
            background.setAttribute("fill", selected ? "#F79131" : "#FDFE2D");
        }
    }

    private static class Visit {
        private final Node parent;
        private Node next;
        private final boolean visible;

        private Visit(Node parent, Node next, boolean visible) {
            this.parent = parent;
            this.next = next;
            this.visible = visible;
        }
    }

    private void updateHits(HitsUpdater hitsUpdater) {
        if (hitsUpdater != null) {
            hitsUpdater.updateHits(currentHit + 1, totalHits);
        }
    }

    /**
     * Expands the collapsed DETAILS elements around a hit.
     */
    private static void openParentDetails(Node node) {
        for (Node n = node; n != null; n = n.getParentNode()) {
            if (n instanceof Element && "details".equalsIgnoreCase(n.getNodeName())) {
                ((Element) n).setAttribute("open", "");
            }
        }
    }

    protected void clearNode(Node node, Object exec) {
        if (node == null || exec != currExec) {
            return;
        }
        Node subnode = node.getFirstChild();
        if (subnode != null) {
            StringBuilder sb = new StringBuilder();
            do {
                if (isHit(subnode)) {
                    // merge the hits in a row and the text around them at once into the
                    // text node after the last hit: merging hit by hit copied the text
                    // before them again for each hit
                    Node prevSubnode = subnode.getPreviousSibling();
                    sb.setLength(0);
                    sb.append(prevSubnode.getNodeValue());
                    node.removeChild(prevSubnode);
                    Node nextSubnode;
                    while (true) {
                        Element outline = hitOutline((Element) subnode);
                        if (outline != null) {
                            outline.getParentNode().removeChild(outline);
                        }
                        sb.append(subnode.getFirstChild().getNodeValue());
                        nextSubnode = subnode.getNextSibling();
                        node.removeChild(subnode);
                        subnode = nextSubnode.getNextSibling();
                        if (!isHit(subnode)) {
                            break;
                        }
                        sb.append(nextSubnode.getNodeValue());
                        node.removeChild(nextSubnode);
                    }
                    sb.append(nextSubnode.getNodeValue());
                    nextSubnode.setNodeValue(sb.toString());
                    subnode = nextSubnode;
                }
                clearNode(subnode, exec);
            } while ((subnode = subnode.getNextSibling()) != null && exec == currExec);
        }
    }

    private static boolean isHit(Node node) {
        if (!(node instanceof Element)) {
            return false;
        }
        String id = ((Element) node).getAttribute("id");
        return id != null && id.startsWith("ipedHit");
    }

    @Override
    public void init() {

    }

    @Override
    public void dispose() {

    }

    @Override
    public String getName() {
        return "Html"; //$NON-NLS-1$
    }

    @Override
    public void scrollToNextHit(final boolean forward) {
        scrollToNextHit(forward, false, null);
    }

    @Override
    public void scrollToNextHit(final boolean forward, final boolean wrap, final HitsUpdater hitsUpdater) {
        if (totalHits <= 0) {
            return;
        }

        Platform.runLater(new Runnable() {
            @Override
            public void run() {

                if (forward) {
                    if (doc != null) {
                        if (currentHit < totalHits - 1 || (currentHit == totalHits - 1 && wrap)) {
                            if (currentHit >= 0) {
                                Element termNode = (Element) hits.get(currentHit);
                                styleHit(termNode, false);
                            }
                            if (++currentHit >= totalHits) {
                                currentHit = 0;
                            }
                            Element termNode = (Element) hits.get(currentHit);
                            styleHit(termNode, true);
                            webEngine.executeScript("x = document.getElementById(\"ipedHit-" + currentHit + "\"); " + scrollIntoView("x"));
                        }
                    } else {
                        while (currTerm < queryTerms.length && queryTerms.length > 0) {
                            if (currTerm == -1) {
                                currTerm = 0;
                            }
                            if ((Boolean) webEngine.executeScript("window.find(\"" + queryTerms[currTerm] + "\")")) { //$NON-NLS-1$ //$NON-NLS-2$
                                break;
                            } else {
                                currTerm++;
                                if (currTerm != queryTerms.length) {
                                    webEngine.executeScript("window.getSelection().collapse(document.body,0)"); //$NON-NLS-1$
                                }
                            }

                        }
                    }

                } else {
                    if (doc != null) {
                        if (currentHit > 0 || (currentHit == 0 && wrap)) {
                            Element termNode = (Element) hits.get(currentHit);
                            styleHit(termNode, false);
                            if (--currentHit < 0) {
                                currentHit = totalHits - 1;
                            }
                            termNode = (Element) hits.get(currentHit);
                            styleHit(termNode, true);
                            webEngine.executeScript("x = document.getElementById(\"ipedHit-" + currentHit + "\"); " + scrollIntoView("x"));
                        }
                    } else {
                        while (currTerm > -1) {
                            if (currTerm == queryTerms.length) {
                                currTerm = queryTerms.length - 1;
                            }
                            if ((Boolean) webEngine
                                    .executeScript("window.find(\"" + queryTerms[currTerm] + "\", false, true)")) { //$NON-NLS-1$ //$NON-NLS-2$
                                break;
                            } else {
                                currTerm--;
                                if (currTerm != -1) {
                                    webEngine.executeScript("window.getSelection().selectAllChildren(document)"); //$NON-NLS-1$
                                    webEngine.executeScript("window.getSelection().collapseToEnd()"); //$NON-NLS-1$
                                }

                            }

                        }
                    }
                }
                if (hitsUpdater != null) {
                    hitsUpdater.updateHits(currentHit + 1, totalHits);
                }
            }
        });

    }

}
