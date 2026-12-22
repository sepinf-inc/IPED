package iped.app.ui.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;

import org.junit.Test;

public class UiScaleTest {

    @Test
    public void testParseXftDpi() {
        assertEquals(144.0, UiScale.parseXftDpi(Arrays.asList("Xcursor.size:\t36", "Xft.dpi:\t144")), 0);
        assertEquals(120.5, UiScale.parseXftDpi(Arrays.asList("Xft.dpi: 120.5")), 0);
        assertNull(UiScale.parseXftDpi(Arrays.asList("Xcursor.size:\t36")));
        assertNull(UiScale.parseXftDpi(Arrays.asList("Xft.dpi:\t0")));
        assertNull(UiScale.parseXftDpi(Arrays.asList()));
    }

    @Test
    public void testScaleIsTheNearestInteger() {
        assertEquals(1, UiScale.getScale(96));
        assertEquals(1, UiScale.getScale(120)); // 125%
        assertEquals(2, UiScale.getScale(144)); // 150%
        assertEquals(2, UiScale.getScale(192)); // 200%
        assertEquals(3, UiScale.getScale(288)); // 300%
        assertEquals(1, UiScale.getScale(72));
    }
}
