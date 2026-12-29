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
import java.util.Arrays;
import java.util.List;

import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import org.apache.lucene.index.NumericDocValues;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItem;
import iped.data.IItemId;
import iped.engine.task.index.IndexItem;
import iped.engine.util.Util;

public class CopyFiles extends SwingWorker<Boolean, Integer> {

    private static Logger LOGGER = LoggerFactory.getLogger(CopyFiles.class);

    private final ArrayList<IItemId> uniqueIds;
    private final File dir;
    private File subdir;
    private final CopyProgressDialog progressDialog;

    private final FolderExport folderExport;

    public CopyFiles(File dir, ArrayList<IItemId> uniqueIds) {
        this.dir = dir;
        this.subdir = dir;
        this.uniqueIds = uniqueIds;

        progressDialog = new CopyProgressDialog(App.get(), Messages.getString("ExportFiles.Title"), uniqueIds.size(),
                Messages.getString("ExportFiles.Copying"), Messages.getString("ExportFiles.of"), Messages.getString("ExportFiles.ConfirmCancel"),
                this::cancelExport);
        progressDialog.setDestination(null, dir);
        folderExport = new FolderExport(progressDialog, Messages.getString("ExportFiles.Title"), dir);
    }

    private void cancelExport() {
        cancel(false);
        folderExport.interruptCopy();
    }

    @Override
    protected Boolean doInBackground() throws Exception {

        LOGGER.info("Exporting files to " + dir.getAbsolutePath());
        dir.mkdirs();

        if (!uniqueIds.isEmpty()) {
            // Show the progress window before copying the first file, as this operation may
            // take a long time.
            SwingUtilities.invokeLater(progressDialog::start);
            progressDialog.setTotalSize(getTotalSize(uniqueIds));
        }

        folderExport.start();
        // error that ended the export
        IOException failure = null;
        int progress = 0, subdirCount = 1;
        for (IItemId item : uniqueIds) {
            File dst = null;
            try {
                if (progress % 1000 == 0 && progress > 0) {
                    do {
                        subdir = new File(dir, Integer.toString(subdirCount++));
                    } while (subdir.exists());
                    Files.createDirectory(subdir.toPath());
                }

                IItem e = App.get().appCase.getItemByItemId(item);
                String dstName = Util.getValidFilename(Util.getNameWithTrueExt(e));

                dst = new File(subdir, dstName);
                int num = 1;
                while (dst.exists()) {
                    dst = new File(subdir, Util.concat(dstName, num++));
                }

                LOGGER.info("Exporting file " + e.getPath());

                progressDialog.startFile(dst.getName(), e.getLength() != null ? e.getLength() : -1);

                if (!folderExport.copyItem(e, dst, this::isCancelled)) {
                    break;
                }

            } catch (IOException e1) {
                e1.printStackTrace();
                failure = e1;
                break;
            }

            progress++;
            progressDialog.endFile();

            if (this.isCancelled()) {
                break;
            }
        }
        // also when the export was cancelled or failed, to show what was exported
        folderExport.showResult(this.isCancelled(), failure);

        return null;
    }

    @Override
    protected void done() {
        // runs in the event dispatch thread, after the window was shown
        progressDialog.close();
    }

    /**
     * Sums the sizes of the items, read from the index.
     * 
     * @return the total size, -1 if it could not be read
     */
    static long getTotalSize(List<? extends IItemId> ids) {
        int[] docs = new int[ids.size()];
        for (int i = 0; i < docs.length; i++) {
            docs[i] = App.get().appCase.getLuceneId(ids.get(i));
        }
        return getTotalSize(docs);
    }

    /**
     * @param luceneIds
     *            documents of the items, sorted by this method
     * @return the sum of the sizes of the items, or -1 if it could not be read
     */
    static long getTotalSize(int[] luceneIds) {
        try {
            // the values must be read in the order of the documents
            int[] docs = luceneIds;
            Arrays.sort(docs);
            NumericDocValues lengths = App.get().appCase.getLeafReader().getNumericDocValues(IndexItem.LENGTH);
            long total = 0;
            if (lengths != null) {
                for (int i = 0; i < docs.length; i++) {
                    if (lengths.advanceExact(docs[i])) {
                        total += lengths.longValue();
                    }
                }
            }
            return total;

        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not read the total size of the exported items: {}", e.toString());
            return -1;
        }
    }

    public static void saveFile(int docId) {
        try {
            ArrayList<IItemId> uniqueDoc = new ArrayList<IItemId>();
            uniqueDoc.add(App.get().appCase.getItemId(docId));

            // a single file: the usual folders are never empty
            File dir = ExportDestinationChooser.chooseFolder(false);
            if (dir != null) {
                (new CopyFiles(dir, uniqueDoc)).execute();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
