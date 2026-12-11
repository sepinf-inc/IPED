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
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.lucene.document.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.ui.TreeViewModel.Node;
import iped.data.IIPEDSource;
import iped.data.IItem;
import iped.engine.search.IPEDSearcher;
import iped.engine.search.LuceneSearchResult;
import iped.engine.search.MultiSearchResult;
import iped.engine.task.carver.BaseCarveTask;
import iped.engine.task.index.IndexItem;
import iped.engine.util.Util;
import iped.search.IIPEDSearcher;
import iped.search.IMultiSearchResult;

public class ExportFileTree extends SwingWorker<Boolean, Integer> {

    private static Logger LOGGER = LoggerFactory.getLogger(ExportFileTree.class);

    int baseDocId;
    boolean onlyChecked, toZip;
    File baseDir;
    private volatile boolean error = false;

    private final CopyProgressDialog progressDialog;
    // steps of the export to a folder
    private final FolderExport folderExport;

    HashMap<Integer, Object> parentCache = new HashMap<Integer, Object>();

    // the ZIP file being written, and the same when it was written to the end
    private ZipExport zip;
    private volatile ZipExport result;
    // error that ended the export to ZIP, shown when the progress window is closed
    private volatile IOException failure;
    // set by the first of the two: the cancel or the end of the ZIP file
    private final AtomicBoolean ended = new AtomicBoolean();

    static Node root = (Node) App.get().tree.getModel().getRoot();

    public ExportFileTree(File baseDir, int baseDocId, boolean onlyChecked) {
        this(baseDir, baseDocId, onlyChecked, false);
    }

    public ExportFileTree(File baseDir, int baseDocId, boolean onlyChecked, boolean toZip) {
        this.baseDir = baseDir;
        this.baseDocId = baseDocId;
        this.onlyChecked = onlyChecked;
        this.toZip = toZip;

        // the number of files is set when the items to export are known
        String title = toZip ? "MenuClass.ExportTreeToZip.Checked" : onlyChecked ? "MenuClass.ExportTree.Checked" : "MenuClass.ExportTree";
        progressDialog = new CopyProgressDialog(App.get(), Messages.getString(title), 0, Messages.getString("ExportFiles.Copying"),
                Messages.getString("ExportFiles.of"), Messages.getString(toZip ? "ExportToZIP.ConfirmCancel" : "ExportFiles.ConfirmCancel"),
                this::cancelExport);
        if (toZip) {
            progressDialog.setDestination(baseDir.getName(), baseDir.getAbsoluteFile().getParentFile());
        } else {
            progressDialog.setDestination(null, baseDir);
        }
        folderExport = new FolderExport(progressDialog, Messages.getString(title), baseDir);
    }

    private void cancelExport() {
        // too late if the ZIP file was already written to the end: its result is shown
        if (ended.compareAndSet(false, true)) {
            cancel(false);
            // the copy of a file to the folder stops at once
            folderExport.interruptCopy();
        }
    }

    // a folder is counted as a file without content
    private void startFile(IItem item, String name) {
        progressDialog.startFile(name, item.isDir() ? 0 : item.getLength() != null ? item.getLength() : -1);
    }

    private void endFile(boolean started) {
        if (!started) {
            // the item could not be read
            progressDialog.startFile("", 0);
        }
        progressDialog.endFile();
    }

    private int[] getItemsToExport(boolean allocated) {

        try {
            String textQuery = "*:*"; //$NON-NLS-1$
            if (baseDocId != root.docId) {
                Document doc = App.get().appCase.storedFields().document(baseDocId);

                String id = doc.get(IndexItem.ID);

                textQuery = IndexItem.PARENTIDs + ":" + id + " " + IndexItem.ID + ":" + id; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                String sourceUUID = doc.get(IndexItem.EVIDENCE_UUID);
                textQuery = IndexItem.EVIDENCE_UUID + ":" + sourceUUID + " && (" + textQuery + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }

            String activeStr = IndexItem.SUBITEM + ":false && " + IndexItem.CARVED + ":false && " + IndexItem.DELETED + ":false -" + BaseCarveTask.FILE_FRAGMENT + ":true";
            if (allocated)
                textQuery = "(" + textQuery + ") && (" + activeStr + ")";
            else
                textQuery = "(" + textQuery + ") AND NOT (" + activeStr + ")";

            IIPEDSearcher task = new IPEDSearcher(App.get().appCase, textQuery);
            IMultiSearchResult msr = task.multiSearch();
            if (onlyChecked) {
                msr = (MultiSearchResult) App.get().appCase.getMultiBookmarks().filterChecked(msr);
            }
            LuceneSearchResult result = MultiSearchResult.get(msr, App.get().appCase);

            return result.getLuceneIds();

        } catch (Exception e) {
            return new int[0];
        }
    }

    private void exportItem(int docId) {
        exportItem(docId, false);
    }

    private Object exportItem(int docId, boolean isParent) {

        Object exportedItem = null;
        if (docId == baseDocId) {
            exportedItem = exportItem(docId, baseDir, isParent);
            parentCache.put(docId, exportedItem);
        } else {
            try {
                Document doc = App.get().appCase.storedFields().document(docId);

                int parentDocId = root.docId;
                String parentIdStr = doc.get(IndexItem.PARENTID);
                if (parentIdStr != null) {
                    int parentId = Integer.parseInt(parentIdStr);
                    IIPEDSource source = App.get().appCase.getAtomicSource(docId);
                    int baseLuceneId = App.get().appCase.getBaseLuceneId(source);
                    parentDocId = source.getLuceneId(parentId) + baseLuceneId;
                }
                Object exportedParent = parentCache.get(parentDocId);
                if (exportedParent == null) {
                    exportedParent = exportItem(parentDocId, true);
                    parentCache.put(parentDocId, exportedParent);
                }

                exportedItem = exportItem(docId, exportedParent, isParent);

            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        return exportedItem;

    }

    private File getNonExistingFile(File dst) {
        int num = 1;
        String name = dst.getName();
        while (dst.exists()) {
            dst = new File(dst.getParentFile(), Util.concat(name, num++));
        }
        return dst;
    }

    private File getExistingOrNewDir(File dst) {
        int num = 1;
        String name = dst.getName();
        while (dst.exists() && !dst.isDirectory()) {
            dst = new File(dst.getParentFile(), Util.concat(name, num++));
        }
        return dst;
    }

    private Object exportItem(int docId, Object subdir, boolean isParent) {

        if (docId == root.docId || error)
            return null;

        if (subdir == null)
            subdir = baseDir;

        if (toZip)
            return exportItemToZip(docId, subdir, isParent);

        File dst = null;
        IItem item = null;
        boolean started = false;
        try {
            item = App.get().appCase.getItemByLuceneID(docId);

            String dstName = Util.getValidFilename(Util.getNameWithTrueExt(item));
            dst = new File((File) subdir, dstName);
            if (!isParent) {
                startFile(item, dstName);
                started = true;
            }

            if (item.isDir() || isParent) {
                if (!dst.isDirectory()) {
                    dst = getExistingOrNewDir(dst);
                    Files.createDirectories(dst.toPath());
                }
                if (item.getModDate() != null) {
                    dst.setLastModified(item.getModDate().getTime());
                }
            } else {
                LOGGER.info("Exporting file " + item.getPath());

                dst = getNonExistingFile(dst);
                // false if the export was cancelled: the loop of the items ends
                folderExport.copyItem(item, dst, this::isCancelled);
            }

        } catch (Exception e1) {
            e1.printStackTrace();
            // the export goes on, and its result tells that something was not exported
            folderExport.countFailure();

        } finally {
            if (item != null)
                item.dispose();
        }

        if (!isParent) {
            endFile(started);
        }
        return dst;
    }

    private String exportItemToZip(int docId, Object subdir, boolean isParent) {

        String dst = null;
        IItem item = null;
        boolean started = false;
        try {
            if (zip == null) {
                zip = new ZipExport(baseDir, progressDialog);
            }
            ZipArchiveOutputStream zaos = zip.getStream();

            item = App.get().appCase.getItemByLuceneID(docId);
            String dstName = item.getName().replace("/", "-").trim(); //$NON-NLS-1$ //$NON-NLS-2$
            if (dstName.isEmpty())
                dstName = "-";
            if (!isParent) {
                startFile(item, dstName);
                started = true;
            }

            dst = dstName;
            if (subdir != baseDir)
                dst = subdir + dstName;

            if (item.isDir() || isParent)
                dst += "/"; //$NON-NLS-1$

            ZipArchiveEntry entry = new ZipArchiveEntry(dst);

            if (item.getLength() != null)
                entry.setSize(item.getLength());

            ExportFilesToZip.fillZipDates(entry, item);

            zaos.putArchiveEntry(entry);

            if (!item.isDir() && !isParent) {
                LOGGER.info("Exporting file " + item.getPath());
                if (!zip.writeContent(item, this::isCancelled)) {
                    // the entry is incomplete: closing it would fail
                    return null;
                }
            }
            zaos.closeArchiveEntry();

        } catch (IOException e1) {
            failure = e1;
            error = true;
            e1.printStackTrace();

        } finally {
            if (item != null)
                item.dispose();
        }
        if (!isParent) {
            endFile(started);
        }
        return dst;
    }

    /**
     * Shows the error that ended an export. Must be called in the event dispatch
     * thread.
     */
    static void showError(Throwable e) {
        JOptionPane.showMessageDialog(App.get(), Messages.getString("ExportFileTree.ExportError") + "\n" + e.getMessage(), Messages.getString("Error"),
                JOptionPane.ERROR_MESSAGE);
    }

    @Override
    protected Boolean doInBackground() throws Exception {

        ArrayList<Integer> docIds = new ArrayList<Integer>();
        for (int docId : getItemsToExport(true))
            docIds.add(docId);
        for (int docId : getItemsToExport(false))
            docIds.add(docId);

        if (!docIds.isEmpty()) {
            progressDialog.setNumFiles(docIds.size());
            SwingUtilities.invokeLater(progressDialog::start);
            progressDialog.setTotalSize(CopyFiles.getTotalSize(docIds.stream().mapToInt(Integer::intValue).toArray()));
        }

        folderExport.start();
        boolean complete = false;
        try {
            for (int docId : docIds) {
                exportItem(docId);
                if (this.isCancelled() || error) {
                    break;
                }
            }
            if (!toZip) {
                // also when the export was cancelled, to show what was exported
                folderExport.showResult(this.isCancelled());

            } else if (zip != null && !this.isCancelled() && !error) {
                zip.finish();
                if (ended.compareAndSet(false, true)) {
                    // the export can not be cancelled anymore
                    zip.commit();
                    complete = true;
                    result = zip;
                }
            }

        } catch (IOException e) {
            // the end of the ZIP file could not be written, or it could not get its name
            e.printStackTrace();
            failure = e;

        } finally {
            if (zip != null && !complete) {
                // the export was cancelled or failed
                zip.discard();
            }
        }

        return null;
    }

    @Override
    protected void done() {
        // when the export is cancelled, this runs before the end of doInBackground()
        progressDialog.close();
        if (failure != null) {
            showError(failure);
        } else if (result != null) {
            result.showResult();
        }
    }

    /**
     * In the triage mode, adds the hash to the name of the exported ZIP file.
     *
     * @return the file, with its new name if it was renamed
     */
    public static File appendHashSuffixIfTriageMode(String hash, File file) {
        if (!App.triageGui)
            return file;
        String ext = ".zip";
        String path = file.getAbsolutePath();
        if (path.toLowerCase().endsWith(ext)) {
            path = path.substring(0, path.length() - ext.length());
        }
        File newFile = new File(path + "_MD5_" + hash + ext);
        return file.renameTo(newFile) ? newFile : file;
    }

    public static void saveFile(int baseDocId, boolean onlyChecked, boolean toZip) {
        try {
            File baseDir = toZip ? ExportDestinationChooser.chooseZipFile() : ExportDestinationChooser.chooseFolder();
            if (baseDir != null) {
                LOGGER.info("Exporting files to " + baseDir.getAbsolutePath());
                (new ExportFileTree(baseDir, baseDocId, onlyChecked, toZip)).execute();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

}
