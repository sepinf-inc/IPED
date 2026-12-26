package iped.localization;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.junit.Test;

public class MessagesTest {

    private static final String BUNDLE = "iped-desktop-messages";

    private static List<Locale> localesOf(String... fileNames) {
        return Messages.getAvailableLocales(BUNDLE, Arrays.asList(fileNames));
    }

    @Test
    public void testDefaultFileIsEnglish() {
        assertEquals(Arrays.asList(Locale.ENGLISH), localesOf("iped-desktop-messages.properties"));
    }

    @Test
    public void testLanguageWithoutCountry() {
        List<Locale> locales = localesOf("iped-desktop-messages_ar.properties");
        assertEquals(1, locales.size());
        assertEquals("ar", locales.get(0).getLanguage());
        assertEquals("", locales.get(0).getCountry());
    }

    @Test
    public void testLanguageWithCountry() {
        assertEquals(Arrays.asList(Locale.forLanguageTag("pt-BR")),
                localesOf("iped-desktop-messages_pt_BR.properties"));
    }

    @Test
    public void testOtherBundleWithSimilarPrefixIsIgnored() {
        assertTrue(localesOf("iped-desktop-messages-old.properties", "iped-desktop-messages-old_pt_BR.properties")
                .isEmpty());
    }

    @Test
    public void testFileNotEndingInPropertiesIsIgnored() {
        assertTrue(localesOf("iped-desktop-messages_pt_BR.properties.bak", "iped-desktop-messages_de_DE.txt")
                .isEmpty());
    }

    @Test
    public void testMixedFilesAreFilteredAndSorted() {
        List<Locale> locales = localesOf("iped-desktop-messages.properties", "iped-desktop-messages_pt_BR.properties",
                "iped-desktop-messages_ar.properties", "iped-engine-messages_pt_BR.properties");
        assertEquals(Arrays.asList(Locale.forLanguageTag("ar"), Locale.ENGLISH, Locale.forLanguageTag("pt-BR")),
                locales);
    }
}
