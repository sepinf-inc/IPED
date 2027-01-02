package iped.app.timelinegraph.cache.persistance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeFalse;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.app.timelinegraph.cache.TimeIndexedMap;

public class CacheVersionTest {

    private static final int FORMER_VERSION = 1;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File day;
    private File hour;

    @Before
    public void createFolders() throws IOException {
        day = new File(folder.newFolder("Day"), "0");
        hour = new File(folder.newFolder("Hour"), "0");
    }

    @Test
    public void currentVersionIsUsed() throws IOException {
        write(day, CacheVersion.CURRENT);
        write(hour, CacheVersion.CURRENT);
        new TimeIndexedMap().setIndexFile("Day", folder.getRoot());
        new TimeIndexedMap().setIndexFile("Hour", folder.getRoot());
    }

    @Test
    public void onlyTheDaysOfTheFormerVersionAreCreatedAgain() throws IOException {
        write(day, FORMER_VERSION);
        write(hour, FORMER_VERSION);
        assertThrows(IOException.class, () -> new TimeIndexedMap().setIndexFile("Day", folder.getRoot()));
        new TimeIndexedMap().setIndexFile("Hour", folder.getRoot());
    }

    @Test
    public void incompleteFilesAreNeverUsed() throws IOException {
        write(day, CacheVersion.INCOMPLETE);
        write(hour, CacheVersion.INCOMPLETE);
        assertThrows(IOException.class, () -> new TimeIndexedMap().setIndexFile("Day", folder.getRoot()));
        assertThrows(IOException.class, () -> new TimeIndexedMap().setIndexFile("Hour", folder.getRoot()));
    }

    @Test
    public void formerVersionIsUsedIfItCanNotBeReplaced() throws IOException {
        write(day, FORMER_VERSION);
        day.setWritable(false);
        assumeFalse("user can write to any file", Files.isWritable(day.toPath()));
        assertEquals(true, CacheVersion.canBeUsed("Day", day));
    }

    private static void write(File file, int version) throws IOException {
        try (DataOutputStream dos = new DataOutputStream(new FileOutputStream(file))) {
            dos.writeShort(version);
        }
    }
}
