package iped.app.ui.utils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import iped.app.ui.Messages;

/**
 * User interface language chosen by the user, stored in the user home, so it
 * applies to all cases. Without a valid choice, the language of LocalConfig.txt
 * is used.
 */
public class UiLanguage {

    private static final File file = new File(System.getProperty("user.home") + "/.iped", "UiLanguage.txt");

    /**
     * Returns the language chosen by the user, or null if there is no valid choice.
     */
    public static Locale loadUserSetting() {
        return load(file, Messages.getAvailableLocales());
    }

    public static void saveUserSetting(Locale locale) throws IOException {
        save(file, locale);
    }

    /** Removes the choice, so the language of LocalConfig.txt is used again. */
    public static void deleteUserSetting() throws IOException {
        delete(file);
    }

    /**
     * Returns the language in the first line of the file, or null if the file is
     * missing, empty, unreadable or has a language that is not available.
     */
    static Locale load(File file, List<Locale> available) {
        if (!file.exists()) {
            return null;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
        String tag = lines.isEmpty() ? "" : lines.get(0).trim();
        if (tag.isEmpty()) {
            return null;
        }
        // compares locales, not strings, so a file edited by hand with "pt-br" works
        Locale chosen = Locale.forLanguageTag(tag);
        for (Locale locale : available) {
            if (locale.equals(chosen)) {
                return locale;
            }
        }
        return null;
    }

    static void save(File file, Locale locale) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) {
            Files.createDirectories(parent.toPath());
        }
        Files.write(file.toPath(), Collections.singletonList(locale.toLanguageTag()), StandardCharsets.UTF_8);
    }

    static void delete(File file) throws IOException {
        Files.deleteIfExists(file.toPath());
    }
}
