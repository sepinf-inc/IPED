package iped.engine.config;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.Path;
import java.util.Locale;

import iped.localization.LocaleResolver;
import iped.utils.UTF8Properties;

public class LocaleConfig extends AbstractPropertiesConfigurable {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;
    public static final String CONFIG_FILE = "LocalConfig.txt"; //$NON-NLS-1$
    private static final String HOST_COUNTRY = "hostCountryCode";

    /**
     * Language chosen by the user in the interface. If set, it overrides the
     * language configured in LocalConfig.txt.
     */
    public static final String USER_LOCALE_SYS_PROP = "iped.userLocale";

    public static final DirectoryStream.Filter<Path> filter = new Filter<Path>() {
        @Override
        public boolean accept(Path entry) throws IOException {
            return entry.endsWith(CONFIG_FILE);
        }
    };

    static {
        String country = System.getProperty(HOST_COUNTRY);
        if (country == null) {
            System.setProperty(HOST_COUNTRY, Locale.getDefault().getCountry());
        }
        Locale.setDefault(Locale.forLanguageTag("en")); //$NON-NLS-1$
    }

    public static String getHostCountry() {
        return System.getProperty(HOST_COUNTRY);
    }

    Locale configuredLocale = Locale.getDefault();
    Locale locale = Locale.getDefault();

    @Override
    public Filter<Path> getResourceLookupFilter() {
        return filter;
    }

    @Override
    public void processProperties(UTF8Properties properties) {

        String value;

        value = properties.getProperty("locale"); //$NON-NLS-1$
        if (value != null && !value.trim().isEmpty())
            configuredLocale = Locale.forLanguageTag(value.trim());

        locale = configuredLocale;
        String userLocale = System.getProperty(USER_LOCALE_SYS_PROP);
        if (userLocale != null && !userLocale.trim().isEmpty())
            locale = Locale.forLanguageTag(userLocale.trim());

        LocaleResolver.setLocale(locale);
    }

    /** Language of LocalConfig.txt, used when the user has not chosen one. */
    public Locale getConfiguredLocale() {
        return configuredLocale;
    }

    /** Effective language: the one chosen by the user, if any, or the configured one. */
    public Locale getLocale() {
        return locale;
    }
}
