package iped.parsers.whatsapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import iped.parsers.whatsapp.Message.MessageQuotedType;
import iped.parsers.whatsapp.Message.MessageType;

/**
 * Clicking a quote must go to the quoted message, also when it is a recovered
 * deleted message with the id of an active one (#3222), and point to its
 * fragment when it is in another one (#2704).
 */
public class ReportGeneratorQuoteTest {

    private static Message newMessage(long id, String text, long time) {
        Message m = new Message();
        m.setId(id);
        m.setRemoteResource("0000@s.whatsapp.net");
        m.setMessageType(MessageType.TEXT_MESSAGE);
        // larger than the buffer of the writer, so the size of the fragment is updated
        m.setData(text + " " + "x".repeat(10000));
        m.setTimeStamp(new Date(time));
        return m;
    }

    /** @return the HTML of each fragment, one message per fragment */
    private static List<String> generateFragments(Chat chat) {
        ReportGenerator generator = new ReportGenerator();
        generator.setMinChatSplitSize(1);
        Map<String, Integer> fragFromId = new HashMap<>();
        List<String> fragments = new ArrayList<>();
        byte[] html;
        while ((html = generator.generateNextChatHtml(chat, new WAContactsDirectory(),
                new WAAccount("0000@s.whatsapp.net"), fragments.size(), fragFromId)) != null) {
            fragments.add(new String(html, StandardCharsets.UTF_8));
        }
        return fragments;
    }

    @Test
    public void testQuoteOfRecoveredMessageWithIdOfActiveOne() {
        Message active = newMessage(500, "active message", 1000);
        Message recovered = newMessage(500, "recovered message", 2000);
        recovered.setDeleted(true);
        Message reply = newMessage(501, "reply", 3000);
        reply.setQuoted(true);
        recovered.setMessageQuotedType(MessageQuotedType.QUOTE_FOUND);
        reply.setMessageQuote(recovered);

        Chat chat = new Chat(new WAContact("0000@s.whatsapp.net"));
        chat.add(active);
        chat.add(recovered);
        chat.add(reply);

        List<String> fragments = generateFragments(chat);
        assertEquals(3, fragments.size());

        String recoveredId = recovered.getUniqueId();
        assertTrue(fragments.get(1).contains("<div class=\"line\" id=\"" + recoveredId + "\">"));
        // the anchor of the recovered message, in the second fragment
        assertTrue(fragments.get(2).contains("onclick=\"goToAnchorId('" + recoveredId + "',1);\""));
    }

    @Test
    public void testQuoteOfActiveMessage() {
        Message active = newMessage(500, "active message", 1000);
        Message reply = newMessage(501, "reply", 2000);
        reply.setQuoted(true);
        active.setMessageQuotedType(MessageQuotedType.QUOTE_FOUND);
        reply.setMessageQuote(active);

        Chat chat = new Chat(new WAContact("0000@s.whatsapp.net"));
        chat.add(active);
        chat.add(reply);

        List<String> fragments = generateFragments(chat);
        assertEquals(2, fragments.size());
        assertTrue(fragments.get(1).contains("onclick=\"goToAnchorId('500',0);\""));
    }
}
