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
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;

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
    public void shapesAcrossInlineMarkupWithoutCrossingLayoutBoundaries() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        LocaleResolver.setLocale(Locale.ENGLISH);
        new JFXPanel();
        FutureTask<Void> check = new FutureTask<>(() -> {
            WebEngine engine = new WebEngine();
            engine.executeScript("document.body.innerHTML = '<p><span id=hit style=\"background:yellow\">مش</span>"
                    + "<b>روع</b> <i>ل</i><em>ا</em> <span>س</span><b>َلام</b></p>"
                    + "<p>مش<br>روع</p><p>مش</p><p>روع</p><p>مش<img>روع</p>'");
            String original = (String) engine.executeScript("document.body.innerHTML");
            String selection = "getSelection().selectAllChildren(document.body); getSelection().toString()";
            String text = (String) engine.executeScript(selection);
            engine.executeScript("window.hit = document.getElementById('hit'); window.original = hit.firstChild");

            Runnable undo = ArabicMailBody.decorate(engine);
            assertNotNull(undo);
            assertEquals("ﻣﺸ|ﺮﻭﻉ|ﻟ|ﺎ|ﺳ|َﻼﻡ|ﻣﺶ|ﺭﻭﻉ|ﻣﺶ|ﺭﻭﻉ|ﻣﺶ|ﺭﻭﻉ",
                    engine.executeScript("Array.from(document.querySelectorAll('.iped-ar-word'))"
                            + ".map(e => e.dataset.form).join('|')"));
            assertEquals(true, engine.executeScript("document.getElementById('hit') === window.hit"));
            assertEquals("yellow", engine.executeScript("window.hit.style.backgroundColor"));
            assertEquals(text, engine.executeScript(selection));
            undo.run();
            assertEquals(original, engine.executeScript("document.body.innerHTML"));
            assertEquals(true, engine.executeScript("window.hit.firstChild === window.original"));
            return null;
        });
        Platform.runLater(check);
        check.get(15, TimeUnit.SECONDS);
    }

    @Test
    public void longMailKeepsHeaderAndBodyClearOfOverlayScrollbar() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        new JFXPanel();
        FutureTask<Void> check = new FutureTask<>(() -> {
            WebView view = new WebView();
            view.setPrefSize(380, 160);
            new Scene(new Group(view), 380, 160);
            view.snapshot(null, null);
            WebEngine engine = view.getEngine();
            assertEquals(380, engine.executeScript("innerWidth"));
            for (Locale locale : new Locale[] { Locale.forLanguageTag("ar"), Locale.ENGLISH }) {
                LocaleResolver.setLocale(locale);
                boolean rtl = "ar".equals(locale.getLanguage());
                String html = ArabicMailBody.startTag() + "<style>body{width:100%!important;height:100%!important}</style>"
                        + "<div class=\"ipedtheme\" dir=\"rtl\" style=\"text-align:right\"><b>الموضوع</b></div>"
                        + "<div dir=\"rtl\" style=\"text-align:right\"><span>رسالة</span></div>";
                engine.executeScript("document.documentElement.innerHTML = '" + html + "</body>'");
                ArabicMailBody.decorate(engine);
                assertEquals(0, engine.executeScript("document.body.scrollWidth - innerWidth"));

                String wide = html + "<table width=\"850\"><tr><td>wide</td></tr></table>" + "text<br>".repeat(50);
                engine.executeScript("document.documentElement.innerHTML = '" + wide + "</body>'");
                ArabicMailBody.decorate(engine);
                assertEquals(true, engine.executeScript("document.body.scrollHeight > innerHeight"));
                assertEquals(true, engine.executeScript("document.body.scrollWidth > innerWidth"));
                assertEquals(true, engine.executeScript(rtl
                        ? "scrollX + innerWidth == document.body.scrollWidth" : "scrollX == 0"));
                for (String selector : new String[] { "b", "span" }) {
                    Number gap = (Number) engine.executeScript("innerWidth - document.querySelector('" + selector
                            + "').getBoundingClientRect().right");
                    assertEquals(rtl ? 18 : 0, gap.doubleValue(), 0.5);
                }
                engine.executeScript("window.scrollTo(0, 0)");
                ArabicMailBody.decorate(engine);
                assertEquals(0, engine.executeScript("scrollX"));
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
