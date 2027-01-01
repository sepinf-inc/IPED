package iped.parsers.telegram;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.Test;

/**
 * The title of a chat has names from the evidence: they must be shown as they
 * are, and never change the page.
 */
public class ReportGeneratorTest {

    private static final String NAME = "</title><b>Tom</b> & \"Jo\u00e3o\"";

    private static void checkTitle(Chat chat, String expected) {
        String html = new String(new ReportGenerator(null).generateNextChatHtml(chat), StandardCharsets.UTF_8);
        assertFalse(html.contains("<b>Tom"));
        Document doc = Jsoup.parse(html);
        assertEquals(1, doc.select("#topbar").size());
        assertTrue(doc.title(), doc.title().contains(expected));
        assertTrue(doc.select("#topbar").text().contains(expected));
    }

    @Test
    public void testNameOfGroupIsEncoded() {
        Chat chat = new Chat(1, new Contact(1), NAME);
        chat.setGroup(true);
        checkTitle(chat, ": " + NAME);
    }

    @Test
    public void testNameOfChannelIsEncoded() {
        Chat chat = new Chat(1, new Contact(1), NAME);
        chat.setChannel(true);
        checkTitle(chat, ": " + NAME);
    }

    @Test
    public void testNameOfContactIsEncoded() {
        Contact contact = new Contact(1);
        contact.setUsername("<b>Tom</b>");
        checkTitle(new Chat(1, contact, NAME), NAME);
        checkTitle(new Chat(1, contact, "Tom"), " <b>Tom</b>)");
    }
}
