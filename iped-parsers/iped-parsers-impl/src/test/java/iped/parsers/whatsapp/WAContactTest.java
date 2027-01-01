package iped.parsers.whatsapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class WAContactTest {

    @Test
    public void testPhoneBasedJids() {
        assertEquals("+5561988887777", WAContact.getPhoneNumber("5561988887777@s.whatsapp.net"));
        assertEquals("+556188887777", WAContact.getPhoneNumber("556188887777@s.whatsapp.net"));
        assertEquals("+5561988887777", WAContact.getPhoneNumber("5561988887777@c.us"));
        // status chat of a contact, used in iOS
        assertEquals("+5561988887777", WAContact.getPhoneNumber("5561988887777@status"));
        assertEquals("+5561988887777", WAContact.getPhoneNumber(" 5561988887777@s.whatsapp.net "));
    }

    @Test
    public void testAgentAndDeviceAreRemoved() {
        assertEquals("+5561988887777", WAContact.getPhoneNumber("5561988887777.0:12@s.whatsapp.net"));
        assertEquals("+5561988887777", WAContact.getPhoneNumber("5561988887777:3@s.whatsapp.net"));
        assertEquals("+5561988887777", WAContact.getPhoneNumber("5561988887777:99@hosted"));
    }

    @Test
    public void testOtherDomainsAreNotPhones() {
        // all of them have only digits before the "@"
        assertNull(WAContact.getPhoneNumber("123456789012345@lid"));
        assertNull(WAContact.getPhoneNumber("123456789012345.0:12@lid"));
        assertNull(WAContact.getPhoneNumber("123456789012345:99@hosted.lid"));
        assertNull(WAContact.getPhoneNumber("120363000000000000@g.us"));
        assertNull(WAContact.getPhoneNumber("556188887777-1400000000@g.us"));
        assertNull(WAContact.getPhoneNumber("120363000000000000@newsletter"));
        assertNull(WAContact.getPhoneNumber("123456789012345@bot"));
        assertNull(WAContact.getPhoneNumber("1400000000@broadcast"));
        assertNull(WAContact.getPhoneNumber("status@broadcast"));
    }

    @Test
    public void testUserPartIsNotAPossibleNumber() {
        // WhatsApp own account and short codes
        assertNull(WAContact.getPhoneNumber("0@s.whatsapp.net"));
        assertNull(WAContact.getPhoneNumber("12345@s.whatsapp.net"));
        // more than the 15 digits of E.164
        assertNull(WAContact.getPhoneNumber("5502163674092549@s.whatsapp.net"));
        assertNull(WAContact.getPhoneNumber("0556188887777@s.whatsapp.net"));
        assertNull(WAContact.getPhoneNumber("abc@s.whatsapp.net"));
    }

    @Test
    public void testNotAJid() {
        assertNull(WAContact.getPhoneNumber(null));
        assertNull(WAContact.getPhoneNumber(""));
        assertNull(WAContact.getPhoneNumber("5561988887777"));
        assertNull(WAContact.getPhoneNumber("@s.whatsapp.net"));
    }

    @Test
    public void testContactPhoneNumber() {
        assertEquals("+556188887777", new WAContact("556188887777@s.whatsapp.net").getPhoneNumber());
        assertNull(new WAContact("123456789012345@lid").getPhoneNumber());
        assertNull(new WAContact("120363000000000000@g.us").getPhoneNumber());
    }
}
