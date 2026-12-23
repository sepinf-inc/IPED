package iped.engine.search;

import static org.junit.Assert.assertEquals;

import java.text.NumberFormat;
import java.util.Locale;
import java.util.Map;

import org.apache.lucene.queryparser.flexible.standard.StandardQueryParser;
import org.apache.lucene.queryparser.flexible.standard.config.PointsConfig;
import org.junit.After;
import org.junit.Test;

import iped.localization.LocaleResolver;
import iped.utils.LocalizedFormat;

public class QueryNumberFormatTest {
    private final String previous = LocaleResolver.getLocaleString();

    @After
    public void restoreLocale() {
        if (previous == null) {
            System.clearProperty(LocaleResolver.LOCALE_SYS_PROP);
        } else {
            System.setProperty(LocaleResolver.LOCALE_SYS_PROP, previous);
        }
    }

    @Test
    public void acceptsTypedAndLocalizedMinusSignsInArabic() throws Exception {
        LocaleResolver.setLocale(Locale.forLanguageTag("ar"));
        NumberFormat numbers = QueryBuilder.queryNumberFormat();
        assertEquals(-60L, numbers.parse("-60").longValue());
        assertEquals(-60L, numbers.parse(LocalizedFormat.getNumberInstance().format(-60)).longValue());
        assertEquals(-60L, numbers.parse("-٦٠").longValue());
    }

    @Test
    public void defaultFilterProducesTheSameRangeInBothLanguages() throws Exception {
        for (String lang : new String[] { "ar", "en" }) {
            LocaleResolver.setLocale(Locale.forLanguageTag(lang));
            StandardQueryParser parser = new StandardQueryParser();
            String field = "modToInternalTimeDiff";
            parser.setPointsConfigMap(Map.of(field, new PointsConfig(QueryBuilder.queryNumberFormat(), Long.class)));
            assertEquals(field + ":[-60 TO 60]", parser.parse(field + ":[-60 TO 60]", null).toString());
        }
    }
}
