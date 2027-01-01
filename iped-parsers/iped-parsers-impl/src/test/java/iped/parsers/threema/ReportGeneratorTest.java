package iped.parsers.threema;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.Test;

import iped.parsers.threema.Message.MessageType;

/**
 * The messages and the title of a chat are data of the evidence: variables in
 * them must be shown as they are, never replaced (#3220).
 */
public class ReportGeneratorTest {

    private static final String[] TEXTS = { "${sys:user.name}", "${env:PATH}", "${css}", "${messages}" };

    private static String generateHtml(String subject, String... texts) {
        Chat chat = new Chat();
        chat.setGroupChat(true);
        chat.setSubject(subject);
        List<Message> messages = new ArrayList<>();
        long id = 1;
        for (String text : texts) {
            Message m = new Message();
            m.setId(id++);
            m.setRemoteResource("ABCD1234");
            m.setMessageType(MessageType.TEXT_MESSAGE);
            m.setText(text);
            m.setTimeStamp(new Date(0));
            messages.add(m);
        }
        chat.setMessages(messages);
        byte[] html = new ReportGenerator().generateNextChatHtml(chat, new ThreemaAccount());
        return new String(html, StandardCharsets.UTF_8);
    }

    @Test
    public void testVariablesInMessagesAreNotReplaced() {
        String html = generateHtml("Group", TEXTS);
        for (String text : TEXTS) {
            assertTrue(text, html.contains(text));
        }
    }

    @Test
    public void testVariablesInTitleAreNotReplaced() {
        String html = generateHtml("${javascript}", "text");
        assertTrue(html.contains("Threema Group - ${javascript}"));
    }

    @Test
    public void testTitleIsEncoded() {
        String name = "</title><b>Tom</b> & \"Jo\u00e3o\"";
        String html = generateHtml(name, "text");
        assertFalse(html.contains("<b>Tom"));
        // the name is still shown as it is in the database
        Document doc = Jsoup.parse(html);
        assertEquals(name, doc.title());
        assertTrue(doc.select("#topbar").text().contains("Threema Group - " + name));
    }

    @Test
    public void testTemplateVariablesAreReplaced() {
        String html = generateHtml("Group", "text");
        for (String key : new String[] { "id", "title", "avatar", "css", "javascript", "messages", "favicon" }) {
            assertFalse(key, html.contains("${" + key + "}"));
        }
    }
}
