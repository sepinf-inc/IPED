package iped.app.ui;

import java.io.File;
import java.io.IOException;
import java.text.NumberFormat;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import iped.data.IItem;
import iped.localization.LocaleResolver;
import iped.utils.IOUtil;

/**
 * Steps shared by the exports of files to a folder: the copy of each file, with
 * its progress, and the result shown when the export ends or is cancelled.
 *
 * It is used by the thread that copies the files, which asks to show the result
 * when it has nothing else to do, so that an incomplete file was already
 * removed.
 */
class FolderExport {

    private final CopyProgressDialog progressDialog;
    private final String title;
    private final File dir;
    private long startNanos;
    private int files;
    private long bytes;
    private int failures;
    // thread copying a file at this moment
    private Thread copyThread;

    /**
     * @param title
     *            localized title of the window with the result
     */
    FolderExport(CopyProgressDialog progressDialog, String title, File dir) {
        this.progressDialog = progressDialog;
        this.title = title;
        this.dir = dir;
    }

    void start() {
        startNanos = System.nanoTime();
    }

    /**
     * Copies the content of an item to a new file, reporting the progress and
     * waiting while the user is asked to confirm the cancel.
     *
     * @param cancelled
     *            tells if the user cancelled the export
     * @return false if the export was cancelled: the incomplete file was removed
     */
    boolean copyItem(IItem item, File dst, BooleanSupplier cancelled) throws IOException {
        synchronized (this) {
            copyThread = Thread.currentThread();
        }
        try {
            return copy(item, dst, cancelled);

        } finally {
            synchronized (this) {
                copyThread = null;
                // an interrupt that came too late must not reach what the thread does next
                Thread.interrupted();
            }
        }
    }

    /**
     * Interrupts the copy of the file being copied, so that a cancelled export
     * stops at once. Only the copy is interrupted, never the other operations of
     * the thread, like reading the index of the case. Must be called after the
     * export was marked as cancelled.
     */
    synchronized void interruptCopy() {
        if (copyThread != null) {
            copyThread.interrupt();
        }
    }

    private boolean copy(IItem item, File dst, BooleanSupplier cancelled) throws IOException {
        progressDialog.awaitPause();
        try {
            IOUtil.copyItemToPath(item, dst.toPath(), copied -> {
                progressDialog.setFileCopied(copied);
                progressDialog.awaitPause();
                if (cancelled.getAsBoolean()) {
                    throw new CancellationException();
                }
            });
        } catch (CancellationException e) {
            dst.delete();
            return false;

        } catch (IOException e) {
            // the file is incomplete
            dst.delete();
            if (cancelled.getAsBoolean()) {
                // the copy was interrupted by the cancel
                return false;
            }
            throw e;
        }
        if (item.getModDate() != null) {
            dst.setLastModified(item.getModDate().getTime());
        }
        files++;
        if (item.getLength() != null) {
            bytes += item.getLength();
        }
        return true;
    }

    /**
     * Counts an item that could not be exported, told in the result of the export.
     */
    void countFailure() {
        failures++;
    }

    void showResult(boolean cancelled) {
        showResult(cancelled, null);
    }

    /**
     * @param error
     *            error that ended the export, shown before the result, or null
     */
    void showResult(boolean cancelled, IOException error) {
        long endNanos = System.nanoTime();
        int files = this.files;
        long bytes = this.bytes;
        int failures = this.failures;
        SwingUtilities.invokeLater(() -> {
            // the time spent in the question that cancelled the export is known only now
            long seconds = Math.max(0, endNanos - startNanos - progressDialog.getPausedNanos()) / 1_000_000_000L;
            progressDialog.close();
            if (error != null) {
                ExportFileTree.showError(error);
            }
            String header = error != null ? "ExportFiles.SummaryError" : cancelled ? "ExportFiles.SummaryCancelled" : "ExportFiles.SummaryFinished";
            ExportResultPanel panel = new ExportResultPanel(Messages.getString(header));
            panel.addFolderRow(Messages.getString("CopyProgressDialog.DestinationFolder"), dir, null);
            NumberFormat format = NumberFormat.getIntegerInstance(LocaleResolver.getLocale());
            panel.addRow(Messages.getString("ExportFiles.SummaryFiles"), format.format(files));
            if (failures > 0) {
                panel.addRow(Messages.getString("ExportFiles.SummaryFailed"), format.format(failures));
            }
            panel.addRow(Messages.getString("ExportFiles.SummarySize"), CopyProgressDialog.formatSize(bytes));
            panel.addRow(Messages.getString("ExportFiles.SummaryTime"), formatElapsed(seconds));
            panel.show(title, cancelled || failures > 0 || error != null ? JOptionPane.WARNING_MESSAGE : JOptionPane.INFORMATION_MESSAGE);
        });
    }

    private static String formatElapsed(long seconds) {
        if (seconds < 1) {
            return "< 1 s";
        }
        if (seconds < 60) {
            return seconds + " s";
        }
        if (seconds < 3600) {
            return seconds / 60 + " min " + seconds % 60 + " s";
        }
        return seconds / 3600 + " h " + seconds % 3600 / 60 + " min";
    }

}
