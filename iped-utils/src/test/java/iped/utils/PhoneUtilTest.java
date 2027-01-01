package iped.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PhoneUtilTest {
    @Test
    public void testOldMobileFromJid() {
        assertEquals("+5561988887777", PhoneUtil.addBrazilianNinthDigit("+556188887777"));
    }

    @Test
    public void testOldMobileWithoutPlus() {
        assertEquals("5561988887777", PhoneUtil.addBrazilianNinthDigit("556188887777"));
    }

    @Test
    public void testOldMobileFormatted() {
        assertEquals("+55 61 98888-7777", PhoneUtil.addBrazilianNinthDigit("+55 61 8888-7777"));
    }

    @Test
    public void testOldMobileStartingWith7() {
        assertEquals("+5511977776666", PhoneUtil.addBrazilianNinthDigit("+551177776666"));
    }

    @Test
    public void testAlreadyHasNinthDigit() {
        assertNull(PhoneUtil.addBrazilianNinthDigit("+5561988887777"));
        assertNull(PhoneUtil.addBrazilianNinthDigit("5561988887777"));
        assertNull(PhoneUtil.addBrazilianNinthDigit("+55 61 98888-7777"));
    }

    @Test
    public void testLandlineIsNotChanged() {
        assertNull(PhoneUtil.addBrazilianNinthDigit("+556133334444"));
        assertNull(PhoneUtil.addBrazilianNinthDigit("+55 61 3333-4444"));
    }

    @Test
    public void testNonBrazilianNumber() {
        assertNull(PhoneUtil.addBrazilianNinthDigit("+14155552671"));
    }

    @Test
    public void testInvalidInput() {
        assertNull(PhoneUtil.addBrazilianNinthDigit(null));
        assertNull(PhoneUtil.addBrazilianNinthDigit(""));
        assertNull(PhoneUtil.addBrazilianNinthDigit("abc"));
    }
}
