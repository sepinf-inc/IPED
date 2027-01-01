package iped.parsers.ufed.handler;

import static org.junit.Assert.assertArrayEquals;

import java.util.ArrayList;
import java.util.List;

import org.apache.tika.metadata.Metadata;
import org.junit.Test;

import iped.parsers.ufed.model.Contact;
import iped.parsers.ufed.model.ContactEntry;
import iped.properties.ExtraProperties;

public class AccountableHandlerTest {

    private static String[] phones(String source, String... userIds) {
        Contact contact = new Contact();
        contact.setId("contact-1");
        if (source != null) {
            contact.setField("Source", source);
        }
        List<ContactEntry> entries = new ArrayList<>();
        for (String userId : userIds) {
            ContactEntry entry = new ContactEntry("UserID");
            entry.setField("Value", userId);
            entries.add(entry);
        }
        contact.getContactEntries().put("UserID", entries);

        Metadata metadata = new Metadata();
        new ContactHandler(contact).fillMetadata(metadata);
        return metadata.getValues(ExtraProperties.USER_PHONE);
    }

    @Test
    public void testWhatsAppContactGetsPhoneOfJid() {
        assertArrayEquals(new String[] { "+5561988887777" }, phones("WhatsApp", "5561988887777@s.whatsapp.net"));
        assertArrayEquals(new String[] { "+556188887777", "+5561988887777" },
                phones("WhatsApp Business", "556188887777@s.whatsapp.net"));
    }

    @Test
    public void testJidIsNotAPhone() {
        assertArrayEquals(new String[0], phones("WhatsApp", "123456789012345@lid"));
        assertArrayEquals(new String[0], phones("WhatsApp", "120363000000000000@g.us"));
        assertArrayEquals(new String[] { "+556188887777", "+5561988887777" },
                phones("WhatsApp", "123456789012345@lid", "556188887777@s.whatsapp.net"));
    }

    @Test
    public void testOtherAppsAreNotChanged() {
        assertArrayEquals(new String[0], phones("Telegram", "556188887777"));
        assertArrayEquals(new String[0], phones("Telegram", "556188887777@s.whatsapp.net"));
        assertArrayEquals(new String[0], phones(null, "556188887777@s.whatsapp.net"));
    }
}
