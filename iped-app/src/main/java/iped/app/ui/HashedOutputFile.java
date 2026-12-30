package iped.app.ui;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.utils.IOUtil;

/**
 * File written by an export, with its MD5 and SHA-256 computed while it is
 * written, without reading it again at the end. The file must be written
 * sequentially.
 *
 * The content is written to a temporary file in the same folder, which takes
 * the name of the file only when the export ends: an existing file is kept if
 * the export is cancelled or fails, and an incomplete file never has the final
 * name.
 */
class HashedOutputFile {

    private static Logger LOGGER = LoggerFactory.getLogger(HashedOutputFile.class);

    // size of the blocks hashed while they are written
    static final int BLOCK_SIZE = 1 << 20;

    private static final String TEMP_SUFFIX = ".part";

    private final File file, temp;
    private final ParallelHashOutputStream hashes;
    private final OutputStream out;
    private String md5, sha256;

    /**
     * Creates the temporary file. An existing file is replaced only by
     * {@link #commit()}.
     */
    HashedOutputFile(File file) throws IOException {
        this.file = file;
        if (file.exists()) {
            // Fails now, and not after the whole content was written, if the existing file can not be
            // replaced: it is a folder, it is read only or it is open in another program. Nothing is written.
            new FileOutputStream(file, true).close();
        }
        temp = new File(file.getAbsolutePath() + TEMP_SUFFIX);
        hashes = new ParallelHashOutputStream(new FileOutputStream(temp), "MD5", "SHA-256");
        out = new BufferedOutputStream(hashes, BLOCK_SIZE);
    }

    File getFile() {
        return file;
    }

    /**
     * @return the stream to write the content of the file
     */
    OutputStream getStream() {
        return out;
    }

    /**
     * Ends the content of the file and its hashes. The file still has its temporary
     * name.
     */
    void finish() throws IOException {
        out.close();
        md5 = hashes.getHash(0);
        sha256 = hashes.getHash(1);
    }

    /**
     * Gives the file its name, replacing an existing file. Must be called after
     * {@link #finish()}.
     */
    void commit() throws IOException {
        try {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        LOGGER.info("MD5 of " + file.getAbsolutePath() + ": " + md5);
        LOGGER.info("SHA-256 of " + file.getAbsolutePath() + ": " + sha256);
    }

    /**
     * Removes the temporary file of an export that was cancelled or failed.
     */
    void discard() {
        IOUtil.closeQuietly(out);
        if (!temp.delete() && temp.exists()) {
            LOGGER.warn("Could not delete the incomplete file {}", temp.getAbsolutePath());
        }
    }

    /**
     * @return the MD5 of the file, after {@link #finish()}
     */
    String getMd5() {
        return md5;
    }

    /**
     * Adds the hashes of the file to the result shown when the export ends. Must be
     * called after {@link #finish()}.
     */
    void addHashRows(ExportResultPanel panel) {
        panel.addHashRow("MD5", md5);
        panel.addHashRow("SHA-256", sha256);
    }

}
