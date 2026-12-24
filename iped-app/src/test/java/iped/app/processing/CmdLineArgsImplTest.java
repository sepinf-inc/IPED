package iped.app.processing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.beust.jcommander.JCommander;
import com.beust.jcommander.ParameterException;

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

    private CmdLineArgsImpl parse(String... args) throws IOException {
        return parseWithInputs(List.of("bookmarks.iped"), args);
    }

    private CmdLineArgsImpl parseWithInputs(List<String> inputs, String... args) throws IOException {
        List<String> allArgs = new ArrayList<>(List.of(args));
        for (String input : inputs) {
            allArgs.add("-d");
            allArgs.add(folder.newFile(input).getAbsolutePath());
        }
        CmdLineArgsImpl cmdArgs = new CmdLineArgsImpl();
        new JCommander(cmdArgs).parse(allArgs.toArray(new String[0]));
        cmdArgs.checkReportTypeArgs();
        return cmdArgs;
    }

    @Test
    public void testReportTypeDefaultsCreateBoth() throws IOException {
        CmdLineArgsImpl args = parse();
        assertFalse(args.isNoHtmlReport());
        assertFalse(args.isNoPortableCase());
    }

    @Test
    public void testNoHtmlReport() throws IOException {
        assertTrue(parse("--nohtmlreport").isNoHtmlReport());
    }

    @Test
    public void testNoPortableCase() throws IOException {
        assertTrue(parse("--noportablecase").isNoPortableCase());
    }

    @Test(expected = ParameterException.class)
    public void testNoHtmlReportAndNoPortableCaseAreExclusive() throws IOException {
        parse("--nohtmlreport", "--noportablecase");
    }

    @Test(expected = ParameterException.class)
    public void testNoPortableCaseCannotAppend() throws IOException {
        parse("--noportablecase", "--append");
    }

    @Test(expected = ParameterException.class)
    public void testNoPortableCaseCannotContinue() throws IOException {
        parse("--noportablecase", "--continue");
    }

    @Test(expected = ParameterException.class)
    public void testNoPortableCaseCannotRestart() throws IOException {
        parse("--noportablecase", "--restart");
    }

    @Test
    public void testReportTypeArgsNeedBookmarksInput() throws IOException {
        // other inputs are fine without the options
        parseWithInputs(List.of("image0.dd"));

        for (String option : List.of("--nohtmlreport", "--noportablecase")) {
            String prefix = option.substring(2);
            assertInputsRejected(option, List.of());
            assertInputsRejected(option, List.of(prefix + "1.dd"));
            assertInputsRejected(option, List.of(prefix + "2.iped", prefix + "2.dd"));
            parseWithInputs(List.of(prefix + "3.iped", prefix + "4.IPED"), option);
        }
    }

    private void assertInputsRejected(String option, List<String> inputs) {
        ParameterException e = assertThrows(ParameterException.class, () -> parseWithInputs(inputs, option));
        assertTrue(e.getMessage(), e.getMessage().startsWith("You can use " + option + " only when"));
    }
}
