package iped.parsers.whatsapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;

import org.jsoup.Jsoup;
import org.junit.Test;

import iped.parsers.whatsapp.Message.MessageType;

/**
 * The messages and the title of a chat are data of the evidence: variables in
 * them must be shown as they are, never replaced (#3220).
 */
public class ReportGeneratorTest {

    private static final String[] TEXTS = { "${sys:user.name}", "${env:PATH}", "${css}", "${messages}" };

    private static String generateHtml(Chat chat) {
        byte[] html = new ReportGenerator().generateNextChatHtml(chat, new WAContactsDirectory(),
                new WAAccount("0000@s.whatsapp.net"), 0, new HashMap<String, Integer>());
        return new String(html, StandardCharsets.UTF_8);
    }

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
        return generateHtml(chat);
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
    public void testTitleIsEncoded() {
        String html = generateHtml("<b>Tom</b> & \"Jo\u00e3o\"", "text");
        assertFalse(html.contains("<b>Tom"));
        assertTrue(html.contains("WhatsApp Group - &lt;b&gt;Tom&lt;/b&gt; &amp; "));
        // the name is still shown as it is in the database
        assertTrue(Jsoup.parse(html).select("#topbar").text().contains("WhatsApp Group - <b>Tom</b> & \"Jo\u00e3o\""));
    }

    @Test
    public void testTemplateVariablesAreReplaced() {
        String html = generateHtml("Group", "text");
        for (String key : new String[] { "id", "title", "avatar", "css", "javascript", "messages", "favicon" }) {
            assertFalse(key, html.contains("${" + key + "}"));
        }
    }

    private static MessageAddOn newReaction(String reaction, long time) {
        MessageAddOn addOn = new MessageAddOn();
        addOn.setReaction(reaction);
        addOn.setRemoteResource("0000@s.whatsapp.net");
        addOn.setTimeStamp(new Date(time));
        return addOn;
    }

    /**
     * The reactions are shown sorted by time, but the ones of the message must not
     * be sorted, as another thread may be reading them.
     */
    @Test
    public void testReactionsOfTheMessageAreNotChanged() {
        MessageAddOn last = newReaction("lastReaction", 2000);
        MessageAddOn first = newReaction("firstReaction", 1000);
        Message m = new Message();
        m.setId(1);
        m.setRemoteResource("0000@s.whatsapp.net");
        m.setData("text");
        m.setTimeStamp(new Date(0));
        m.addMessageAddOn(last);
        m.addMessageAddOn(first);
        Chat chat = new Chat(new WAContact("0000@s.whatsapp.net"));
        chat.add(m);

        String html = generateHtml(chat);

        int firstPos = html.indexOf("firstReaction");
        assertTrue(firstPos > 0);
        assertTrue(html.indexOf("lastReaction") > firstPos);
        assertEquals(Arrays.asList(last, first), m.getAddOns());
    }
}
