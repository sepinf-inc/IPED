package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Test;

import iped.localization.LocaleResolver;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.web.WebEngine;

public class ArabicMailBodyTest {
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
    public void enabledForLtrAndArabicLayouts() {
        LocaleResolver.setLocale(Locale.ENGLISH);
        assertTrue(ArabicMailBody.enabled());
        LocaleResolver.setLocale(Locale.forLanguageTag("he"));
        assertFalse(ArabicMailBody.enabled());
        LocaleResolver.setLocale(Locale.forLanguageTag("ar-EG"));
        assertTrue(ArabicMailBody.enabled());
    }

    @Test
    public void shapesOnlyBodyTextAndRestoresOriginalNodesForSearch() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        checkBody(Locale.ENGLISH);
        checkBody(Locale.forLanguageTag("ar"));
    }

    @Test
    public void longMailKeepsHeaderAndBodyClearOfOverlayScrollbar() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        new JFXPanel();
        FutureTask<Void> check = new FutureTask<>(() -> {
            WebEngine engine = new WebEngine();
            engine.executeScript("document.documentElement.style.cssText = 'width:380px;height:160px'");
            for (Locale locale : new Locale[] { Locale.forLanguageTag("ar"), Locale.ENGLISH }) {
                LocaleResolver.setLocale(locale);
                String html = ArabicMailBody.startTag() + "<div style=\"text-align:right\"><b>الموضوع</b></div>"
                        + "<div style=\"text-align:right\"><span>رسالة</span><br>"
                        + "text<br>".repeat(50) + "</div></body>";
                engine.executeScript("document.documentElement.innerHTML = '" + html + "'");
                assertEquals(true, engine.executeScript("document.body.scrollHeight > 160"));
                for (String selector : new String[] { "b", "span" }) {
                    Number gap = (Number) engine.executeScript("380 - document.querySelector('" + selector
                            + "').getBoundingClientRect().right");
                    assertEquals(locale.equals(Locale.ENGLISH) ? 0 : 18, gap.doubleValue(), 0.5);
                }
            }
            return null;
        });
        Platform.runLater(check);
        check.get(15, TimeUnit.SECONDS);
    }

    private void checkBody(Locale locale) throws Exception {
        LocaleResolver.setLocale(locale);
        new JFXPanel();
        FutureTask<Void> check = new FutureTask<>(() -> {
            WebEngine engine = new WebEngine();
            engine.executeScript("document.body.innerHTML = '<div class=ipedtheme>مشروع</div>"
                    + "<a href=#test>Test. مشروع النيل، سَلَام</a>'");
            String original = (String) engine.executeScript("document.body.innerHTML");
            String selection = "getSelection().selectAllChildren(document.body); getSelection().toString()";
            String text = (String) engine.executeScript(selection);
            engine.executeScript("window.original = document.querySelector('a').firstChild");
            Runnable undo = ArabicMailBody.decorate(engine);
            assertNotNull(undo);
            assertEquals("ﻣﺸﺮﻭﻉ", engine.executeScript("document.querySelector('.iped-ar-word').dataset.form"));
            assertEquals(3, engine.executeScript("document.querySelectorAll('.iped-ar-word').length"));
            assertEquals(text, engine.executeScript(selection));
            undo.run();
            assertEquals(original, engine.executeScript("document.body.innerHTML"));
            assertEquals(true, engine.executeScript("document.querySelector('a').firstChild === window.original"));
            engine.executeScript("document.body.innerHTML = '<p>Invoice 42 &amp; receipt</p>'");
            String latin = (String) engine.executeScript("document.body.innerHTML");
            assertNull(ArabicMailBody.decorate(engine));
            assertEquals(latin, engine.executeScript("document.body.innerHTML"));
            return null;
        });
        Platform.runLater(check);
        check.get(15, TimeUnit.SECONDS);
    }
}
