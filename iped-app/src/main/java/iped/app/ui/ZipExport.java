package iped.app.ui;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.BooleanSupplier;

import javax.swing.JOptionPane;

import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;

import iped.data.IItem;
import iped.utils.IOUtil;

/**
 * Steps shared by the exports of files to a ZIP file: the file with its hashes,
 * the content of each entry, with its progress, the removal of an incomplete
 * file and the result shown when the export ends.
 */
class ZipExport {

    private final CopyProgressDialog progressDialog;
    private final HashedOutputFile output;
    private final ZipArchiveOutputStream zaos;
    // block read from the items
    private final byte[] buf = new byte[HashedOutputFile.BLOCK_SIZE];

    /**
     * Creates the ZIP file, replacing an existing one.
     */
    ZipExport(File file, CopyProgressDialog progressDialog) throws IOException {
        this.progressDialog = progressDialog;
        output = new HashedOutputFile(file);
        zaos = new ZipArchiveOutputStream(output.getStream());
    }

    ZipArchiveOutputStream getStream() {
        return zaos;
    }

    /**
     * Writes the content of an item to the open entry, reporting the progress and
     * waiting while the user is asked to confirm the cancel. If the item can not be
     * read to the end, the entry is left with what was read.
     *
     * @param cancelled
     *            tells if the user cancelled the export
     * @return false if the export was cancelled: the entry is incomplete and can
     *         not be closed
     * @throws IOException
     *             if the ZIP file can not be written
     */
    boolean writeContent(IItem item, BooleanSupplier cancelled) throws IOException {
        IOException writeError = null;
        try (InputStream in = item.getBufferedInputStream()) {
            int len = 0;
            long copied = 0;
            while (!cancelled.getAsBoolean() && (len = in.read(buf)) != -1) {
                progressDialog.awaitPause();
                try {
                    zaos.write(buf, 0, len);
                } catch (IOException e) {
                    writeError = e;
                    break;
                }
                progressDialog.setFileCopied(copied += len);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        if (writeError != null) {
            throw writeError;
        }
        return !cancelled.getAsBoolean();
    }

    /**
     * Ends the ZIP file and its hashes.
     */
    void finish() throws IOException {
        zaos.close();
        output.finish();
    }

    /**
     * Gives the ZIP file its name, replacing an existing file. Must be called after
     * {@link #finish()}.
     */
    void commit() throws IOException {
        output.commit();
    }

    /**
     * Removes the incomplete ZIP file of an export that was cancelled or failed.
     */
    void discard() {
        // closing the ZIP stream fails if an entry was left open, but it always closes the file
        IOUtil.closeQuietly(zaos);
        output.discard();
    }

    /**
     * Shows the name, the size, the folder and the hashes of the ZIP file. Must be
     * called in the event dispatch thread, after {@link #finish()}.
     */
    void showResult() {
        File result = ExportFileTree.appendHashSuffixIfTriageMode(output.getMd5(), output.getFile());

        ExportResultPanel panel = ExportResultPanel.forFile(result);
        output.addHashRows(panel);
        panel.show(Messages.getString("ExportToZIP.ResultTitle"), JOptionPane.INFORMATION_MESSAGE);
    }

}
