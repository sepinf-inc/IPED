package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Locale;

import org.junit.After;
import org.junit.Test;

import iped.localization.LocaleResolver;
import iped.utils.SimpleHTMLEncoder;

public class HtmlLabelTest {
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
    public void rtlHeaderKeepsTheOriginalTextEscapedAndSelectable() {
        LocaleResolver.setLocale(Locale.forLanguageTag("ar"));
        String label = "عنوان <test> & 03";
        String html = HtmlLabel.headerValue(label);
        assertTrue(html.contains("<svg aria-hidden=\"true\""));
        assertFalse(html.contains("<test>"));
        assertTrue(html.contains(SimpleHTMLEncoder.htmlEncode(label)));
        assertEquals("<bdi dir=\"ltr\">2026-12-14</bdi>", HtmlLabel.date("2026-12-14"));
    }

    @Test
    public void doesNotDrawOutlinesForLongValuesOrPlainLatinText() {
        LocaleResolver.setLocale(Locale.forLanguageTag("ar"));
        String longValue = "نص".repeat(100);
        assertEquals(SimpleHTMLEncoder.htmlEncode(longValue), HtmlLabel.render(longValue));
        assertEquals("MD5", HtmlLabel.render("MD5"));
    }

    @Test
    public void ltrHeadersKeepTheirExistingMarkup() {
        LocaleResolver.setLocale(Locale.forLanguageTag("pt-BR"));
        assertEquals("Data", HtmlLabel.render("Data"));
        assertEquals("2026-12-14", HtmlLabel.date("2026-12-14"));
        String address = "Agent <mail@example.com>";
        assertEquals(SimpleHTMLEncoder.htmlEncode(address), HtmlLabel.headerValue(address));
    }
}
