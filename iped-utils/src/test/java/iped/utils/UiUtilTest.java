package iped.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.awt.ComponentOrientation;
import java.util.Locale;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import org.junit.After;
import org.junit.Test;

import iped.localization.LocaleResolver;

public class UiUtilTest {
    private final String originalLocale = LocaleResolver.getLocaleString();

    @After
    public void restoreLocale() {
        if (originalLocale == null) {
            System.clearProperty(LocaleResolver.LOCALE_SYS_PROP);
        } else {
            System.setProperty(LocaleResolver.LOCALE_SYS_PROP, originalLocale);
        }
    }

    @Test
    public void usesIpedLocaleAndOrientsNestedControls() throws Exception {
        Locale defaultLocale = Locale.getDefault();
        LocaleResolver.setLocale(Locale.forLanguageTag("ar-EG"));
        assertTrue(UiUtil.isRightToLeft());
        SwingUtilities.invokeAndWait(() -> {
            JPanel panel = new JPanel();
            JLabel child = new JLabel();
            panel.add(child);
            UiUtil.applyOrientation(panel);
            assertSame(ComponentOrientation.RIGHT_TO_LEFT, panel.getComponentOrientation());
            assertSame(ComponentOrientation.RIGHT_TO_LEFT, child.getComponentOrientation());
        });
        assertSame(defaultLocale, Locale.getDefault());
    }

    @Test
    public void leavesExistingLayoutAloneForLtrLocales() throws Exception {
        for (String tag : new String[] { "en", "pt-BR" }) {
            LocaleResolver.setLocale(Locale.forLanguageTag(tag));
            assertFalse(UiUtil.isRightToLeft());
            SwingUtilities.invokeAndWait(() -> {
                JLabel label = new JLabel();
                label.setComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
                UiUtil.applyOrientation(label);
                assertSame(ComponentOrientation.RIGHT_TO_LEFT, label.getComponentOrientation());
            });
        }
    }
}
