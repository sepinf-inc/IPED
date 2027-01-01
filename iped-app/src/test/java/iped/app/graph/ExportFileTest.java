package iped.app.graph;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ExportFileTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void exportFileOnlyReplacesTheDestinationWhenCommitted() throws Exception {
        File destination = folder.newFile("export.csv");
        Files.writeString(destination.toPath(), "previous");
        // failure or cancel in the middle of the export
        try (ExportFile file = new ExportFile(destination)) {
            file.getWriter().write("partial");
            file.getWriter().flush();
            assertEquals("previous", Files.readString(destination.toPath()));
        }
        assertEquals("previous", Files.readString(destination.toPath()));
        assertEquals(List.of(destination.getName()), List.of(folder.getRoot().list()));

        try (ExportFile file = new ExportFile(destination)) {
            file.getWriter().write("complete");
            file.commit();
        }
        assertEquals("complete", Files.readString(destination.toPath()));
        if (Files.getFileAttributeView(destination.toPath(), java.nio.file.attribute.PosixFileAttributeView.class) != null) {
            // the permissions of a file created by the user, not the ones of a temporary file
            File sample = folder.newFile("sample");
            assertEquals(Files.getPosixFilePermissions(sample.toPath()), Files.getPosixFilePermissions(destination.toPath()));
            assertEquals(true, sample.delete());
        }
        assertEquals(List.of(destination.getName()), List.of(folder.getRoot().list()));

        // a folder as destination is refused and stays as it was
        File dir = folder.newFolder("dir.csv");
        assertThrows(IOException.class, () -> new ExportFile(dir));
        assertEquals(0, dir.list().length);
    }
}
