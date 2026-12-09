package iped.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UTF8PropertiesTest {

    private static UTF8Properties props(String... keysAndValues) {
        UTF8Properties props = new UTF8Properties();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            props.setProperty(keysAndValues[i], keysAndValues[i + 1]);
        }
        return props;
    }

    @Test
    public void testNumbersWithSuffix() {
        UTF8Properties props = props("int", "10M", "long", "10G");
        assertEquals(10 << 20, props.getIntProperty("int"));
        assertEquals(10 << 20, props.getIntProperty("int", 1));
        assertEquals(10L << 30, props.getLongProperty("long"));
        assertEquals(10L << 30, props.getLongProperty("long", 1));
    }

    @Test
    public void testDefaultOfMissingBlankOrIgnoredValue() {
        UTF8Properties props = props("blank", " ", "auto", " Auto ");
        assertEquals(5, props.getIntProperty("missing", 5));
        assertEquals(5, props.getIntProperty("blank", 5));
        assertEquals(5L, props.getLongProperty("missing", 5L));
        assertEquals(5L, props.getLongProperty("blank", 5L));
        assertEquals(5, props.getIntProperty("auto", 5, "auto"));
        assertTrue(props.getBooleanProperty("missing", true));
        assertTrue(props.getBooleanProperty("blank", true));
    }

    @Test
    public void testMissingRequiredProperty() {
        UTF8Properties props = props("blank", " ");
        for (String key : new String[] { "missing", "blank" }) {
            assertThrows(IllegalArgumentException.class, () -> props.getIntProperty(key));
            assertThrows(IllegalArgumentException.class, () -> props.getLongProperty(key));
            assertThrows(IllegalArgumentException.class, () -> props.getBooleanProperty(key));
        }
    }

    @Test
    public void testInvalidValueNamesThePropertyAndTheSuffixes() {
        UTF8Properties props = props("size", "10MB");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> props.getLongProperty("size"));
        assertTrue(e.getMessage(), e.getMessage().contains("'size'"));
        assertTrue(e.getMessage(), e.getMessage().contains("\"10MB\""));
        assertTrue(e.getMessage(), e.getMessage().contains(SizeParser.SUFFIXES_HINT));
        assertThrows(IllegalArgumentException.class, () -> props.getIntProperty("size", 1));
        assertThrows(IllegalArgumentException.class, () -> props.getIntProperty("size", 1, "auto"));
    }

    @Test
    public void testIntOutOfRangeNamesTheProperty() {
        UTF8Properties props = props("size", "3G");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> props.getIntProperty("size", 1));
        assertTrue(e.getMessage(), e.getMessage().contains("'size'"));
        assertTrue(e.getMessage(), e.getMessage().contains("out of range"));
        assertFalse(e.getMessage(), e.getMessage().contains(SizeParser.SUFFIXES_HINT));
        assertEquals(3L << 30, props.getLongProperty("size"));
    }

    @Test
    public void testBoolean() {
        UTF8Properties props = props("yes", " TRUE ", "no", "false", "other", "abc");
        assertTrue(props.getBooleanProperty("yes"));
        assertFalse(props.getBooleanProperty("no"));
        assertFalse(props.getBooleanProperty("other", true));
    }
}
