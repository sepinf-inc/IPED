package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.io.IOException;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class MPlayerSetupTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File create(String path) throws IOException {
        File file = new File(folder.getRoot(), path);
        file.getParentFile().mkdirs();
        file.createNewFile();
        return file;
    }

    @Test
    public void testCodecs() throws Exception {
        assertNull(MPlayerSetup.findCodecs(null));
        // Cases of older versions don't have them
        assertNull(MPlayerSetup.findCodecs(folder.getRoot()));
        File codecs = create("tools/mplayer/codecs.conf");
        assertEquals(codecs, MPlayerSetup.findCodecs(folder.getRoot()));
    }

    @Test
    public void testFindOnWindows() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").toLowerCase().contains("windows"));
        assertNull(MPlayerSetup.find(folder.getRoot()));
        File exe = create("tools/mplayer/mplayer.exe");
        MPlayerSetup setup = MPlayerSetup.find(folder.getRoot());
        assertEquals(exe.getAbsolutePath(), setup.getExecutable());
        assertNull(setup.getHome());
        assertNull(setup.getCodecs());
        File codecs = create("tools/mplayer/codecs.conf");
        File config = create("tools/mplayer/mplayer/config");
        setup = MPlayerSetup.find(folder.getRoot());
        assertEquals(config.getParentFile(), setup.getHome());
        assertEquals(codecs, setup.getCodecs());
    }
}
