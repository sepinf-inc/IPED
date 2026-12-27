/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 * 
 * This file is part of Indexador e Processador de Evidências Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.app.ui;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.swing.SwingUtilities;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.StoredField;
import org.apache.tika.mime.MediaType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.ui.viewers.RtlHelpViewer;
import iped.data.IItem;
import iped.engine.data.DataSource;
import iped.engine.data.IPEDSource;
import iped.engine.datasource.AD1DataSourceReader.AD1InputStreamFactory;
import iped.engine.io.ZIPInputStreamFactory;
import iped.engine.search.SimilarFacesSearch;
import iped.engine.sleuthkit.SleuthkitInputStreamFactory;
import iped.engine.task.index.IndexItem;
import iped.engine.task.similarity.ImageSimilarityTask;
import iped.io.ISeekableInputStreamFactory;
import iped.localization.LocaleResolver;
import iped.properties.ExtraProperties;
import iped.utils.FileInputStreamFactory;
import iped.utils.RtlPath;
import iped.utils.UiUtil;
import iped.viewers.ImageViewer;
import iped.viewers.api.CancelableWorker;
import iped.viewers.api.IFileProcessor;

public class FileProcessor extends CancelableWorker<Void, Void> implements IFileProcessor {
    private static Logger LOGGER = LoggerFactory.getLogger(FileProcessor.class);

    private static int STATUS_LENGTH = 200;
    private volatile static FileProcessor parsingTask;
    // The one of the item selected last
    private static volatile FileProcessor newest;
    private static Object lock = new Object(), openEvidenceLock = new Object();
    private static HashSet<String> dataSourceOpened = new HashSet<String>();

    private Document doc;
    private int docId;
    private final int selection;
    private RtlPath rtlPath;
    private boolean rtlHelp;
    private boolean listRelated;
    private static volatile IItem lastItem;

    public static final void disposeLastItem() {
        if (lastItem != null) {
            lastItem.dispose();
        }
    }

    public FileProcessor(int docId, boolean listRelated) {
        this.listRelated = listRelated;
        this.docId = docId;
        newest = this;

        App.get().setLastSelectedDoc(docId);
        selection = App.get().getViewerController().itemSelected(docId);

        if (docId >= 0) {
            try {
                doc = App.get().appCase.storedFields().document(docId);

                String path = doc.get(IndexItem.PATH);
                if (UiUtil.isRightToLeft()) {
                    rtlPath = PathRenderer.resolve((IPEDSource) App.get().appCase.getAtomicSource(docId), doc);
                } else if (path.length() > STATUS_LENGTH) {
                    path = "..." + path.substring(path.length() - STATUS_LENGTH); //$NON-NLS-1$
                }
                String status = rtlPath == null ? path : rtlPath.swingText();
                if (App.get().appCase.getAtomicSources().size() > 1) {
                    String casePath = App.get().appCase.getAtomicSource(docId).getCaseDir().getCanonicalPath();
                    String separator = !path.startsWith("/") && !path.startsWith("\\") ? "/" : "";
                    status = rtlPath != null ? PathRenderer.withCaseDirectory(new File(casePath).toPath(), rtlPath, separator).swingText()
                            : (casePath + separator + path).replace("\\", "/");
                }
                App.get().status.setText(status);

            } catch (Exception e) {
                e.printStackTrace();
            }
        } else {
            File caseDir = App.get().appCase.getAtomicSourceBySourceId(0).getCaseDir();
            doc = new Document();
            doc.add(new StoredField(IndexItem.ID, 0));
            doc.add(new StoredField(IndexItem.NAME, "Help")); //$NON-NLS-1$
            doc.add(new StoredField(IndexItem.CONTENTTYPE, MediaType.TEXT_HTML.toString()));

            String locale = LocaleResolver.getLocaleString();
            String helpPath = IPEDSource.MODULE_DIR + "/help/Help_" + locale + ".htm"; // $NON-NLS-1$ // $NON-NLS-2$
            if (!new File(caseDir, helpPath).exists()) {
                helpPath = IPEDSource.MODULE_DIR + "/help/Help.htm"; // $NON-NLS-1$
            } else {
                rtlHelp = UiUtil.isRightToLeft();
            }
            doc.add(new StoredField(IndexItem.ID_IN_SOURCE, helpPath));
            doc.add(new StoredField(IndexItem.SOURCE_DECODER, FileInputStreamFactory.class.getName()));
            doc.add(new StoredField(IndexItem.SOURCE_PATH, caseDir.getAbsolutePath()));
            doc.add(new StoredField(IndexItem.PATH, helpPath));
            doc.add(new StoredField(IndexItem.EVIDENCE_UUID, new DataSource(null).toString()));
        }
    }

    @Override
    protected Void doInBackground() {

        FileProcessor previous;
        synchronized (FileProcessor.class) {
            if (this != newest) {
                // The threads do not always start in the order of the selections: this one
                // would cancel the one of the item selected last
                return null;
            }
            previous = parsingTask;
            parsingTask = this;
        }
        if (previous != null) {
            // see https://github.com/sepinf-inc/IPED/issues/1099 why this lock is needed
            synchronized (openEvidenceLock) {
                previous.cancel(true);
            }
        }

        synchronized (lock) {

            if (this.isCancelled()) {
                return null;
            }

            try {
                process();

            } catch (InterruptedException e) {
                // Another item was selected
            } catch (Exception e) {
                e.printStackTrace();
            }

        }
        return null;
    }

    private void process() throws InterruptedException {

        LOGGER.info("Opening " + doc.get(IndexItem.PATH)); //$NON-NLS-1$

        // TODO usar nova API e contornar exibição da Ajuda
        IPEDSource iCase = (IPEDSource) App.get().appCase.getAtomicSource(docId);
        App.get().setLastSelectedSource(iCase);
        IItem item = IndexItem.getItem(doc, iCase, false);
        if (rtlPath != null) {
            item.setTempAttribute(RtlPath.class.getName(), rtlPath);
        }

        disposeItem(lastItem);
        lastItem = item;
        String contentType = null;
        if (item.getMediaType() != null) {
            contentType = item.getMediaType().toString();
        }

        boolean imgSimEnabled = item.getExtraAttribute(ImageSimilarityTask.IMAGE_FEATURES) != null;
        App.get().setEnableGallerySimSearchButton(imgSimEnabled);

        boolean faceEnabled = item.getExtraAttribute(ExtraProperties.FACE_ENCODINGS) != null;
        App.get().setEnableGalleryFaceSearchButton(faceEnabled);

        IItem viewItem = item;

        if (item.getViewFile() != null || item.hasPreview()) {
            viewItem = IndexItem.getItem(doc, iCase, true);
        }

        waitEvidenceOpening(item);

        Set<String> highlights = new HashSet<>();
        highlights.addAll(App.get().getHighlightTerms());

        if (App.get().similarFacesRefItem != null) {
            List<String> locations = SimilarFacesSearch.getMatchLocations(App.get().similarFacesRefItem, item);
            for (String location : locations) {
                highlights.add(ImageViewer.HIGHLIGHT_LOCATION + location);
            }
        }

        if (rtlHelp) {
            // Select the internal viewer only for our synthetic item, without changing its stored media type.
            item.setTempAttribute(RtlHelpViewer.CONTENT_TYPE, Boolean.TRUE);
            contentType = RtlHelpViewer.CONTENT_TYPE;
        }
        ViewerController viewers = App.get().getViewerController();
        boolean shown = viewers.loadFile(docId, selection, item, viewItem, contentType, highlights);

        if (listRelated) {
            App.get().subItemModel.listItems(doc);
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            App.get().parentItemModel.listItems(doc);

            App.get().duplicatesModel.listItems(doc);

            App.get().referencedByModel.listItems(doc);

            App.get().referencesModel.listItems(doc);
        }

        if (!shown && docId >= 0 && !isCancelled()) {
            // It was selected as soon as the window was opened
            viewers.awaitInitialized();
            if (viewers.isSelected(selection)) {
                viewers.loadFile(docId, selection, item, viewItem, contentType, highlights);
            }
        }
    }

    private void waitEvidenceOpening(final IItem item) throws InterruptedException {
        ISeekableInputStreamFactory factory = item.getInputStreamFactory();
        if (!(factory instanceof SleuthkitInputStreamFactory) && !(factory instanceof ZIPInputStreamFactory) && !(factory instanceof AD1InputStreamFactory)) {
            return;
        }
        if (!dataSourceOpened.contains(item.getDataSource().getUUID())) {
            synchronized (openEvidenceLock) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                setWaitVisible(true);
                try (InputStream is = item.getSeekableInputStream()) {
                    is.read();
                } catch (IOException e) {
                    e.printStackTrace();
                } finally {
                    setWaitVisible(false);
                }
            }
            dataSourceOpened.add(item.getDataSource().getUUID());
        }
    }

    private void setWaitVisible(final boolean visible) {
        try {
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    if (visible) {
                        String prevMsg = App.get().progressBar.getString();
                        App.get().progressBar.setString(Messages.getString("FileProcessor.OpeningEvidence")); //$NON-NLS-1$
                        App.get().dialogBar.setVisible(true);
                        App.get().progressBar.setString(prevMsg);
                    } else {
                        // Use dispose() instead of setVisible(false) here as a workaround for #1595, as
                        // sometimes the area covered by the dialog was not cleared after
                        // setVisible(false), in some environments/situations.
                        App.get().dialogBar.dispose();
                    }
                }
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void disposeItem(final IItem itemToDispose) {
        if (itemToDispose != null) {
            new Thread() {
                public void run() {
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException e) {
                    }
                    itemToDispose.dispose();
                }
            }.start();
        }
    }

}
