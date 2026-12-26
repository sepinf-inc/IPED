package iped.parsers.signal;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import iped.data.IItemReader;
import junit.framework.TestCase;

public class SignalFilesTest extends TestCase {

    private static final String DATA = "/data/data/org.thoughtcrime.securesms/";
    private static final String USER = "/data/user/0/org.thoughtcrime.securesms/";

    private static IItemReader item(String path) {
        IItemReader item = mock(IItemReader.class);
        when(item.getPath()).thenReturn(path);
        return item;
    }

    public void testAppFolderIsLookedUpUnderBothNames() {
        // Extractions list the data folder as /data/data or /data/user/0, the databases
        // under one and app_parts under the other at times
        assertEquals(List.of(USER + "app_parts/", DATA + "app_parts/"),
                SignalFiles.appFolderAliases(USER + "app_parts/"));
        assertEquals(List.of("/sdcard/x/"), SignalFiles.appFolderAliases("/sdcard/x/"));
    }

    public void testRelativePathIgnoresCase() {
        List<String> folders = SignalFiles.appFolderAliases(USER + "app_parts/");
        assertEquals("part1.mms", SignalFiles.relativePath(folders, item(DATA + "App_Parts/PART1.mms")));
        assertEquals("part2.mms", SignalFiles.relativePath(folders, item(USER + "app_parts/part2.mms")));
        assertNull(SignalFiles.relativePath(folders, item(DATA + "app_avatars/1")));
    }

    public void testRecipientIdOfFileNames() {
        assertEquals(Long.valueOf(12), SignalFiles.recipientId("12"));
        assertEquals(Long.valueOf(12), SignalFiles.recipientId("12-sync"));
        assertNull(SignalFiles.recipientId("12.jpg"));
        // A recovered file with a name too long for an id is skipped, not an error
        assertNull(SignalFiles.recipientId("99999999999999999999"));
    }
}
