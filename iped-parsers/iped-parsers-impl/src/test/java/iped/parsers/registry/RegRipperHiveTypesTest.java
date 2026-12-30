package iped.parsers.registry;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class RegRipperHiveTypesTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File plugins;

    private void plugin(String name, String hive) throws Exception {
        plugin(name, "hive", hive);
    }

    private void plugin(String name, String key, String hive) throws Exception {
        String config = hive == null ? "" : "              " + key + "          => " + hive + ",\n";
        Files.writeString(new File(plugins, name + ".pl").toPath(),
                "package " + name + ";\nmy %config = (\n" + config + "              version       => 20200525);\n",
                StandardCharsets.ISO_8859_1);
    }

    @Before
    public void createPlugins() throws Exception {
        plugins = folder.newFolder("plugins");
        new File(plugins, "profiles/ntuser").mkdirs();
        new File(plugins, "profiles/system").mkdirs();
        plugin("userassist", "\"NTUSER\\.DAT\"");
        plugin("recentdocs", "\"NTUSER\\.DAT, Software\"");
        plugin("run", "\"Software,NTUSER\\.DAT\"");
        plugin("userassist_tln", "\"NTUSER\\.DAT\"");
        plugin("shellbags", "\"USRCLASS\\.DAT\"");
        plugin("compname", "'System'");
        plugin("allkeys", "\"All\"");
        plugin("nohive", null);
        plugin("winscp_sessions", "'hive'", "'NTUSER.DAT'");
    }

    @Test
    public void testTypeWithProfilesIsChosen() {
        // the DEFAULT hive: its stored name and what its keys look like, in any order
        assertEquals("ntuser", RegRipperHiveTypes.chooseType(Arrays.asList("default", "ntuser"), plugins));
        assertEquals("ntuser", RegRipperHiveTypes.chooseType(Arrays.asList("ntuser", "default"), plugins));
        assertEquals("system", RegRipperHiveTypes.chooseType(Arrays.asList("system"), plugins));
        assertEquals("bcd", RegRipperHiveTypes.chooseType(Arrays.asList("bcd"), plugins));
        assertNull(RegRipperHiveTypes.chooseType(Collections.emptyList(), plugins));
    }

    @Test
    public void testPluginsOfType() throws Exception {
        assertEquals(Arrays.asList("recentdocs", "run", "userassist", "winscp_sessions"), RegRipperHiveTypes.getPlugins(plugins, "ntuser"));
        assertEquals(Arrays.asList("compname"), RegRipperHiveTypes.getPlugins(plugins, "system"));
        assertEquals(Collections.emptyList(), RegRipperHiveTypes.getPlugins(plugins, "default"));
    }

    @Test
    public void testProfileWithAllPlugins() throws Exception {
        String profile = RegRipperHiveTypes.getAllPluginsProfile(plugins, "usrclass");
        assertEquals(RegRipperHiveTypes.ALL_PLUGINS_FOLDER + "/usrclass", profile);
        assertEquals(Arrays.asList("shellbags"), Files.readAllLines(new File(plugins, profile).toPath()));
        assertNull(RegRipperHiveTypes.getAllPluginsProfile(plugins, "default"));
    }

}
