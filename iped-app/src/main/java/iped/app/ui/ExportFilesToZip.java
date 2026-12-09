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
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import org.apache.commons.compress.archivers.zip.X000A_NTFS;
import org.apache.commons.compress.archivers.zip.X5455_ExtendedTimestamp;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItem;
import iped.engine.data.ItemId;

public class ExportFilesToZip extends SwingWorker<Boolean, Integer> {

    private static Logger LOGGER = LoggerFactory.getLogger(ExportFilesToZip.class);

    ArrayList<ItemId> uniqueIds;
    File file;
    private final CopyProgressDialog progressDialog;
    // the ZIP file, set only when it was written to the end
    private volatile ZipExport result;
    // error that ended the export, shown when the progress window is closed
    private volatile IOException failure;
    // set by the first of the two: the cancel or the end of the ZIP file
    private final AtomicBoolean ended = new AtomicBoolean();

    public ExportFilesToZip(File file, ArrayList<ItemId> uniqueIds) {
        if (!file.getName().toLowerCase().endsWith(".zip")) {
            file = new File(file.getAbsolutePath() + ".zip");
        }
        this.file = file;
        this.uniqueIds = uniqueIds;

        progressDialog = new CopyProgressDialog(App.get(), Messages.getString("MenuClass.ExportCheckedToZip"), uniqueIds.size(),
                Messages.getString("ExportFilesToZip.Copying"), Messages.getString("ExportFilesToZip.from"),
                Messages.getString("ExportToZIP.ConfirmCancel"), this::cancelExport);
        progressDialog.setDestination(file.getName(), file.getAbsoluteFile().getParentFile());
    }

    private void cancelExport() {
        // too late if the ZIP file was already written to the end: its result is shown
        if (ended.compareAndSet(false, true)) {
            cancel(false);
        }
    }

    @Override
    protected Boolean doInBackground() {

        LOGGER.info("Exporting files to " + file.getAbsolutePath());

        if (!uniqueIds.isEmpty()) {
            // Show the progress window before copying the first file, as this operation may
            // take a long time.
            SwingUtilities.invokeLater(progressDialog::start);
            progressDialog.setTotalSize(CopyFiles.getTotalSize(uniqueIds));
        }

        ZipExport zip = null;
        boolean complete = false;
        try {
            zip = new ZipExport(file, progressDialog);
            ZipArchiveOutputStream zaos = zip.getStream();
            int subdir = 0;
            int progress = 0;

            for (ItemId item : uniqueIds) {
                if (progress % 1000 == 0) {
                    subdir++;
                    ZipArchiveEntry entry = new ZipArchiveEntry(subdir + "/");
                    zaos.putArchiveEntry(entry);
                    zaos.closeArchiveEntry();
                }

                IItem e = App.get().appCase.getItemByItemId(item);
                String dstName = e.getName();
                // dstName += "." + doc.get(IndexItem.TYPE);

                ZipArchiveEntry entry = new ZipArchiveEntry(subdir + "/" + dstName);

                fillZipDates(entry, e);

                if (e.getLength() != null)
                    entry.setSize(e.getLength());

                zaos.putArchiveEntry(entry);

                LOGGER.info("Exporting file " + e.getPath());

                progressDialog.startFile(dstName, e.getLength() != null ? e.getLength() : -1);

                if (!zip.writeContent(e, this::isCancelled)) {
                    // the entry is incomplete: closing it would fail
                    break;
                }

                zaos.closeArchiveEntry();

                progress++;
                progressDialog.endFile();
            }
            if (!this.isCancelled()) {
                zip.finish();
                if (ended.compareAndSet(false, true)) {
                    // the export can not be cancelled anymore
                    zip.commit();
                    complete = true;
                    result = zip;
                }
            }

        } catch (IOException e) {
            e.printStackTrace();
            failure = e;

        } finally {
            if (!complete && zip != null) {
                // the export was cancelled or failed
                zip.discard();
            }
        }

        return null;
    }

    public static void fillZipDates(ZipArchiveEntry entry, IItem item) {

        try {
            X5455_ExtendedTimestamp extendedDates = new X5455_ExtendedTimestamp();
            X000A_NTFS ntfsDates = new X000A_NTFS();

            if (item.getAccessDate() != null) {
                entry.setLastAccessTime(FileTime.fromMillis(item.getAccessDate().getTime()));
                // above do not work until compress-1.17, so set manually:
                extendedDates.setAccessJavaTime(item.getAccessDate());
                extendedDates.setFlags(X5455_ExtendedTimestamp.ACCESS_TIME_BIT);
                ntfsDates.setAccessJavaTime(item.getAccessDate());
            }

            if (item.getCreationDate() != null) {
                entry.setCreationTime(FileTime.fromMillis(item.getCreationDate().getTime()));
                // above do not work until compress-1.17, so set manually:
                extendedDates.setCreateJavaTime(item.getCreationDate());
                extendedDates.setFlags(X5455_ExtendedTimestamp.CREATE_TIME_BIT);
                ntfsDates.setCreateJavaTime(item.getCreationDate());
            }

            if (item.getModDate() != null) {
                entry.setTime(item.getModDate().getTime());
                entry.setLastModifiedTime(FileTime.fromMillis(item.getModDate().getTime()));
                extendedDates.setModifyJavaTime(item.getModDate());
                extendedDates.setFlags(X5455_ExtendedTimestamp.MODIFY_TIME_BIT);
                ntfsDates.setModifyJavaTime(item.getModDate());
            }

            entry.addExtraField(extendedDates);
            entry.addExtraField(ntfsDates);

        } catch (Exception e) {
            LOGGER.error("Error exporting Dates of item {} to ZIP package: {}", item.getPath(), e.toString());
        }

    }

    @Override
    protected void done() {
        progressDialog.close();
        // when the export is cancelled, this runs before the end of doInBackground()
        if (failure != null) {
            ExportFileTree.showError(failure);
        } else if (result != null) {
            result.showResult();
        }
    }

}
