package iped.app.ui.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class UiLanguageTest {

    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");
    private static final List<Locale> AVAILABLE = Arrays.asList(Locale.forLanguageTag("ar"), Locale.ENGLISH, PT_BR);

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File settingFile() {
        // inside a folder that does not exist yet, like ~/.iped on the first use
        return new File(tempFolder.getRoot(), ".iped/UiLanguage.txt");
    }

    private File writeSetting(String content) throws Exception {
        File file = settingFile();
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    @Test
    public void testMissingFileHasNoSetting() {
        assertNull(UiLanguage.load(settingFile(), AVAILABLE));
    }

    @Test
    public void testEmptyFileHasNoSetting() throws Exception {
        assertNull(UiLanguage.load(writeSetting(""), AVAILABLE));
    }

    @Test
    public void testUnavailableLanguageHasNoSetting() throws Exception {
        // a valid tag, but without translation files, e.g. a removed language
        assertNull(UiLanguage.load(writeSetting("ja-JP"), AVAILABLE));
        // not a language tag at all
        assertNull(UiLanguage.load(writeSetting("not a language!"), AVAILABLE));
    }

    @Test
    public void testUnreadableFileHasNoSetting() throws Exception {
        // a folder where the file should be: reading it throws IOException
        File file = settingFile();
        file.mkdirs();
        assertNull(UiLanguage.load(file, AVAILABLE));
    }

    @Test
    public void testLoadTrimsSpacesAndLineBreak() throws Exception {
        assertEquals(PT_BR, UiLanguage.load(writeSetting(" pt-BR \n"), AVAILABLE));
    }

    @Test
    public void testLoadIgnoresCase() throws Exception {
        // a file edited by hand
        assertEquals(PT_BR, UiLanguage.load(writeSetting("pt-br"), AVAILABLE));
    }

    @Test
    public void testSaveCreatesFolderAndWritesOneLine() throws Exception {
        File file = settingFile();
        UiLanguage.save(file, PT_BR);

        assertEquals(Arrays.asList("pt-BR"), Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
        assertEquals(PT_BR, UiLanguage.load(file, AVAILABLE));
    }

    @Test
    public void testSaveReplacesPreviousSetting() throws Exception {
        File file = settingFile();
        UiLanguage.save(file, PT_BR);
        UiLanguage.save(file, Locale.forLanguageTag("ar"));

        assertEquals(Locale.forLanguageTag("ar"), UiLanguage.load(file, AVAILABLE));
    }

    @Test
    public void testDeleteRemovesSetting() throws Exception {
        File file = settingFile();
        UiLanguage.save(file, PT_BR);
        UiLanguage.delete(file);

        assertFalse(file.exists());
        assertNull(UiLanguage.load(file, AVAILABLE));
        // deleting again, without the file, must not throw
        UiLanguage.delete(file);
    }
}
