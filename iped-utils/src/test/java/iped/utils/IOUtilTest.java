package iped.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class IOUtilTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void testDeleteReadOnlyFile() throws IOException {
        File file = folder.newFile();
        Files.write(file.toPath(), new byte[] { 1, 2, 3 });
        assertTrue(file.setReadOnly());

        assertTrue(IOUtil.deleteFile(file));
        assertFalse(file.exists());

        // nothing to delete
        assertFalse(IOUtil.deleteFile(file));
    }

    @Test
    public void testDeleteDirectoryWithReadOnlyFiles() throws IOException {
        File dir = folder.newFolder();
        File sub = new File(dir, "sub");
        assertTrue(sub.mkdir());
        File file = new File(sub, "file.txt");
        Files.write(file.toPath(), new byte[] { 1, 2, 3 });
        assertTrue(file.setReadOnly());

        IOUtil.deleteDirectory(dir, false);
        assertFalse(dir.exists());
    }

}
