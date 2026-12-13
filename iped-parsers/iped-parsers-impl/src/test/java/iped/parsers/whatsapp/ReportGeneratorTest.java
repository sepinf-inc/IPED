package iped.parsers.whatsapp;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;

import org.junit.Test;

import iped.parsers.whatsapp.Message.MessageType;

/**
 * The messages and the title of a chat are data of the evidence: variables in
 * them must be shown as they are, never replaced (#3220).
 */
public class ReportGeneratorTest {

    private static final String[] TEXTS = { "${sys:user.name}", "${env:PATH}", "${css}", "${messages}" };

    private static String generateHtml(String subject, String... texts) {
        Chat chat = new Chat(new WAContact("0000-1111@g.us"));
        chat.setGroupChat(true);
        chat.setSubject(subject);
        long id = 1;
        for (String text : texts) {
            Message m = new Message();
            m.setId(id++);
            m.setRemoteResource("0000@s.whatsapp.net");
            m.setMessageType(MessageType.TEXT_MESSAGE);
            m.setData(text);
            m.setTimeStamp(new Date(0));
            chat.add(m);
        }
        byte[] html = new ReportGenerator().generateNextChatHtml(chat, new WAContactsDirectory(),
                new WAAccount("0000@s.whatsapp.net"), 0, new HashMap<String, Integer>());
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
        assertTrue(html.contains("WhatsApp Group - ${javascript}"));
    }

    @Test
    public void testTemplateVariablesAreReplaced() {
        String html = generateHtml("Group", "text");
        for (String key : new String[] { "id", "title", "avatar", "css", "javascript", "messages", "favicon" }) {
            assertFalse(key, html.contains("${" + key + "}"));
        }
    }
}
