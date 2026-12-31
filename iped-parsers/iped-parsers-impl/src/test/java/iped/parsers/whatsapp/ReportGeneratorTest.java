package iped.parsers.whatsapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;

import org.junit.Test;

import iped.parsers.util.Messages;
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

    private static final WAAccount OWNER = new WAAccount("5561900000000@s.whatsapp.net");

    private static WAContact newContact(int n) {
        return new WAContact("556190000000" + n + "@s.whatsapp.net");
    }

    private static Chat newGroup(WAContact... listed) {
        Chat chat = new Chat(new WAContact("0000-1111@g.us"));
        chat.setGroupChat(true);
        chat.setListedGroupMembers(new HashSet<>(Arrays.asList(listed)));
        chat.getGroupMembers().addAll(Arrays.asList(listed));
        for (int i = 0; i < 2; i++) {
            Message m = new Message();
            m.setId(i + 1);
            m.setRemoteResource(newContact(1).getFullId());
            m.setMessageType(MessageType.TEXT_MESSAGE);
            m.setData("text" + i);
            m.setTimeStamp(new Date(0));
            chat.add(m);
        }
        return chat;
    }

    private static String nextHtml(ReportGenerator generator, Chat chat, WAAccount account) {
        return new String(generator.generateNextChatHtml(chat, new WAContactsDirectory(), account, 0,
                new HashMap<String, Integer>()), StandardCharsets.UTF_8);
    }

    private static String title(String key, int count) {
        return Messages.getString("WhatsAppReport." + key) + ": " + count + "</summary>";
    }

    private static String tag(String key) {
        return " <b>[" + Messages.getString("WhatsAppReport." + key) + "]</b>";
    }

    @Test
    public void testGroupAdminsAndMembersAreShown() {
        Chat chat = newGroup(newContact(1), newContact(2), newContact(3));
        chat.getGroupAdmins().add(newContact(2));

        String html = nextHtml(new ReportGenerator(), chat, OWNER);

        assertTrue(html.contains(title("GroupAdmins", 1)));
        assertTrue(html.contains(title("GroupMembers", 3)));
        assertTrue(html.contains("<div>+5561900000002" + tag("GroupAdmin") + "</div>"));
        assertTrue(html.contains("<div>+5561900000003</div>"));
        assertFalse(html.contains(Messages.getString("WhatsAppReport.GroupNotListed")));
    }

    @Test
    public void testContactsNotListedAreNotCountedAsGroupMembers() {
        Chat chat = newGroup(newContact(1), newContact(2));
        chat.getGroupMembers().add(newContact(3));

        String html = nextHtml(new ReportGenerator(), chat, OWNER);

        assertTrue(html.contains(title("GroupMembers", 2)));
        assertTrue(html.contains(title("GroupNotListed", 1)));
        assertTrue(html.indexOf("+5561900000003") > html.indexOf(title("GroupNotListed", 1)));
    }

    @Test
    public void testDeviceOwnerIsMarkedInTheGroup() {
        Chat chat = newGroup(newContact(1), OWNER);
        chat.getGroupAdmins().add(OWNER);
        chat.setOwnerAdmin(true);

        String html = nextHtml(new ReportGenerator(), chat, OWNER);

        assertTrue(html.contains(tag("Owner") + "</div>"));
        assertTrue(html.contains(tag("Owner") + tag("GroupAdmin") + "</div>"));
    }

    @Test
    public void testUnknownDeviceOwnerIsShownAsOwner() {
        WAAccount unknown = new WAAccount("unknownAccount");
        unknown.setUnknown(true);
        Chat chat = newGroup(newContact(1), unknown);
        chat.setOwnerAdmin(true);

        String html = nextHtml(new ReportGenerator(), chat, unknown);

        assertTrue(html.contains(
                "<div>[" + Messages.getString("WhatsAppReport.Owner") + "]" + tag("GroupAdmin") + "</div>"));
        assertFalse(html.contains("unknownAccount"));
    }

    @Test
    public void testGroupInfoIsNotShownIfMembersListIsNotAvailable() {
        Chat chat = newGroup();
        chat.getGroupMembers().add(newContact(1));
        assertFalse(nextHtml(new ReportGenerator(), chat, OWNER).contains("class=\"groupinfo\""));

        chat = newGroup(newContact(1));
        chat.setGroupChat(false);
        assertFalse(nextHtml(new ReportGenerator(), chat, OWNER).contains("class=\"groupinfo\""));
    }

    @Test
    public void testGroupInfoIsShownOnlyInTheFirstFragment() {
        Chat chat = newGroup(newContact(1));
        ReportGenerator generator = new ReportGenerator();
        // larger than the output buffer, so the chat is split after the first message
        chat.getMessages().get(0).setData("a".repeat(100000));
        generator.setMinChatSplitSize(1000);

        assertTrue(nextHtml(generator, chat, OWNER).contains("class=\"groupinfo\""));
        assertFalse(nextHtml(generator, chat, OWNER).contains("class=\"groupinfo\""));
    }

    @Test
    public void testNamesOfGroupMembersAreEncoded() {
        WAContactsDirectory contacts = new WAContactsDirectory();
        contacts.getContact(newContact(1).getFullId()).setDisplayName("<script>alert(1)</script>");
        Chat chat = newGroup(newContact(1));

        String html = new String(new ReportGenerator().generateNextChatHtml(chat, contacts, OWNER, 0,
                new HashMap<String, Integer>()), StandardCharsets.UTF_8);

        assertTrue(html.contains("class=\"groupinfo\""));
        assertFalse(html.contains("<script>alert(1)"));
    }

    @Test
    public void testCopyOfTheChatKeepsTheListedMembers() {
        Chat chat = newGroup(newContact(1), newContact(2));
        assertEquals(chat.getListedGroupMembers(), new Chat(chat).getListedGroupMembers());
    }
}
