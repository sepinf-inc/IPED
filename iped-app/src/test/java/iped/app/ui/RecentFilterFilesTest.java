package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public class RecentFilterFilesTest {

    @Test
    public void keepsManagerAndCombinedHistoriesInCaseDirectory() throws Exception {
        Path directory = Files.createTempDirectory("iped-recent-filters-");
        Path managerFile = Files.createFile(directory.resolve("manager.ipedfilter"));
        Path combinedFile = Files.createFile(directory.resolve("combined.ipedfilter"));
        RecentFilterFiles history = new RecentFilterFiles(directory.toFile(), directory.resolve("cookie").toFile());

        history.remember(managerFile.toFile(), false);
        history.remember(combinedFile.toFile(), true);
        history.remember(managerFile.toFile(), false);

        assertEquals(managerFile.toFile(), history.get(false).get(0));
        assertEquals(1, history.get(false).stream().filter(managerFile.toFile()::equals).count());
        assertEquals(combinedFile.toFile(), history.get(true).get(0));
        assertTrue(Files.isRegularFile(directory.resolve("recent-filters.properties")));
    }

    @Test
    public void usesTemporaryFileWhenCaseStateCannotBeWritten() throws Exception {
        Path directory = Files.createTempDirectory("iped-recent-filters-protected-");
        Path filterFile = Files.createFile(directory.resolve("filter.ipedfilter"));
        // A directory in the state file's place makes writing there fail on every platform.
        Files.createDirectory(directory.resolve("recent-filters.properties"));
        File cookie = directory.resolve("cookie").toFile();
        RecentFilterFiles history = new RecentFilterFiles(directory.toFile(), cookie);

        history.remember(filterFile.toFile(), false);

        assertTrue(cookie.isFile());
        assertEquals(filterFile.toFile(), new RecentFilterFiles(directory.toFile(), cookie).get(false).get(0));
    }
}
