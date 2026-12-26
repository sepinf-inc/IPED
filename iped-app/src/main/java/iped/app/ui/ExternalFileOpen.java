package iped.app.ui;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import javax.swing.SwingUtilities;

import org.apache.commons.lang3.SystemUtils;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.ui.viewers.AttachmentSearcherImpl;
import iped.data.IItem;
import iped.exception.IPEDException;
import iped.parsers.mail.win10.Win10MailParser;
import iped.parsers.util.Util;
import iped.properties.ExtraProperties;
import iped.properties.MediaTypes;
import iped.utils.IOUtil;

public class ExternalFileOpen {

    private static Logger LOGGER = LoggerFactory.getLogger(ExternalFileOpen.class);

    public static void open(final int luceneId) {
        open(() -> App.get().appCase.getItemByLuceneID(luceneId), () -> CopyFiles.saveFile(luceneId));
    }

    /**
     * Opens an item shown in a viewer or in the player window with the external
     * program of its type, through a temporary file if it is not a file. If there
     * is none, it is saved where the user chooses, if it is the item selected.
     */
    public static void open(IItem item) {
        int luceneId = App.get().getLastSelectedDoc();
        open(() -> item, () -> {
            IItem selected = luceneId < 0 ? null : App.get().appCase.getItemByLuceneID(luceneId);
            if (selected != null && selected.getId() == item.getId()
                    && Objects.equals(selected.getPath(), item.getPath())) {
                CopyFiles.saveFile(luceneId);
            } else {
                LOGGER.info("No program to open " + item.getPath());
            }
        });
    }

    private static void open(Supplier<IItem> itemSupplier, Runnable actionIfNoProgram) {
        new Thread() {
            public void run() {
                IItem item = itemSupplier.get();
                String itemReferenceQuery = item.getMetadata().get(ExtraProperties.LINKED_ITEMS);
                if (itemReferenceQuery != null && (MediaTypes.isInstanceOf(item.getMediaType(), MediaTypes.METADATA_ENTRY) || MediaTypes.isInstanceOf(item.getMediaType(), Win10MailParser.WIN10_MAIL_ATTACH))) {
                    item = new AttachmentSearcherImpl().getItem(itemReferenceQuery);
                    if (item == null)
                        return;
                }
                try {
                    if (IOUtil.isToOpenExternally(item.getName(), item.getType())) {
                        LOGGER.info("Externally Opening file " + item.getPath()); //$NON-NLS-1$
                        File file = Util.getFileWithRightExt(item);
                        open(file);
                    }

                } catch (IOException e) {
                    e.printStackTrace();

                } catch (IPEDException e) {
                    SwingUtilities.invokeLater(actionIfNoProgram);
                }
            }
        }.start();
    }

    /**
     * Opens the folder of a file with the file manager of the operating system,
     * with the file selected if that is possible.
     */
    public static void showInFolder(File file) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE_FILE_DIR)) {
                Desktop.getDesktop().browseFileDirectory(file);
                return;
            }
            if (SystemUtils.IS_OS_WINDOWS) {
                // quoted here, or a path with a comma and without spaces would be split
                new ProcessBuilder("explorer.exe", "/select,", "\"" + file.getCanonicalPath() + "\"").start();
                return;
            }
            if (SystemUtils.IS_OS_LINUX) {
                // interface of the file managers of the Linux desktops
                Process process = new ProcessBuilder("gdbus", "call", "--session", "--dest", "org.freedesktop.FileManager1", "--object-path",
                        "/org/freedesktop/FileManager1", "--method", "org.freedesktop.FileManager1.ShowItems",
                        "[\"" + file.getCanonicalFile().toPath().toUri() + "\"]", "").redirectErrorStream(true)
                                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    return;
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Could not select {} in its folder: {}", file, e.toString());
        }
        open(file.getAbsoluteFile().getParentFile());
    }

    public static void open(File file) {
        try {
            if (file != null) {
                Desktop.getDesktop().open(file.getCanonicalFile());
            }

        } catch (Exception e) {
            // e.printStackTrace();
            try {
                if (System.getProperty("os.name").startsWith("Windows")) { //$NON-NLS-1$ //$NON-NLS-2$
                    Runtime.getRuntime().exec(new String[] { "rundll32", "SHELL32.DLL,ShellExec_RunDLL", //$NON-NLS-1$ //$NON-NLS-2$
                            "\"" + file.getCanonicalFile() + "\"" }); //$NON-NLS-1$ //$NON-NLS-2$
                } else {
                    Runtime.getRuntime().exec(new String[] { "xdg-open", file.toURI().toURL().toString() }); //$NON-NLS-1$
                }

            } catch (IOException e2) {
                e2.printStackTrace();
                throw new IPEDException(e2);
            }
        }
    }

}
