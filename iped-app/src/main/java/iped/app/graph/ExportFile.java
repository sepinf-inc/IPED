package iped.app.graph;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * A file that is only written to its destination when the export is complete:
 * the content goes to a temporary file next to it, which replaces the
 * destination in {@link #commit()}. When it is closed without that, because
 * the export failed or was cancelled, the temporary file is removed and a file
 * that was already in the destination is kept as it was.
 */
class ExportFile implements Closeable {

    private final Path destination;
    private final Path temp;
    private final Writer writer;
    private boolean committed;

    ExportFile(File destination) throws IOException {
        this.destination = destination.toPath().toAbsolutePath();
        if (Files.isDirectory(this.destination)) {
            throw new IOException("The destination is a folder: " + this.destination);
        }
        this.temp = Files.createTempFile(this.destination.getParent(), this.destination.getFileName() + "-", ".tmp");
        try {
            this.writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(temp);
            throw e;
        }
    }

    Writer getWriter() {
        return writer;
    }

    /**
     * Finishes the file and puts it in the destination, replacing a previous one.
     */
    void commit() throws IOException {
        writer.close();
        try {
            Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
        }
        committed = true;
    }

    @Override
    public void close() throws IOException {
        if (!committed) {
            try {
                writer.close();
            } catch (IOException e) {
                // the file is discarded
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }
}
