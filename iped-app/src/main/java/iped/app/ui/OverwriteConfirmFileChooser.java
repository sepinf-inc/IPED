package iped.app.ui;

import java.io.File;

import javax.swing.JFileChooser;

/**
 * File chooser that asks before saving to a file that already exists, which the
 * Swing file chooser does not do.
 */
public class OverwriteConfirmFileChooser extends JFileChooser {

    private static final long serialVersionUID = 1L;

    private final String extension;

    /**
     * @param extension
     *            extension added to the chosen name when it is missing, like
     *            ".zip", or null
     */
    public OverwriteConfirmFileChooser(String extension) {
        this.extension = extension;
    }

    /**
     * @return the chosen file, with the extension
     */
    public File getFileToSave() {
        File file = getSelectedFile();
        if (file != null && extension != null && !file.getName().toLowerCase().endsWith(extension)) {
            file = new File(file.getAbsolutePath() + extension);
        }
        return file;
    }

    @Override
    public void approveSelection() {
        File file = getFileToSave();
        if (file != null && file.isFile() && getDialogType() == SAVE_DIALOG
                && !ConfirmDialog.yesNo(this, Messages.getString("ExportToZIP.FileAlreadyExistsMessageText"),
                        Messages.getString("ExportToZIP.FileAlreadyExistsMessageTitle"))) {
            // another name can be chosen
            return;
        }
        super.approveSelection();
    }

}
