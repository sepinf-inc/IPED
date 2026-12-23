package iped.app.ui;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.swing.JFileChooser;
import javax.swing.filechooser.FileFilter;

/**
 * Asks for the destination of an export, of files or of their properties. All
 * the exports start in the folder used by the last one.
 */
class ExportDestinationChooser {

    private static File lastDir;

    private static File getStartDir() {
        if (lastDir != null && lastDir.isDirectory()) {
            return lastDir;
        }
        // default folder of exported data, used in the triage
        File exportedDataDir = new File(Messages.getString("ExportToZIP.DefaultPath"));
        if (exportedDataDir.exists()) {
            return exportedDataDir;
        }
        return App.get().appCase.getAtomicSourceBySourceId(0).getModuleDir().getParentFile();
    }

    /**
     * Asks for a folder. Files are never overwritten: if the folder is not empty,
     * warns that the exported files with the name of an existing one are renamed.
     *
     * @return the folder, or null if the user gave up
     */
    static File chooseFolder() {
        return chooseFolder(true);
    }

    /**
     * @param warnIfNotEmpty
     *            false to accept a folder that is not empty without asking
     */
    static File chooseFolder(boolean warnIfNotEmpty) {
        JFileChooser chooser = new AppFileChooser();
        chooser.setCurrentDirectory(getStartDir());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        while (chooser.showSaveDialog(App.get()) == JFileChooser.APPROVE_OPTION) {
            File dir = chooser.getSelectedFile();
            if (!warnIfNotEmpty || isEmpty(dir) || ConfirmDialog.yesNo(App.get(), Messages.getString("ExportFiles.FolderNotEmptyText"),
                    Messages.getString("ExportFiles.FolderNotEmptyTitle"), true)) {
                lastDir = chooser.getCurrentDirectory();
                return dir;
            }
            // another folder can be chosen
        }
        return null;
    }

    private static boolean isEmpty(File dir) {
        if (dir.isDirectory()) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir.toPath())) {
                return !files.iterator().hasNext();
            } catch (IOException e) {
                // the export itself reports that the folder can not be used
            }
        }
        return true;
    }

    /**
     * Asks for a ZIP file, with the confirmation to replace an existing one.
     *
     * @return the file, with the extension, or null if the user gave up
     */
    static File chooseZipFile() {
        return chooseFile(".zip", Messages.getString("ExportToZIP.DefaultName"), null);
    }

    /**
     * Asks for a file to be written, with the confirmation to replace an existing
     * one.
     *
     * @param extension
     *            extension added to the chosen name when it is missing, like ".csv"
     * @param defaultName
     *            name suggested for the file, may be null
     * @param filter
     *            filter of the files listed, may be null
     * @return the file, with the extension, or null if the user gave up
     */
    static File chooseFile(String extension, String defaultName, FileFilter filter) {
        OverwriteConfirmFileChooser chooser = new OverwriteConfirmFileChooser(extension);
        chooser.setCurrentDirectory(getStartDir());
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        if (filter != null) {
            chooser.setFileFilter(filter);
        }
        if (defaultName != null) {
            chooser.setSelectedFile(new File(defaultName));
        }
        if (chooser.showSaveDialog(App.get()) == JFileChooser.APPROVE_OPTION) {
            lastDir = chooser.getCurrentDirectory();
            return chooser.getFileToSave();
        }
        return null;
    }

}
