package iped.parsers.signal;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import junit.framework.TestCase;

/**
 * Descriptions of Signal's conversation events, built from the protobuf details Signal
 * stores with them. Expected texts are taken from the same resources, so the tests do not
 * depend on the language of the machine.
 */
public class SignalEventsTest extends TestCase {

    private static final String SELF_ACI = "11111111-1111-1111-1111-111111111111";
    private static final String ALICE_ACI = "22222222-2222-2222-2222-222222222222";

    private SignalContact self;
    private SignalContact alice;
    private SignalEvents events;

    @Override
    protected void setUp() {
        self = new SignalContact(1, "+5511999990005", null, null, "Device Owner", null, null);
        self.setAci(SELF_ACI);
        alice = new SignalContact(2, "+5511999990001", null, null, "Alice Walker", null, null);
        alice.setAci(ALICE_ACI);
        Map<Long, SignalContact> recipients = new HashMap<>();
        recipients.put(1L, self);
        recipients.put(2L, alice);
        events = new SignalEvents(recipients, self);
    }

    // Minimal protobuf writer for the tests
    private static class Pb {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        private void varint(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }

        Pb num(int field, long value) {
            varint(field << 3);
            varint(value);
            return this;
        }

        Pb bytes(int field, byte[] value) {
            varint((field << 3) | 2);
            varint(value.length);
            out.write(value, 0, value.length);
            return this;
        }

        Pb str(int field, String value) {
            return bytes(field, value.getBytes(StandardCharsets.UTF_8));
        }

        Pb msg(int field, Pb value) {
            return bytes(field, value.build());
        }

        byte[] build() {
            return out.toByteArray();
        }
    }

    private static byte[] uuid(String uuid) {
        UUID u = UUID.fromString(uuid);
        return ByteBuffer.allocate(16).putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits()).array();
    }

    private String selfName() {
        return SignalEvents.text("DeviceOwnerNamed", "Device Owner");
    }

    public void testChatStartedWithLearnedPhoneNumber() {
        // Type 7 with ProfileChangeDetails.learnedProfileName: what the app shows as
        // "You started this chat with <number>"
        byte[] extras = new Pb().msg(3, new Pb().msg(3, new Pb().str(1, "+5511999990001"))).build();
        String description = events.describe(7, null, extras, 0, alice, alice, false);
        assertEquals(SignalEvents.text("Event.StartedChat", selfName(), "+5511999990001"), description);
    }

    public void testProfileNameChange() {
        byte[] extras = new Pb().msg(3, new Pb().msg(1, new Pb().str(1, "Alice\0Old").str(2, "Alice\0Walker")))
                .build();
        assertEquals(SignalEvents.text("Event.ProfileNameChanged", "Alice Walker", "Alice Old", "Alice Walker"),
                events.describe(7, null, extras, 0, alice, alice, false));
    }

    public void testGroupCreatedByTheDeviceOwner() {
        // MessageExtras.gv2UpdateDescription.groupChangeUpdate, as newer versions store it:
        // GROUP_V2_BIT | GROUP_UPDATE_BIT | BASE_SENT_TYPE
        long type = 0x80000 | 0x10000 | 23;
        Pb update = new Pb().msg(SignalEvents.U_CREATION, new Pb().bytes(1, uuid(SELF_ACI)));
        byte[] extras = new Pb().msg(1, new Pb().msg(2, new Pb().msg(1, update))).build();
        assertEquals(SignalEvents.text("Group.Created", selfName()),
                events.describe(type, null, extras, 0, self, null, true));
    }

    public void testSeveralGroupChangesBecomeOneLineEach() {
        long type = 0x80000 | 0x10000 | 20;
        Pb added = new Pb().msg(SignalEvents.U_MEMBER_ADDED,
                new Pb().bytes(1, uuid(ALICE_ACI)).bytes(2, uuid(SELF_ACI)));
        Pb name = new Pb().msg(SignalEvents.U_NAME, new Pb().bytes(1, uuid(ALICE_ACI)).str(2, "Team"));
        byte[] extras = new Pb().msg(1, new Pb().msg(2, new Pb().msg(1, added).msg(1, name))).build();
        assertEquals(SignalEvents.text("Group.Added", "Alice Walker", selfName()) + "\n"
                + SignalEvents.text("Group.Name", "Alice Walker", "Team"),
                events.describe(type, null, extras, 0, alice, null, true));
    }

    public void testLegacyGroupChangeInTheBody() {
        // Before message extras the DecryptedGroupV2Context was the body, base64 encoded:
        // here a title change by Alice on revision 3
        long type = 0x80000 | 0x10000 | 20;
        Pb change = new Pb().bytes(1, uuid(ALICE_ACI)).num(2, 3).msg(10, new Pb().str(1, "New title"));
        Pb context = new Pb().msg(2, change).msg(3, new Pb().num(6, 3));
        String body = Base64.getEncoder().encodeToString(context.build());
        assertEquals(SignalEvents.text("Group.Name", "Alice Walker", "New title"),
                events.describe(type, body, null, 0, alice, null, true));
    }

    public void testUnknownServiceIdIsKeptAsIs() {
        long type = 0x80000 | 0x10000 | 20;
        String stranger = "33333333-3333-3333-3333-333333333333";
        Pb left = new Pb().msg(SignalEvents.U_MEMBER_LEFT, new Pb().bytes(1, uuid(stranger)));
        byte[] extras = new Pb().msg(1, new Pb().msg(2, new Pb().msg(1, left))).build();
        assertEquals(SignalEvents.text("Group.Left", stranger), events.describe(type, null, extras, 0, null, null, true));
    }

    public void testDisappearingMessagesTimer() {
        // EXPIRATION_TIMER_UPDATE_BIT on an incoming row, with the new time in expires_in
        long type = 0x40000 | 20;
        String time = SignalEvents.text("Duration.Weeks", 1) + " " + SignalEvents.text("Duration.Days", 1);
        assertEquals(SignalEvents.text("Timer.Set", "Alice Walker", time),
                events.describe(type, null, null, 8 * 86400 * 1000L, alice, alice, false));
    }

    public void testOutgoingGroupCallFromItsDetails() {
        // GroupCallUpdateDetails: started by the owner, who joined, nobody in the call now
        String body = Base64.getEncoder()
                .encodeToString(new Pb().str(1, "era").str(2, SELF_ACI).num(3, 1700000000000L).num(6, 1).build());
        assertEquals(SignalEvents.text("Call.OutgoingVideo"),
                events.describeCall(SignalEvents.CALL_TYPE_GROUP, SignalEvents.CALL_DIRECTION_OUTGOING,
                        SignalEvents.CALL_EVENT_GENERIC_GROUP, body, true, false));
    }

    public void testRegularMessagesAreNotEvents() {
        assertFalse(SignalEvents.isEvent(23));
        assertFalse(SignalEvents.isEvent(20 | 0x800000 | 0x200000));
        assertTrue(SignalEvents.isEvent(7));
        // Message request accepted: a special type over an outgoing base type
        assertTrue(SignalEvents.isEvent(0x600000000L | 23));
    }

    public void testSharedContactIsDescribed() {
        List<String> contacts = SignalSharedContacts.describe("[{\"name\":{\"givenName\":\"Pizza\",\"familyName\":"
                + "\"Place\"},\"organization\":null,\"phoneNumbers\":[{\"number\":\"+5511999990009\",\"type\":"
                + "\"MOBILE\",\"label\":null}],\"emails\":[{\"email\":\"pizza@example.com\",\"type\":\"HOME\"}],"
                + "\"postalAddresses\":[]}]");
        assertEquals(List.of("Pizza Place, +5511999990009, pizza@example.com"), contacts);
    }

    public void testSharedContactReachesTheMessage() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            createSchema(connection);
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("INSERT INTO recipient (_id, e164) VALUES (7, '+5511900000007')");
                st.executeUpdate("INSERT INTO thread (_id, recipient_id, date) VALUES (1, 7, 1700000000000)");
                st.executeUpdate("INSERT INTO message (_id, thread_id, from_recipient_id, date_sent, date_received, "
                        + "body, type, shared_contacts) VALUES (1, 1, 7, 1700000000000, 1700000000000, NULL, 20, "
                        + "'[{\"name\":{\"givenName\":\"Pizza\"},\"phoneNumbers\":[{\"number\":\"+5511999990009\"}]}]')");
            }
            SignalMessage m = new SignalExtractor(connection, "test.db").extractChats().get(0).getMessages().get(0);
            assertEquals(List.of("Pizza, +5511999990009"), m.getSharedContacts());
            assertEquals("[Shared contact: Pizza, +5511999990009]", SignalParser.attachmentsLabel(m));
        }
    }

    public void testLocalRecipientWithoutMessagesIsNotAConversation() throws Exception {
        // Signal's release notes channel: a recipient with a name only, whose thread holds
        // nothing but stories
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            createSchema(connection);
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("INSERT INTO recipient (_id, profile_joined_name) VALUES (3, 'Signal')");
                st.executeUpdate("INSERT INTO recipient (_id, e164, profile_joined_name) VALUES (4, '+5511900000004', 'Bob')");
                st.executeUpdate("INSERT INTO thread (_id, recipient_id, date) VALUES (1, 3, 1700000000000)");
                st.executeUpdate("INSERT INTO thread (_id, recipient_id, date) VALUES (2, 4, 1700000000000)");
            }
            List<SignalChat> chats = new SignalExtractor(connection, "test.db").extractChats();
            assertEquals("Only the conversation with an account is kept", 1, chats.size());
            assertEquals(4, chats.get(0).getContact().getId());
        }
    }

    private static void createSchema(Connection connection) throws Exception {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("CREATE TABLE recipient (_id INTEGER PRIMARY KEY, e164 TEXT, profile_given_name TEXT, "
                    + "profile_family_name TEXT, profile_joined_name TEXT, system_joined_name TEXT, group_id TEXT)");
            st.executeUpdate("CREATE TABLE thread (_id INTEGER PRIMARY KEY, recipient_id INTEGER, date INTEGER)");
            st.executeUpdate("CREATE TABLE message (_id INTEGER PRIMARY KEY, thread_id INTEGER, "
                    + "from_recipient_id INTEGER, date_sent INTEGER, date_received INTEGER, body TEXT, type INTEGER, "
                    + "shared_contacts TEXT)");
        }
    }
}
