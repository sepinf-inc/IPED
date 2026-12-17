package iped.app.processing;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.io.IOException;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CmdLineArgsImplTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void testLuceneMajorVersionOfCase() throws IOException {
        File lib = folder.newFolder("lib");
        // no lucene jar
        new File(lib, "iped-search-app.jar").createNewFile();
        new File(lib, "lucene-queryparser-9.2.0.jar").createNewFile();
        assertEquals(-1, CmdLineArgsImpl.getLuceneMajorVersion(lib));

        new File(lib, "lucene-core-9.2.0.jar").createNewFile();
        assertEquals(9, CmdLineArgsImpl.getLuceneMajorVersion(lib));

        File lib10 = folder.newFolder("lib10");
        new File(lib10, "lucene-core-10.6.0.jar").createNewFile();
        assertEquals(10, CmdLineArgsImpl.getLuceneMajorVersion(lib10));

        // folder that does not exist
        assertEquals(-1, CmdLineArgsImpl.getLuceneMajorVersion(new File(lib, "missing")));
    }

}
