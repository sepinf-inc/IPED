package iped.parsers.signal;

import java.util.Arrays;
import java.util.Date;
import java.util.List;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.sax.BodyContentHandler;
import org.xml.sax.ContentHandler;

import iped.parsers.standard.StandardParser;
import iped.parsers.util.ConversationConstants;
import iped.properties.ExtraProperties;

/**
 * Unit tests for {@link SignalParser}.
 *
 * Fixture: test_signal.db — synthetic Signal Android database (NO aci column,
 * intentionally absent to verify compatibility with pre-v5.15 Signal backups):
 *
 *   Recipients:
 *     1 – Alice Walker (+5511999990001) [profile_joined_name]
 *     2 – Bob Costa   (+5511999990002) [system_joined_name]
 *     3 – Group placeholder (GRP001FORENSICS)
 *     4 – phone-only  (+5511999990004) [no name fields]
 *     5 – Device Owner (+5511999990005) [profile_joined_name] — self (device owner;
 *         from_recipient_id on all outgoing messages; member of the group)
 *     6 – no phone and no name, only an aci (phone number privacy)
 *     7 – no phone and no name, only a username
 *     8 – a call link, which has calls but no conversation
 *     9, 10 – two different people whose only identity is the same profile name
 *
 *   Recipients 1, 2, 4 and 5 also carry an aci, as real databases do, so the phone
 *   number stays the identifier for contacts that have one.
 *
 *   Threads (DESC by date → group first, then phone-only, then alice, then the two
 *   contacts with no phone number):
 *     2 – Group "Operacao Digital"  (date=1700001000000)
 *     3 – Phone-only                (date=1700000500000)
 *     1 – Alice Walker              (date=1700000100000)
 *
 *   Messages (base types from MessageTypes.java; text rows also carry the
 *   SECURE_MESSAGE_BIT and PUSH_MESSAGE_BIT flags a real database has, so the
 *   base-type masking is exercised):
 *     Thread 1 (Alice):  incoming (20), sent (23), null-body sent (23),
 *                        system JOINED_TYPE (4, filtered), an edited message kept as
 *                        two rows (the earlier one points at the latest through
 *                        latest_revision_id), which are one message with a previous
 *                        version, one deleted by the sender, plus a story
 *                        and a story reply, which are not conversation messages
 *     Thread 2 (Group):  incoming from Alice (20), incoming from Bob (20, emoji+HTML
 *                        chars), OUTGOING from self (23) — tests group outgoing
 *                        recipient, GROUP_CALL (12), and incoming from recipient 4,
 *                        who is NOT in group_membership (a former member)
 *     Thread 3 (Phone):  outgoing audio call (2), incoming audio call (1),
 *                        missed audio call (3), missed video call (8)
 *
 *   Calls (table call). Only the message rows a call row points to are replaced, so
 *   the missed video call row 12, which has no call row, is still extracted from the
 *   message table, and calls with no message row exist only here:
 *     peer 4: outgoing audio accepted (msg 8), incoming audio accepted (msg 9),
 *             incoming audio missed (msg 10), incoming video declined (no msg row)
 *     peer 3: outgoing group call accepted (msg 11), incoming group call rung by
 *             Alice (no msg row, ringer=1), generic group call event with no ringer
 *
 *   Expected output (extractMessages=true):
 *     8 x-signal-chat + 18 x-signal-message + 9 x-signal-call = 35 docs
 */
public class SignalParserTest extends AbstractPkgTest {

    private static final String FIXTURE = "test-files/test_signal.db";

    private static final int EXPECTED_CHAT_DOCS    = 8;  // 7 threads + the call-link calls
    // System rows excluded; the story and the reply to it are messages of their thread
    private static final int EXPECTED_MESSAGE_DOCS = 18;
    // Calls are items of their own type, as WhatsApp and Telegram calls are
    private static final int EXPECTED_CALL_DOCS = 9;

    /** A message or a call: the items a conversation is broken into. */
    private static boolean isMessageOrCall(String contentType) {
        return SignalParser.SIGNAL_MESSAGE.toString().equals(contentType)
                || SignalParser.SIGNAL_CALL.toString().equals(contentType);
    }
    // Chats, messages and one item per person in the recipient table
    private static final int EXPECTED_TOTAL_DOCS   = 40;

    private static final String EXPECTED_GROUP_TITLE      = "Signal Group - Operacao Digital";
    private static final String EXPECTED_INDIVIDUAL_TITLE = "Signal Chat - Alice Walker (+5511999990001)";
    private static final String EXPECTED_PHONE_TITLE      = "Signal Chat - [+5511999990004]";

    private static final String ALICE_FULL_ID = "Alice Walker (+5511999990001)";
    private static final String BOB_FULL_ID   = "Bob Costa (+5511999990002)";
    private static final String SELF_FULL_ID  = "Device Owner (+5511999990005)";

    private EmbeddedSignalParser parse(boolean extractMessages) throws Exception {
        return parse(extractMessages, 6000000);
    }

    private EmbeddedSignalParser parse(boolean extractMessages, int minChatSplitSize) throws Exception {
        SignalParser parser = new SignalParser();
        parser.setExtractMessages(extractMessages);
        parser.setMinChatSplitSize(minChatSplitSize);

        ContentHandler handler = new BodyContentHandler(-1);
        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, SignalParser.SIGNAL_DB.toString());

        try (TikaInputStream is = TikaInputStream.get(getClass().getClassLoader().getResourceAsStream(FIXTURE))) {
            assertNotNull("Fixture not found: " + FIXTURE, is);
            parser.parse(is, handler, metadata, signalContext);
        }
        return signalTracker;
    }

    // ── Document counts ───────────────────────────────────────────────────────

    public void testTotalDocumentCount() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertEquals("Expected " + EXPECTED_TOTAL_DOCS + " total embedded documents",
                EXPECTED_TOTAL_DOCS, tracker.contentTypes.size());
    }

    public void testChatDocumentCount() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        long chatCount = tracker.contentTypes.stream()
                .filter(t -> t.equals(SignalParser.SIGNAL_CHAT.toString()))
                .count();
        assertEquals(EXPECTED_CHAT_DOCS, (int) chatCount);
    }

    public void testMessageDocumentCount() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        long msgCount = tracker.contentTypes.stream()
                .filter(t -> t.equals(SignalParser.SIGNAL_MESSAGE.toString()))
                .count();
        assertEquals("System messages must be excluded from indexed message count",
                EXPECTED_MESSAGE_DOCS, (int) msgCount);
    }

    public void testCallsAreCallItems() throws Exception {
        // As WhatsApp and Telegram calls, so that they are listed under Calls and drawn as
        // calls in the graph; the message rows the call rows replace are not repeated
        EmbeddedSignalParser tracker = parse(true);
        assertEquals(EXPECTED_CALL_DOCS, (int) tracker.contentTypes.stream()
                .filter(t -> t.equals(SignalParser.SIGNAL_CALL.toString())).count());
    }

    // ── Chat ordering and titles ──────────────────────────────────────────────

    public void testGroupChatIsFirst() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertFalse("titles should not be empty", tracker.titles.isEmpty());
        assertEquals("Group chat must come first (most recent thread)",
                EXPECTED_GROUP_TITLE, tracker.titles.get(0));
    }

    public void testIndividualChatTitle() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Individual chat title must be present",
                tracker.titles.contains(EXPECTED_INDIVIDUAL_TITLE));
    }

    public void testPhoneOnlyContactTitle() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Phone-only contact must show e164 number when no name is available",
                tracker.titles.contains(EXPECTED_PHONE_TITLE));
    }

    // ── Message bodies ────────────────────────────────────────────────────────

    public void testGroupMessageBodyAlice() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Alice's group message body must be present",
                tracker.messageBodies.contains("Hi team, forensics meeting tomorrow!"));
    }

    public void testIndividualReceivedMessageBody() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Received message body must be present",
                tracker.messageBodies.contains("Hello from Alice!"));
    }

    public void testIndividualSentMessageBody() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Sent message body must be present",
                tracker.messageBodies.contains("Hi Alice, how are you?"));
    }

    public void testNullBodyIsLabeledAttachment() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Null-body message must be labeled [Empty message], since attachments "
                + "are not extracted yet and the body is also null for deleted rows",
                tracker.messageBodies.contains("[Empty message]"));
    }

    public void testEmojiAndSpecialCharsInMessageBody() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        // Body stored raw in MESSAGE_BODY metadata (HTML escaping is only for the report)
        String expected = "🔒 Evidência & <prova> \"anexada\"";
        assertTrue("Emoji and HTML-special chars must pass through unescaped in MESSAGE_BODY",
                tracker.messageBodies.contains(expected));
    }

    /** The indexed body of a call, in the language of the processing. */
    private static String call(String key, String outcomeKey) {
        String text = SignalEvents.text(key);
        if (outcomeKey != null)
            text += " (" + SignalEvents.text(outcomeKey) + ")";
        return "[" + text + "]";
    }

    private static boolean isCallBody(String body) {
        for (String key : new String[] { "Call.IncomingVoice", "Call.IncomingVideo", "Call.OutgoingVoice",
                "Call.OutgoingVideo", "Call.MissedVoice", "Call.MissedVideo", "Call.DeclinedVoice",
                "Call.DeclinedVideo", "Call.UnansweredVoice", "Call.UnansweredVideo", "Call.Group",
                "Call.IncomingGroup", "Call.OutgoingGroup", "Call.MissedGroup" })
            if (body.startsWith("[" + SignalEvents.text(key) + " (") || body.equals("[" + SignalEvents.text(key) + "]"))
                return true;
        return false;
    }

    public void testCallBodyLabels() throws Exception {
        // Calls come from the call table, which knows direction, media and outcome
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Outgoing audio call must describe its outcome",
                tracker.messageBodies.contains(call("Call.OutgoingVoice", "Call.Outcome.Accepted")));
        assertTrue("Incoming missed call must be described as missed",
                tracker.messageBodies.contains(call("Call.MissedVoice", null)));
        assertTrue("Group call must be described as such",
                tracker.messageBodies.contains(call("Call.OutgoingGroup", "Call.Outcome.Accepted")));
    }

    public void testCallWhosePeerHasNoConversationIsExtracted() throws Exception {
        // Signal keeps call link calls in the calls tab without creating a conversation,
        // so reading the call table per conversation alone would never see them
        EmbeddedSignalParser tracker = parse(true);
        // Signal describes call link calls as group calls; recipient 8 has no thread
        assertEquals("A call whose peer has no thread must still be extracted", 2,
                tracker.messageBodies.stream().filter(call("Call.OutgoingGroup", "Call.Outcome.Accepted")::equals).count());
    }

    public void testCallWithoutMessageRowIsExtracted() throws Exception {
        // A call whose message row is gone has message_id NULL and exists only in the
        // call table: reading messages alone would lose it
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Call with no message row must still be extracted",
                tracker.messageBodies.contains(call("Call.DeclinedVideo", null)));
    }

    public void testCallsAreNotCountedTwice() throws Exception {
        // Call rows exist in both tables; they must be read from the call table only
        EmbeddedSignalParser tracker = parse(true);
        // 8 rows in the call table, plus message row 12, which has none
        long callBodies = tracker.messageBodies.stream().filter(SignalParserTest::isCallBody).count();
        assertEquals("Each call must produce exactly one message", 9, callBodies);
        assertTrue("A generic group call event carries no outcome in its label",
                tracker.messageBodies.contains(call("Call.Group", null)));
    }

    public void testCallRowWithoutCallTableEntryIsKept() throws Exception {
        // Message row 12 is a missed video call with no row in the call table: it must
        // still be extracted, since only rows a call row points to are replaced
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Call present only in the message table must be kept",
                tracker.messageBodies.contains(call("Call.MissedVideo", null)));
    }

    public void testGroupCallWithoutRingerHasNoSender() throws Exception {
        // With no ringer recorded, the caller is unknown — attributing the call to the
        // group recipient would invent a person node in link analysis
        EmbeddedSignalParser tracker = parse(true);
        // Recipient 3 is the group placeholder, which has no name, phone or account id
        assertFalse("The group recipient must not be reported as a caller",
                tracker.messageFroms.contains("Unknown (rid:3)"));
    }

    public void testIncomingGroupCallSenderIsTheRinger() throws Exception {
        // On a group thread the peer is the group itself, so the caller must come from
        // the ringer column — otherwise the group would be reported as the sender
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Incoming group call must be attributed to the ringer",
                tracker.messageFroms.contains(ALICE_FULL_ID));
        assertTrue("Incoming group call must be described as a group call",
                tracker.messageBodies.contains(call("Call.IncomingGroup", "Call.Outcome.Accepted")));
    }

    public void testSentMessagesUseBaseSentType() throws Exception {
        // BASE_SENT_TYPE (23) is what real databases store for sent messages, and it
        // arrives with flag bits set. Both bodies below come from such rows: if the
        // base-type masking regressed they would be classified as system and dropped.
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Sent message with flag bits must be indexed",
                tracker.messageBodies.contains("Hi Alice, how are you?"));
        assertTrue("Sent group message with flag bits must be indexed",
                tracker.messageBodies.contains("Yes, I will be there."));
    }

    // ── FROM / TO / participants ──────────────────────────────────────────────

    public void testGroupMessageSenderIsAlice() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Alice must appear as a group message sender",
                tracker.messageFroms.contains(ALICE_FULL_ID));
    }

    public void testGroupOutgoingBody() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Group outgoing message body must be present",
                tracker.messageBodies.contains("Yes, I will be there."));
    }

    public void testGroupOutgoingMessageTo() throws Exception {
        // When self sends a message in a group, the recipient must be the group title,
        // NOT "Unknown" (which is what the group placeholder contact returns via getFullId())
        EmbeddedSignalParser tracker = parse(true);
        // The group_id is appended so untitled or same-named groups stay distinct nodes
        assertTrue("Group outgoing message must have group title and id as recipient",
                tracker.messageTos.contains(EXPECTED_GROUP_TITLE + " (id:GRP001FORENSICS)"));
    }

    public void testFormerGroupMemberIsNamed() throws Exception {
        // Senders are resolved against the whole recipient table, not just current group
        // membership, so someone who left the group is still identified by name/number
        // instead of falling back to "Unknown".
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Former group member must be named as sender",
                tracker.messageFroms.contains("[+5511999990004]"));
        assertFalse("No group message should fall back to Unknown",
                tracker.messageFroms.contains("Unknown"));
    }

    public void testGroupMessageSenderIsBob() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Bob must appear as a group message sender (emoji message)",
                tracker.messageFroms.contains(BOB_FULL_ID));
    }

    public void testOutgoingMessageRecipient() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Outgoing message recipient must be Alice",
                tracker.messageTos.contains(ALICE_FULL_ID));
    }

    public void testCallOutgoingIsFromMe() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Outgoing call must have phone contact as TO",
                tracker.messageTos.contains("[+5511999990004]"));
        assertTrue("Outgoing messages must carry self as sender",
                tracker.messageFroms.contains(SELF_FULL_ID));
    }

    // ── Phase 2: device owner (self) in the participants ──────────────────────

    public void testSelfInParticipants() throws Exception {
        // Self (device owner, identified from from_recipient_id on outgoing messages)
        // must appear as the first participant of every chat, matching the
        // convention established by the WhatsApp and Threema parsers.
        EmbeddedSignalParser tracker = parse(true);
        long selfCount = tracker.participants.stream()
                .filter(p -> p.equals(SELF_FULL_ID))
                .count();
        assertEquals("Self must appear as participant in every chat",
                EXPECTED_CHAT_DOCS, (int) selfCount);
    }

    public void testGroupParticipantAlice() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Alice must appear as a group participant",
                tracker.participants.contains(ALICE_FULL_ID));
    }

    // ── Conversation id of groups ─────────────────────────────────────────────

    public void testGroupIdUsesActualSignalGroupId() throws Exception {
        // The conversation id must be the actual Signal group_id from recipient.group_id,
        // NOT a synthetic "SignalThread_<id>" string, so link analysis can correlate
        // the same group across multiple databases.
        EmbeddedSignalParser tracker = parse(true);
        assertEquals("Exactly one group chat must have its group id", 1, tracker.groupIds.size());
        assertEquals("The conversation id must be the actual Signal group_id from the recipient table",
                "GRP001FORENSICS", tracker.groupIds.get(0));
    }

    // ── Conversation and Communication metadata ───────────────────────────────

    private static final String PARTICIPANTS = ExtraProperties.CONVERSATION_PARTICIPANTS;
    private static final String FROM = ExtraProperties.COMMUNICATION_FROM;
    private static final String TO = ExtraProperties.COMMUNICATION_TO;
    private static final String ID = ExtraProperties.CONVERSATION_SUFFIX_ID;
    private static final String NAME = ExtraProperties.CONVERSATION_SUFFIX_NAME;
    private static final String PHONE = ExtraProperties.CONVERSATION_SUFFIX_PHONE;
    private static final String USERNAME = ExtraProperties.CONVERSATION_SUFFIX_USERNAME;

    private static final String ALICE_ACI = "11111111-0000-0000-0000-000000000001";
    private static final String SELF_ACI  = "55555555-0000-0000-0000-000000000005";

    private static Metadata byTitle(List<Metadata> items, String title) {
        for (Metadata m : items)
            if (title.equals(m.get(org.apache.tika.metadata.TikaCoreProperties.TITLE)))
                return m;
        fail("No item titled " + title);
        return null;
    }

    private static Metadata byBody(List<Metadata> items, String body) {
        for (Metadata m : items)
            if (body.equals(m.get(ExtraProperties.MESSAGE_BODY)))
                return m;
        fail("No message with body " + body);
        return null;
    }

    private static List<String> values(Metadata m, String name) {
        return Arrays.asList(m.getValues(name));
    }

    public void testGroupConversationMetadata() throws Exception {
        Metadata chat = byTitle(parse(true).chats, EXPECTED_GROUP_TITLE);
        assertEquals(ConversationConstants.TYPE_GROUP, chat.get(ExtraProperties.CONVERSATION_TYPE));
        assertEquals("GRP001FORENSICS", chat.get(ExtraProperties.CONVERSATION_ID));
        assertEquals("Operacao Digital", chat.get(ExtraProperties.CONVERSATION_NAME));
        assertEquals("The owner first, then the members",
                Arrays.asList(SELF_FULL_ID, ALICE_FULL_ID, BOB_FULL_ID), values(chat, PARTICIPANTS));
        assertTrue(values(chat, PARTICIPANTS + ID).contains(ALICE_ACI));
        assertTrue(values(chat, PARTICIPANTS + NAME).contains("Bob Costa"));
        assertTrue(values(chat, PARTICIPANTS + PHONE).contains("+5511999990002"));
        // System rows aside: 3 messages, the former member's and 3 calls
        assertEquals(7, (int) chat.getInt(ExtraProperties.CONVERSATION_MESSAGES_COUNT));
        assertEquals("false", chat.get(ExtraProperties.CONVERSATION_IS_EMPTY));
    }

    public void testOneOnOneConversationMetadata() throws Exception {
        Metadata chat = byTitle(parse(true).chats, EXPECTED_INDIVIDUAL_TITLE);
        assertEquals(ConversationConstants.TYPE_ONEONONE, chat.get(ExtraProperties.CONVERSATION_TYPE));
        assertEquals("The account id (ACI) identifies the conversation", ALICE_ACI,
                chat.get(ExtraProperties.CONVERSATION_ID));
        assertEquals("Alice Walker", chat.get(ExtraProperties.CONVERSATION_NAME));
        assertEquals(Arrays.asList(SELF_FULL_ID, ALICE_FULL_ID), values(chat, PARTICIPANTS));
        assertNull("Only groups have administrators", chat.get(ExtraProperties.CONVERSATION_ADMINS));
    }

    public void testEveryConversationNamesTheOwnerAccount() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertEquals(EXPECTED_CHAT_DOCS, tracker.chats.size());
        for (Metadata chat : tracker.chats) {
            assertEquals(SELF_FULL_ID, chat.get(ExtraProperties.CONVERSATION_ACCOUNT));
            assertEquals(SELF_ACI, chat.get(ExtraProperties.CONVERSATION_ACCOUNT + ID));
            assertEquals("Device Owner", chat.get(ExtraProperties.CONVERSATION_ACCOUNT + NAME));
            assertEquals("+5511999990005", chat.get(ExtraProperties.CONVERSATION_ACCOUNT + PHONE));
            assertNotNull(chat.get(ExtraProperties.CONVERSATION_TYPE));
        }
    }

    public void testContactWithOnlyAUsernameFillsItsUsernameField() throws Exception {
        Metadata chat = byTitle(parse(true).chats, "Signal Chat - [@carol.42]");
        assertEquals(Arrays.asList("carol.42"), values(chat, PARTICIPANTS + USERNAME));
        assertEquals("With no account id or phone number, the username identifies the conversation",
                "carol.42", chat.get(ExtraProperties.CONVERSATION_ID));
    }

    public void testRecipientIdIsNotAnIdField() throws Exception {
        // The recipient id the party string falls back to is a row of this database only:
        // the id fields are for what identifies the account outside it
        Metadata chat = byTitle(parse(true).chats, "Signal Chat - Ana (rid:10)");
        assertEquals(Arrays.asList(SELF_FULL_ID, "Ana (rid:10)"), values(chat, PARTICIPANTS));
        assertEquals("Only the owner has an account id", Arrays.asList(SELF_ACI), values(chat, PARTICIPANTS + ID));
        assertEquals("Ana", chat.get(ExtraProperties.CONVERSATION_NAME));
    }

    public void testOutgoingMessagePartyFields() throws Exception {
        Metadata msg = byBody(parse(true).communications, "Hi Alice, how are you?");
        assertEquals(ConversationConstants.DIRECTION_OUTGOING, msg.get(ExtraProperties.COMMUNICATION_DIRECTION));
        assertEquals(SELF_FULL_ID, msg.get(FROM));
        assertEquals(SELF_ACI, msg.get(FROM + ID));
        assertEquals("Device Owner", msg.get(FROM + NAME));
        assertEquals("+5511999990005", msg.get(FROM + PHONE));
        assertEquals(ALICE_FULL_ID, msg.get(TO));
        assertEquals(ALICE_ACI, msg.get(TO + ID));
        assertEquals("Alice Walker", msg.get(TO + NAME));
        assertEquals("+5511999990001", msg.get(TO + PHONE));
        assertNotNull(msg.get(ExtraProperties.COMMUNICATION_DATE));
        assertNull("Not a group message", msg.get(ExtraProperties.IS_GROUP_MESSAGE));
    }

    public void testIncomingGroupMessagePartyFields() throws Exception {
        Metadata msg = byBody(parse(true).communications, "Hi team, forensics meeting tomorrow!");
        assertEquals(ConversationConstants.DIRECTION_INCOMING, msg.get(ExtraProperties.COMMUNICATION_DIRECTION));
        assertEquals(ALICE_FULL_ID, msg.get(FROM));
        assertEquals(ALICE_ACI, msg.get(FROM + ID));
        // The recipient is the group: its id and name, in the fields of their own
        assertEquals(Arrays.asList(EXPECTED_GROUP_TITLE + " (id:GRP001FORENSICS)"), values(msg, TO));
        assertEquals("GRP001FORENSICS", msg.get(TO + ID));
        assertEquals("Operacao Digital", msg.get(TO + NAME));
        assertEquals("true", msg.get(ExtraProperties.IS_GROUP_MESSAGE));
    }

    public void testGroupCallWithoutRingerHasNoDirection() throws Exception {
        // Its row carries no direction and names nobody: neither is guessed
        List<Metadata> items = parse(true).communications;
        Metadata call = byBody(items, call("Call.Group", null));
        assertNull(call.get(FROM));
        assertNull(call.get(ExtraProperties.COMMUNICATION_DIRECTION));
        Metadata rung = byBody(items, call("Call.IncomingGroup", "Call.Outcome.Accepted"));
        assertEquals(ConversationConstants.DIRECTION_INCOMING, rung.get(ExtraProperties.COMMUNICATION_DIRECTION));
    }

    // ── USER_ACCOUNT_TYPE (required for IPED communication graph) ────────────

    public void testMessageHasUserAccountType() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertEquals("Every message doc must carry USER_ACCOUNT_TYPE",
                EXPECTED_MESSAGE_DOCS + EXPECTED_CALL_DOCS, tracker.userAccountTypes.size());
        assertTrue("USER_ACCOUNT_TYPE must be the service name, as the other parsers do",
                tracker.userAccountTypes.stream().allMatch(t -> t.equals(SignalParser.SIGNAL)));
    }

    // ── Dates ─────────────────────────────────────────────────────────────────

    public void testMessageDatesPresent() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        assertEquals("All indexable messages must have a date",
                EXPECTED_MESSAGE_DOCS + EXPECTED_CALL_DOCS, tracker.messageDates.size());
    }

    // ── Template injection prevention ────────────────────────────────────────

    public void testTemplateInjectionInGroupTitle() throws Exception {
        // A group named "${messages}" or "${javascript}" must not cause the template
        // placeholders to be re-evaluated after substitution (report corruption / evidence
        // integrity attack). The ReportGenerator uses single-pass Matcher.replaceAll() to
        // prevent this. We verify by directly exercising the HTML generator.
        SignalContact injectedGroup = new SignalContact(99L, null, null, null, null, null, "INJECT001");
        SignalChat chat = new SignalChat();
        chat.setId(99L);
        chat.setContact(injectedGroup);
        chat.setGroupTitle("${messages}");  // attacker-controlled group name
        chat.setMessages(new java.util.ArrayList<>());

        ReportGenerator gen = new ReportGenerator();
        byte[] html = gen.generateChatHtml(chat);
        String output = new String(html, java.nio.charset.StandardCharsets.UTF_8);

        // The literal string "${messages}" must appear in the title position,
        // NOT cause message duplication or blank-out.
        assertTrue("Injected placeholder must appear escaped in title",
                output.contains("${messages}"));
        // Must not contain a second &lt;div class=&quot;messages&quot;&gt; block
        // from the title position (template duplication check).
        int messagesBlockCount = countOccurrences(output, "<div id=\"conversation\">");
        assertEquals("Messages block must appear exactly once (no duplication from title injection)",
                1, messagesBlockCount);
    }

    private static int countOccurrences(String text, String sub) {
        int count = 0, idx = 0;
        while ((idx = text.indexOf(sub, idx)) != -1) { count++; idx += sub.length(); }
        return count;
    }

    // ── Contacts without a phone number ──────────────────────────────────────

    public void testSameProfileNameDoesNotCollapseIntoOneIdentity() throws Exception {
        // Two people whose only identity is the same profile name would otherwise share a
        // single account node in link analysis, merging their conversations
        EmbeddedSignalParser tracker = parse(true);
        long anas = tracker.messageFroms.stream().filter(f -> f.startsWith("Ana")).distinct().count();
        assertEquals("Each contact named Ana must keep its own identity", 2, anas);
    }

    public void testGroupUpdateBodyBlobDoesNotReachTheReport() throws Exception {
        // The fixture has a group update carrying the serialized protobuf Signal stores
        // in the body; the report must show the event, not the blob
        EmbeddedSignalParser tracker = parse(true);
        assertFalse("The serialized group update must not be indexed as a message",
                tracker.messageBodies.stream().anyMatch(b -> b.contains("CAESGQoUChIKEP")));
    }

    public void testContactWithOnlyAnAciIsIdentifiedByIt() throws Exception {
        // Since phone number privacy a contact may have no phone and no name. The account
        // id is then the only stable identifier: without it two such people would share a
        // single node in link analysis, and could not be matched across devices.
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("A contact known only by its account id must be identified by it",
                tracker.messageFroms.contains("[ID:aaaaaaaa-1111-2222-3333-bbbbbbbbbbbb]"));
    }

    public void testContactWithOnlyAUsernameIsIdentifiedByIt() throws Exception {
        EmbeddedSignalParser tracker = parse(true);
        // The username itself identifies the account, including on another device
        assertTrue("A contact known only by its username must be identified by it",
                tracker.messageFroms.contains("[@carol.42]"));
    }

    // ── Edited, deleted and story rows ───────────────────────────────────────

    public void testEditedMessageKeepsItsEarlierRevisionAsAPreviousVersion() throws Exception {
        // Signal keeps every revision of an edited message and shows only the last one.
        // The edit history is evidence, so the earlier versions are kept in the message,
        // or they would read as separate messages the person never sent twice.
        EmbeddedSignalParser tracker = parse(true);
        Metadata msg = byBody(tracker.communications, "Meet at 10am");
        assertEquals("true", msg.get(ExtraProperties.COMMUNICATION_IS_EDITED));
        assertEquals(List.of("Meet at 9am"),
                Arrays.asList(msg.getValues(ExtraProperties.COMMUNICATION_PREVIOUS_VERSIONS)));
        // The message keeps the date it was first sent; the edit has its own
        assertEquals(new Date(1700000045000L), msg.getDate(ExtraProperties.COMMUNICATION_DATE));
        assertEquals(new Date(1700000046000L), msg.getDate(ExtraProperties.COMMUNICATION_EDIT_DATE));
        assertFalse("The earlier version is not a message of its own",
                tracker.messageBodies.stream().anyMatch(body -> body.contains("Meet at 9am")));

        Metadata plain = byBody(tracker.communications, "Hi Alice, how are you?");
        assertNull(plain.get(ExtraProperties.COMMUNICATION_IS_EDITED));
        assertNull(plain.get(ExtraProperties.COMMUNICATION_EDIT_DATE));
    }

    public void testConversationNoLongerListedIsFlagged() throws Exception {
        // A conversation removed on the device keeps its row, marked inactive, with the
        // messages still there. It is reported, but the report says Signal no longer
        // lists it, so nobody reads it as a conversation still on the phone.
        SignalChat removed = new SignalChat();
        removed.setId(42L);
        removed.setContact(new SignalContact(42L, "+5511999990042", null, null, null, null, null));
        removed.setListed(false);
        SignalMessage m = new SignalMessage();
        m.setBody("this conversation was removed on the device");
        m.setMessageType(SignalMessage.MessageType.INCOMING);
        removed.setMessages(new java.util.ArrayList<>(java.util.List.of(m)));

        String html = new String(new ReportGenerator().generateChatHtml(removed),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue("A conversation Signal no longer lists must say so",
                html.contains(SignalEvents.text("ChatNotListed")));
    }

    public void testEmptyInactiveThreadIsNotReportedAsRemoved() throws Exception {
        // A thread created and never used is inactive too: claiming it was removed would
        // put a deletion in the report that never happened
        SignalChat neverUsed = new SignalChat();
        neverUsed.setId(43L);
        neverUsed.setContact(new SignalContact(43L, "+5511999990043", null, null, null, null, null));
        neverUsed.setListed(false);
        neverUsed.setMessages(new java.util.ArrayList<>());

        String html = new String(new ReportGenerator().generateChatHtml(neverUsed),
                java.nio.charset.StandardCharsets.UTF_8);
        assertFalse("An empty inactive thread must not be reported as removed",
                html.contains(SignalEvents.text("ChatNotListed")));
    }

    public void testGroupUpdateShowsItsDescriptionNotTheRawBody() throws Exception {
        // Signal stores a serialized protobuf in the body of group updates; showing it
        // would put a base64 blob in the report where the event should be
        SignalChat chat = new SignalChat();
        chat.setId(44L);
        chat.setContact(new SignalContact(44L, null, null, null, null, null, "GRP44"));
        SignalMessage update = new SignalMessage();
        update.setMessageType(SignalMessage.MessageType.SYSTEM);
        update.setSystemDetail("Group updated");
        update.setBody("CAESGQoUChIKEP//////////////////AAAAABAB");  // protobuf blob
        chat.setMessages(new java.util.ArrayList<>(java.util.List.of(update)));

        String html = new String(new ReportGenerator().generateChatHtml(chat),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue("The event description must be shown", html.contains("Group updated"));
        assertFalse("The serialized body must not reach the report",
                html.contains("CAESGQoUChIKEP"));
    }

    public void testGroupUpdatesAreSystemEventsNotEmptyMessages() throws Exception {
        // A group update is stored as BASE_INBOX_TYPE with a flag above the base type and
        // carries no body: read by base type alone it would be indexed as an ordinary
        // incoming message with no content, one per membership change.
        EmbeddedSignalParser tracker = parse(true);
        assertEquals("Group updates and the timer change must not become message items",
                EXPECTED_MESSAGE_DOCS, (int) tracker.contentTypes.stream()
                        .filter(t -> t.equals(SignalParser.SIGNAL_MESSAGE.toString())).count());
    }

    public void testDeletionRecordedInDeletedByIsDetected() throws Exception {
        // Since Signal 8.x a deletion sets deleted_by and leaves remote_deleted at 0, so
        // reading only the old column would miss every recent deletion
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("A deletion recorded in deleted_by must be detected and attributed",
                tracker.messageBodies.contains("[Message deleted by " + ALICE_FULL_ID + "]"));
    }

    public void testViewOnceMediaIsLabeled() throws Exception {
        // Opened view-once media leaves a row with no body: without the label it is
        // indistinguishable from content that simply could not be decoded
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("View-once media must be labeled",
                tracker.messageBodies.contains("[View-once media]"));
    }

    public void testScheduledMessageIsLabeled() throws Exception {
        // A message composed with "send later" and never sent carries a future date and
        // an outgoing type: without the label it would read as a message actually sent
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("A scheduled message must say it was never sent",
                tracker.messageBodies.contains("[Scheduled, never sent] see you tomorrow"));
    }

    public void testMessageDeletedTheOldWayIsLabeled() throws Exception {
        // Older rows only carry remote_deleted, with no record of who deleted the message.
        // They have no body either, so without the label they would be indistinguishable
        // from content that simply could not be decoded.
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("A deleted message must say so even when nobody is named",
                tracker.messageBodies.contains("[Message deleted]"));
    }

    public void testStoriesAreLabeledAsSuch() throws Exception {
        // Stories and the replies to them are kept in their thread, flagged as such, so
        // they are never taken for ordinary chat messages
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("A story must be indexed labeled as a story",
                tracker.messageBodies.contains("[" + SignalEvents.text("Story.Label") + "] my story"));
        assertTrue("A reply to a story must be labeled as such",
                tracker.messageBodies.contains("[" + SignalEvents.text("Story.Reply") + "] reply to story"));
    }

    // ── Chat splitting ───────────────────────────────────────────────────────

    public void testLongChatIsSplitIntoFragments() throws Exception {
        // A split size of 1 byte forces a fragment per message
        EmbeddedSignalParser tracker = parse(true, 1);
        long chatCount = tracker.contentTypes.stream()
                .filter(t -> t.equals(SignalParser.SIGNAL_CHAT.toString()))
                .count();
        assertTrue("A split conversation must produce more chat items than conversations",
                chatCount > EXPECTED_CHAT_DOCS);
        assertTrue("Fragments must be numbered", tracker.titles.contains(EXPECTED_GROUP_TITLE + "_0"));
        assertTrue("Fragments must be numbered", tracker.titles.contains(EXPECTED_GROUP_TITLE + "_1"));
    }

    public void testSplittingKeepsEveryMessageExactlyOnce() throws Exception {
        // Splitting must not lose a message at a fragment boundary nor repeat one
        EmbeddedSignalParser split = parse(true, 1);
        long splitMsgs = split.contentTypes.stream().filter(SignalParserTest::isMessageOrCall).count();
        assertEquals("Split and unsplit runs must index the same messages",
                EXPECTED_MESSAGE_DOCS + EXPECTED_CALL_DOCS, (int) splitMsgs);
        assertTrue("A message body must still be indexed once",
                split.messageBodies.contains("Hi Alice, how are you?"));
        assertEquals("No message may be indexed twice", 1,
                split.messageBodies.stream().filter(b -> b.equals("Hi Alice, how are you?")).count());
    }

    public void testSplitGroupKeepsASingleGraphNode() throws Exception {
        // The recipient feeds the group node in link analysis: it must stay the conversation
        // title, otherwise each fragment would become a separate group in the graph
        EmbeddedSignalParser split = parse(true, 1);
        String expected = EXPECTED_GROUP_TITLE + " (id:GRP001FORENSICS)";
        assertTrue("Group recipient must not carry the fragment suffix",
                split.messageTos.contains(expected));
        assertFalse("No fragment-numbered group node may exist",
                split.messageTos.stream().anyMatch(t -> t.startsWith(EXPECTED_GROUP_TITLE + "_")));
    }

    public void testUnsplitChatKeepsItsPlainTitle() throws Exception {
        // A conversation that fits in one fragment must not get a _0 suffix
        EmbeddedSignalParser tracker = parse(true);
        assertTrue("Single-fragment chat keeps its title",
                tracker.titles.contains(EXPECTED_GROUP_TITLE));
        assertFalse("Single-fragment chat must not be numbered",
                tracker.titles.contains(EXPECTED_GROUP_TITLE + "_0"));
    }

    // ── Encrypted / unreadable databases ─────────────────────────────────────

    public void testUnreadableDatabaseIsFlaggedAsEncrypted() throws Exception {
        // signal.db is SQLCipher-encrypted on the device. With no key in the case it must
        // be flagged as encrypted, instead of looking like a case with no Signal data.
        SignalCryptoParser parser = new SignalCryptoParser();
        ContentHandler handler = new BodyContentHandler(-1);
        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, SignalCryptoParser.SIGNAL_DB_ENCRYPTED.toString());

        byte[] encrypted = new byte[8192];
        new java.util.Random(42).nextBytes(encrypted);
        // The device's signal.db: elsewhere, a file no key opens is taken for another app's
        signalContext.set(iped.parsers.util.ItemInfo.class, new iped.parsers.util.ItemInfo(0, "signal.db", null, null,
                "/data/data/org.thoughtcrime.securesms/databases/signal.db", false));

        try {
            parser.parse(TikaInputStream.get(encrypted), handler, metadata, signalContext);
            fail("An unreadable database must be reported as encrypted");
        } catch (org.apache.tika.exception.EncryptedDocumentException e) {
            // expected
        }
        assertTrue("No documents should be extracted from an unreadable database",
                signalTracker.contentTypes.isEmpty());
    }

    public void testZeroedFileIsNotFlaggedAsEncrypted() throws Exception {
        // A deleted signal.db overwritten with zeros carries nothing, encrypted or not
        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, SignalCryptoParser.SIGNAL_DB_ENCRYPTED.toString());
        new SignalCryptoParser().parse(TikaInputStream.get(new byte[8192]), new BodyContentHandler(-1),
                metadata, signalContext);
        assertTrue(signalTracker.contentTypes.isEmpty());
    }

    public void testUnsupportedDatabaseFallsBackToSqlite() throws Exception {
        // An older Signal database, or another database that happens to have Signal's
        // tables, lands here. It must still reach the generic SQLite parser,
        // which is what the examiner would have got before this parser existed.
        java.io.File db = java.io.File.createTempFile("not_signal", ".db");
        db.deleteOnExit();
        try (java.sql.Connection c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db.getAbsolutePath());
             java.sql.Statement st = c.createStatement()) {
            st.executeUpdate("CREATE TABLE notes (_id INTEGER PRIMARY KEY, text TEXT)");
            st.executeUpdate("INSERT INTO notes VALUES (1, 'a plain sqlite file')");
        }

        SignalParser parser = new SignalParser();
        ContentHandler handler = new BodyContentHandler(-1);
        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, SignalParser.SIGNAL_DB.toString());

        try (TikaInputStream is = TikaInputStream.get(new java.io.FileInputStream(db))) {
            parser.parse(is, handler, metadata, signalContext);
        }

        assertTrue("No Signal items may be produced from a non-Signal database",
                signalTracker.contentTypes.stream().noneMatch(t -> t.startsWith("application/x-signal")));
        assertTrue("The generic SQLite parser must have produced the table item",
                signalTracker.contentTypes.contains("application/x-database-table"));
    }

    // ── extractMessages flag ──────────────────────────────────────────────────

    public void testNoMessagesWhenExtractDisabled() throws Exception {
        EmbeddedSignalParser tracker = parse(false);
        long msgCount = tracker.contentTypes.stream().filter(SignalParserTest::isMessageOrCall).count();
        assertEquals("No message docs when extractMessages=false", 0L, msgCount);
        assertEquals("Still " + EXPECTED_CHAT_DOCS + " chat docs when extractMessages=false",
                EXPECTED_CHAT_DOCS, (int) tracker.contentTypes.stream()
                        .filter(t -> t.equals(SignalParser.SIGNAL_CHAT.toString()))
                        .count());
    }

    public void testVoiceNoteShowsItsTranscription() throws Exception {
        // The processing transcribes the audio before the chat is built: as in the other
        // chats, the text is shown under the voice note
        Metadata audioMeta = new Metadata();
        audioMeta.set(iped.properties.ExtraProperties.TRANSCRIPT_ATTR, "bom dia tudo bem");
        audioMeta.set(iped.properties.ExtraProperties.CONFIDENCE_ATTR, "0.87");
        iped.data.IItemReader audio = org.mockito.Mockito.mock(iped.data.IItemReader.class);
        org.mockito.Mockito.when(audio.getMetadata()).thenReturn(audioMeta);

        SignalAttachment voiceNote = new SignalAttachment();
        voiceNote.setContentType("audio/aac");
        voiceNote.setVoiceNote(true);
        voiceNote.setState(SignalAttachment.State.DECRYPTED);
        voiceNote.setItem(audio);
        SignalMessage m = new SignalMessage();
        m.setMessageType(SignalMessage.MessageType.INCOMING);
        m.getAttachments().add(voiceNote);
        SignalChat chat = new SignalChat();
        chat.setId(45L);
        chat.setContact(new SignalContact(45L, "+5511999990045", null, null, null, null, null));
        chat.setMessages(new java.util.ArrayList<>(java.util.List.of(m)));

        String html = new String(new ReportGenerator().generateChatHtml(chat),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue("The transcription must be shown", html.contains("<i>bom dia tudo bem</i>"));
        assertTrue("With its confidence", html.contains("[87%]"));
    }

    public void testVoiceNoteIsNamedWithTheAacExtension() {
        // Signal records voice notes as audio/aac, which Tika knows as audio/x-aac
        assertEquals(".aac", SignalAttachmentCryptoParser.extensionOf("audio/aac"));
        assertEquals(".pdf", SignalAttachmentCryptoParser.extensionOf("application/pdf"));
        assertEquals("", SignalAttachmentCryptoParser.extensionOf(null));
    }
}
