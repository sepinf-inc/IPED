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
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.TimeZone;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.JOptionPane;
import javax.swing.SwingWorker;
import javax.swing.Timer;

import org.apache.lucene.document.Document;

import iped.data.IItemId;
import iped.engine.lucene.analysis.CategoryTokenizer;
import iped.engine.task.index.IndexItem;
import iped.engine.util.Util;
import iped.localization.LocaleResolver;
import iped.utils.DateUtil;

public class CopyProperties extends SwingWorker<Boolean, Integer> {

    // the progress window is shown only if the export takes longer than this
    private static final int PROGRESS_DELAY_MILLIS = 500;

    ArrayList<Integer> uniqueIds;
    ArrayList<String> fields;
    private final CopyProgressDialog progressDialog;
    private final Timer showProgress;
    File file;
    // rows written to the file, shown at the end
    private volatile int exportedItems;
    // set by the worker thread when the file is complete
    private volatile HashedOutputFile result;
    // set by the first of the two: the cancel or the end of the file
    private final AtomicBoolean ended = new AtomicBoolean();

    public CopyProperties(File file, ArrayList<Integer> uniqueIds, ArrayList<String> fields) {
        this.file = file;
        this.uniqueIds = uniqueIds;
        this.fields = fields;

        progressDialog = new CopyProgressDialog(App.get(), Messages.getString("CopyProperties.Title"), uniqueIds.size(),
                Messages.getString("CopyProperties.Copying"), Messages.getString("CopyProperties.from"), Messages.getString("CopyProperties.ConfirmCancel"),
                this::cancelExport);
        progressDialog.setItemsOnly();
        progressDialog.setDestination(file.getName(), file.getAbsoluteFile().getParentFile());
        showProgress = new Timer(PROGRESS_DELAY_MILLIS, e -> progressDialog.start());
        showProgress.setRepeats(false);
        showProgress.start();
    }

    private void cancelExport() {
        // too late if the file was already written to the end: its result is shown
        if (ended.compareAndSet(false, true)) {
            cancel(false);
        }
    }

    @Override
    protected Boolean doInBackground() throws Exception {

        // nothing is removed if the file can not be created
        HashedOutputFile output = new HashedOutputFile(file);
        boolean complete = false;
        try {
            byte[] utf8bom = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
            output.getStream().write(utf8bom);
            OutputStreamWriter writer = new OutputStreamWriter(output.getStream(), StandardCharsets.UTF_8);
            writeItems(writer);
            writer.flush();
            if (!this.isCancelled()) {
                output.finish();
                if (ended.compareAndSet(false, true)) {
                    // the export can not be cancelled anymore
                    output.commit();
                    complete = true;
                    result = output;
                }
            }

        } finally {
            if (!complete) {
                // the export was cancelled or failed
                output.discard();
            }
        }
        return null;
    }

    private void writeItems(OutputStreamWriter writer) throws IOException {

        if (fields == null || fields.isEmpty()) {
            fields = new ArrayList<String>();
            for (String field : ResultTableModel.fields) {
                fields.add(field);
            }
        }

        for (int col = 0; col < fields.size(); col++) {
            writer.write("\"" + fields.get(col).toUpperCase() + "\"" + Messages.getString("CopyProperties.CSVDelimiter")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        writer.write("\r\n"); //$NON-NLS-1$

        SimpleDateFormat df = new SimpleDateFormat(Messages.getString("CopyProperties.CSVDateFormat")); //$NON-NLS-1$
        df.setTimeZone(TimeZone.getTimeZone("GMT")); //$NON-NLS-1$
        for (Integer docId : uniqueIds) {
            // waits while the user is asked to confirm the cancel
            progressDialog.awaitPause();
            progressDialog.itemDone();
            // an item that can not be read is left out, but an error writing the file ends the export
            StringBuilder row = new StringBuilder();
            try {
                Document doc = App.get().appCase.storedFields().document(docId);
                for (int col = 0; col < fields.size(); col++) {
                    String[] values = new String[1];
                    String field = fields.get(col);
                    if (!field.equals(ResultTableModel.BOOKMARK_COL)) {
                        values = doc.getValues(fields.get(col));
                    } else {
                        IItemId item = App.get().appCase.getItemId(docId);
                        values[0] = Util.concatStrings(App.get().appCase.getMultiBookmarks().getBookmarkList(item));
                    }
                    if (values.length > 0 && values[0] == null)
                        values[0] = ""; //$NON-NLS-1$

                    if (field.equals(IndexItem.CATEGORY))
                        for (String val : values)
                            val = val.replace("" + CategoryTokenizer.SEPARATOR, " | "); //$NON-NLS-1$ //$NON-NLS-2$

                    if (values.length > 0 && !values[0].isEmpty() && (field.equals(IndexItem.ACCESSED) || field.equals(IndexItem.CREATED) || field.equals(IndexItem.MODIFIED) || field.equals(IndexItem.CHANGED))) {
                        values[0] = df.format(DateUtil.stringToDate(values[0]));
                    }
                    String value = ""; //$NON-NLS-1$
                    for (int i = 0; i < values.length; i++) {
                        if (i != 0)
                            value += " | "; //$NON-NLS-1$
                        value += values[i];
                    }

                    String escapedVal = value.replace("\"", "\"\"").replaceAll("\r|\n", " "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    row.append("\"" + escapedVal + "\"" + Messages.getString("CopyProperties.CSVDelimiter"));
                }
                row.append("\r\n");

            } catch (Exception e1) {
                e1.printStackTrace();
                continue;
            }
            writer.write(row.toString());
            exportedItems = exportedItems + 1;

            if (this.isCancelled()) {
                break;
            }
        }
    }

    @Override
    protected void done() {
        showProgress.stop();
        progressDialog.close();
        if (this.isCancelled()) {
            return;
        }
        try {
            get();

        } catch (InterruptedException e) {
            return;

        } catch (ExecutionException e) {
            e.getCause().printStackTrace();
            ExportFileTree.showError(e.getCause());
            return;
        }
        if (result == null) {
            // cancelled when it was ending
            return;
        }
        ExportResultPanel panel = ExportResultPanel.forFile(file);
        panel.addRow(Messages.getString("CopyProperties.ResultItems"), NumberFormat.getIntegerInstance(LocaleResolver.getLocale()).format(exportedItems));
        result.addHashRows(panel);
        panel.show(Messages.getString("CopyProperties.ResultTitle"), JOptionPane.INFORMATION_MESSAGE);
    }

}
