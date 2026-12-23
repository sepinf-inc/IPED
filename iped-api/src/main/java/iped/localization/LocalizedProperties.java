package iped.localization;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.ResourceBundle;

public class LocalizedProperties {

    private static final String BUNDLE_NAME = "iped-properties";

    private static final Map<String, String> map = new HashMap<>();
    private static final Map<String, String> invertedMap = new HashMap<>();
    private static final Map<String, String> timeEvents = new HashMap<>();

    static {
        Locale locale = LocaleResolver.getLocale();
        ResourceBundle bundle = Messages.getExternalBundle(BUNDLE_NAME, locale);
        for (String key : bundle.keySet()) {
            String value = bundle.getString(key).trim();
            map.put(key.trim(), value);
            invertedMap.put(value, key.trim());
            timeEvents.put(key.trim().toLowerCase(Locale.ROOT), value);
        }
    }

    public static String getNonLocalizedField(String localizedField) {
        return invertedMap.getOrDefault(localizedField, localizedField);
    }

    public static String getLocalizedField(String nonLocalizedField) {
        return map.getOrDefault(nonLocalizedField, nonLocalizedField);
    }

    // IndexItem stores timeline event names in lowercase, unlike Lucene field names.
    public static String getLocalizedTimeEvent(String event) {
        return map.getOrDefault(event, timeEvents.getOrDefault(event, event));
    }
}
