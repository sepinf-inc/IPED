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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import org.apache.lucene.index.NumericDocValues;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItem;
import iped.data.IItemId;
import iped.engine.task.index.IndexItem;
import iped.engine.util.Util;
import iped.utils.IOUtil;

public class CopyFiles extends SwingWorker<Boolean, Integer> {

    private static Logger LOGGER = LoggerFactory.getLogger(CopyFiles.class);

    private final ArrayList<IItemId> uniqueIds;
    private final File dir;
    private File subdir;
    private final CopyProgressDialog progressDialog;

    public CopyFiles(File dir, ArrayList<IItemId> uniqueIds) {
        this.dir = dir;
        this.subdir = dir;
        this.uniqueIds = uniqueIds;

        progressDialog = new CopyProgressDialog(App.get(), Messages.getString("MenuClass.ExportItens"), uniqueIds.size(),
                Messages.getString("ExportFiles.Copying"), Messages.getString("ExportFiles.of"), () -> cancel(true));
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

        int progress = 0, subdirCount = 1;
        for (IItemId item : uniqueIds) {
            File dst = null;
            try {
                if (progress % 1000 == 0 && progress > 0) {
                    do {
                        subdir = new File(dir, Integer.toString(subdirCount++));
                    } while (!subdir.mkdir());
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

                IOUtil.copyItemToPath(e, dst.toPath(), progressDialog::setFileCopied);

                if (e.getModDate() != null)
                    dst.setLastModified(e.getModDate().getTime());

            } catch (IOException e1) {
                if (this.isCancelled()) {
                    // the copy was interrupted by the user: the incomplete file is removed
                    if (dst != null) {
                        dst.delete();
                    }
                    break;
                }
                e1.printStackTrace();
                ExportFileTree.showErrorMessage(e1);
                break;
            }

            progress++;
            progressDialog.endFile();

            if (this.isCancelled()) {
                break;
            }
        }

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
        try {
            // the values must be read in the order of the documents
            int[] docs = new int[ids.size()];
            for (int i = 0; i < docs.length; i++) {
                docs[i] = App.get().appCase.getLuceneId(ids.get(i));
            }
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

            JFileChooser fileChooser = new JFileChooser();
            fileChooser.setFileFilter(null);
            fileChooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (fileChooser.showSaveDialog(App.get()) == JFileChooser.APPROVE_OPTION) {
                File dir = fileChooser.getSelectedFile();
                (new CopyFiles(dir, uniqueDoc)).execute();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
