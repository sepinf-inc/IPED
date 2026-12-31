package iped.engine.config;

import static org.junit.Assert.assertEquals;

import java.util.Locale;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.localization.LocaleResolver;
import iped.utils.UTF8Properties;

public class LocaleConfigTest {

    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");

    // system properties are shared by the whole test JVM: restore them after each test
    private String savedUserLocale;
    private String savedLocale;

    @Before
    public void saveSystemProperties() {
        savedUserLocale = System.getProperty(LocaleConfig.USER_LOCALE_SYS_PROP);
        savedLocale = System.getProperty(LocaleResolver.LOCALE_SYS_PROP);
        System.clearProperty(LocaleConfig.USER_LOCALE_SYS_PROP);
    }

    @After
    public void restoreSystemProperties() {
        restore(LocaleConfig.USER_LOCALE_SYS_PROP, savedUserLocale);
        restore(LocaleResolver.LOCALE_SYS_PROP, savedLocale);
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    private static LocaleConfig load(String configuredLocale) {
        UTF8Properties properties = new UTF8Properties();
        if (configuredLocale != null) {
            properties.setProperty("locale", configuredLocale);
        }
        LocaleConfig config = new LocaleConfig();
        config.processProperties(properties);
        return config;
    }

    @Test
    public void testWithoutUserLocaleEffectiveIsConfigured() {
        LocaleConfig config = load("pt-BR");

        assertEquals(PT_BR, config.getConfiguredLocale());
        assertEquals(PT_BR, config.getLocale());
    }

    @Test
    public void testUserLocaleOverridesConfigured() {
        System.setProperty(LocaleConfig.USER_LOCALE_SYS_PROP, "pt-BR");
        LocaleConfig config = load("en");

        assertEquals(PT_BR, config.getLocale());
        assertEquals(Locale.ENGLISH, config.getConfiguredLocale());
    }

    @Test
    public void testWithoutLocaleInFileConfiguredIsEnglish() {
        LocaleConfig config = load(null);

        assertEquals(Locale.ENGLISH, config.getConfiguredLocale());
        assertEquals(Locale.ENGLISH, config.getLocale());
    }

    @Test
    public void testLocaleResolverHasEffectiveLocale() {
        load("en");
        assertEquals(Locale.ENGLISH, LocaleResolver.getLocale());

        System.setProperty(LocaleConfig.USER_LOCALE_SYS_PROP, "pt-BR");
        load("en");
        assertEquals(PT_BR, LocaleResolver.getLocale());
    }
}
