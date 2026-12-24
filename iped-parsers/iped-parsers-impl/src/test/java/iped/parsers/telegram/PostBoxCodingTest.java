package iped.parsers.telegram;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;

import org.junit.Test;

import iped.parsers.telegram.Message.MessageStatus;

/**
 * Edit date, forward, reply, reactions and read state of iOS messages, using synthetic records in the format written by Telegram iOS (MessageHistoryTable.swift
 * and Coding.swift).
 */
public class PostBoxCodingTest {

    private static final int EDITED_HASH = -1840307943;
    private static final int SENT = 1700000000;
    private static final int EDITED = 1700000050;

    @Test
    public void testTypeHash() {
        // Values calculated with an independent implementation of the hash of Telegram iOS
        assertEquals(EDITED_HASH, PostBoxCoding.typeHash("EditedMessageAttribute"));
        assertEquals(-1951522668, PostBoxCoding.typeHash("TelegramMediaImage"));
    }

    @Test
    public void testEditedMessage() {
        Message m = read(attribute(EDITED_HASH, EDITED, 0));
        assertEquals(new Date(EDITED * 1000L), m.getEditDate());
        assertEquals(new Date(SENT * 1000L), m.getTimeStamp());
        assertEquals("text", m.getData());
    }

    @Test
    public void testEditedMessageAmongOtherAttributes() {
        Message m = read(attribute(12345, 1, 0), attribute(EDITED_HASH, EDITED, 0), new byte[] { 1, 2, 3 });
        assertEquals(new Date(EDITED * 1000L), m.getEditDate());
    }

    @Test
    public void testHiddenEdit() {
        // Changes not made by the user, like reactions
        assertNull(read(attribute(EDITED_HASH, EDITED, 1)).getEditDate());
    }

    @Test
    public void testNotEdited() {
        assertNull(read().getEditDate());
        // Another attribute with the same fields
        assertNull(read(attribute(12345, EDITED, 0)).getEditDate());
    }

    @Test
    public void testPeerIdToUserId() {
        // example from issue #3109
        assertEquals(5789427022L, PostBoxCoding.peerIdToUserId(35854198094L));
        // namespace 0, no high part: the user id is the peer id itself
        assertEquals(123456789L, PostBoxCoding.peerIdToUserId(123456789L));
        // namespace 1 (bits 32-34) must be discarded: 4418424085 = (1L << 32) + 123456789
        assertEquals(123456789L, PostBoxCoding.peerIdToUserId(4418424085L));
    }

    @Test
    public void testForward() {
        ByteArrayOutputStream fwd = new ByteArrayOutputStream();
        fwd.write(1 | 1 << 3); // forwarded, with author signature
        writeLong(fwd, 30); // author
        writeInt(fwd, SENT - 100); // date
        writeString(fwd, "signature");

        PostBoxCoding coding = new PostBoxCoding();
        Message m = read(coding, 5, 0, fwd.toByteArray());
        assertTrue(m.isForwarded());
        assertEquals(30, m.getForwardedFrom().getId());
        assertEquals("signature", m.getForwardedFromName());
        assertEquals(new Date((SENT - 100) * 1000L), m.getForwardedDate());
        // the fields after the forward info are still read
        assertEquals(20, m.getFrom().getId());
        assertEquals("text", m.getData());

        // hidden author: only the source chat is stored
        fwd = new ByteArrayOutputStream();
        fwd.write(1 | 1 << 1);
        writeLong(fwd, 0);
        writeInt(fwd, 0);
        writeLong(fwd, 40);
        m = read(coding, 5, 0, fwd.toByteArray());
        assertTrue(m.isForwarded());
        assertEquals(40, m.getForwardedFrom().getId());
        assertNull(m.getForwardedFromName());
        assertNull(m.getForwardedDate());

        assertFalse(read().isForwarded());
    }

    @Test
    public void testReply() {
        ByteArrayOutputStream fields = new ByteArrayOutputStream();
        writeLongField(fields, "i", 7L << 32); // cloud message 7
        writeLongField(fields, "p", 20);
        PostBoxCoding coding = new PostBoxCoding();
        Message m = read(coding, 8, 0, null, object("ReplyMessageAttribute", fields));
        assertTrue(m.isReply());
        assertNull(m.getQuoteText());
        assertEquals(20, coding.getReplyPeerId());
        assertEquals(Long.valueOf(8L << 32), coding.getMessageRef());

        // the replied message has the same reference
        read(coding, 7, 0, null);
        assertEquals(Long.valueOf(7L << 32), coding.getMessageRef());
        assertNull(coding.getReplyRef());
        assertFalse(read().isReply());
    }

    @Test
    public void testReplyRef() {
        ByteArrayOutputStream fields = new ByteArrayOutputStream();
        writeLongField(fields, "i", 7L << 32);
        writeLongField(fields, "p", 20);
        PostBoxCoding coding = new PostBoxCoding();
        read(coding, 8, 0, null, object("ReplyMessageAttribute", fields));
        assertEquals(Long.valueOf(7L << 32), coding.getReplyRef());
    }

    @Test
    public void testReplyWithQuote() {
        byte[] quote = "{\"t\":\"quoted part\",\"e\":[]}".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream fields = new ByteArrayOutputStream();
        writeLongField(fields, "i", 7L << 32);
        writeLongField(fields, "p", 20);
        writeBytesField(fields, "qu", quote);
        writeBoolField(fields, "iq", true);
        assertEquals("quoted part", read(new PostBoxCoding(), 8, 0, null, object("ReplyMessageAttribute", fields)).getQuoteText());

        // the text of the replied message is stored, but it is not a quote of a part of it
        fields = new ByteArrayOutputStream();
        writeLongField(fields, "i", 7L << 32);
        writeBytesField(fields, "qu", quote);
        writeBoolField(fields, "iq", false);
        assertNull(read(new PostBoxCoding(), 8, 0, null, object("ReplyMessageAttribute", fields)).getQuoteText());

        // reply to a message of another chat
        fields = new ByteArrayOutputStream();
        writeBytesField(fields, "qu", quote);
        PostBoxCoding coding = new PostBoxCoding();
        Message m = read(coding, 8, 0, null, object("QuotedReplyMessageAttribute", fields));
        assertTrue(m.isReply());
        assertEquals("quoted part", m.getQuoteText());
        assertNull(coding.getReplyRef());
    }

    @Test
    public void testReactions() {
        ByteArrayOutputStream like = new ByteArrayOutputStream();
        writeStringField(like, "v", "\uD83D\uDC4D");
        writeIntField(like, "c", 3);
        writeIntField(like, "cord", 0); // chosen by the user
        ByteArrayOutputStream custom = new ByteArrayOutputStream();
        writeLongField(custom, "cfid", 555);
        writeIntField(custom, "c", 1);
        ByteArrayOutputStream stars = new ByteArrayOutputStream();
        writeLongField(stars, "star", 0);
        writeIntField(stars, "c", 10);

        ByteArrayOutputStream recent = new ByteArrayOutputStream();
        writeStringField(recent, "v", "\uD83D\uDC4D");
        writeLongField(recent, "p", 30);
        writeIntField(recent, "ts", SENT + 10);
        ByteArrayOutputStream recentCustom = new ByteArrayOutputStream();
        writeLongField(recentCustom, "cfid", 555);
        writeLongField(recentCustom, "p", 40);

        ByteArrayOutputStream top = new ByteArrayOutputStream();
        writeLongField(top, "p", 50);
        writeIntField(top, "c", 4);

        ByteArrayOutputStream fields = new ByteArrayOutputStream();
        writeArrayField(fields, "r", "MessageReaction", like, custom, stars);
        writeArrayField(fields, "rp", "RecentPeer", recent, recentCustom);
        writeArrayField(fields, "tp", "TopPeer", top);

        PostBoxCoding coding = new PostBoxCoding();
        Contact account = new Contact(10);
        coding.setAccount(account);
        List<Reaction> reactions = read(coding, 8, 0, null, object("ReactionsMessageAttribute", fields)).getReactions();
        assertEquals(6, reactions.size());

        // recent authors
        assertReaction(reactions.get(0), "\uD83D\uDC4D", 0, false, 1, 30L);
        assertEquals(new Date((SENT + 10) * 1000L), reactions.get(0).getDate());
        assertReaction(reactions.get(1), null, 555, false, 1, 40L);
        assertNull(reactions.get(1).getDate());
        // author of a paid reaction
        assertReaction(reactions.get(2), null, 0, true, 4, 50L);
        // reaction of the user, which is not among the recent ones
        assertReaction(reactions.get(3), "\uD83D\uDC4D", 0, false, 1, 10L);
        assertSame(account, reactions.get(3).getFrom());
        // remaining counts, without author
        assertReaction(reactions.get(4), "\uD83D\uDC4D", 0, false, 1, null);
        assertReaction(reactions.get(5), null, 0, true, 6, null);

        assertTrue(read().getReactions().isEmpty());
    }

    private static void assertReaction(Reaction r, String emoji, long customEmojiId, boolean paid, int count, Long from) {
        assertEquals(emoji, r.getEmoji());
        assertEquals(customEmojiId, r.getCustomEmojiId());
        assertEquals(paid, r.isPaid());
        assertEquals(count, r.getCount());
        assertEquals(from, r.getFrom() == null ? null : Long.valueOf(r.getFrom().getId()));
    }

    @Test
    public void testUnsent() {
        PostBoxCoding coding = new PostBoxCoding();
        read(coding, 8, 0, null);
        assertFalse(coding.isUnsent());
        for (int flags : new int[] { 1, 2, 32 }) {
            read(coding, 8, flags, null);
            assertTrue(coding.isUnsent());
        }
        // incoming
        read(coding, 8, 4, null);
        assertFalse(coding.isUnsent());
    }

    @Test
    public void testReadState() {
        ByteArrayOutputStream value = new ByteArrayOutputStream();
        writeInt(value, 1);
        writeInt(value, 0); // cloud namespace
        value.write(0); // id based
        writeInt(value, 9); // max incoming read id
        writeInt(value, 7); // max outgoing read id
        writeInt(value, 9); // max known id
        writeInt(value, 0); // count
        writeInt(value, 0); // flags
        PostBoxCoding.ReadState state = new PostBoxCoding(value.toByteArray()).readReadState();

        PostBoxCoding coding = new PostBoxCoding();
        read(coding, 7, 0, null);
        assertEquals(Boolean.TRUE, coding.isRead(state));
        read(coding, 8, 0, null);
        assertEquals(Boolean.FALSE, coding.isRead(state));
        assertNull(coding.isRead(null));
        // local message: its id can not be compared with the cloud ids
        read(coding, 1, 7, SENT, 0, null);
        assertNull(coding.isRead(state));

        // truncated value
        assertNull(new PostBoxCoding(Arrays.copyOf(value.toByteArray(), 20)).readReadState());
    }

    @Test
    public void testReadStateByDate() {
        ByteArrayOutputStream value = new ByteArrayOutputStream();
        writeInt(value, 1);
        writeInt(value, 1); // local namespace
        value.write(1); // index based
        writeInt(value, SENT + 50); // max incoming read index
        writeLong(value, 20);
        writeInt(value, 2);
        writeInt(value, 3);
        writeInt(value, SENT); // max outgoing read index
        writeLong(value, 20);
        writeInt(value, 1);
        writeInt(value, 4);
        writeInt(value, 0); // count
        writeInt(value, 0); // flags
        PostBoxCoding.ReadState state = new PostBoxCoding(value.toByteArray()).readReadState();

        PostBoxCoding coding = new PostBoxCoding();
        read(coding, 1, 4, SENT, 0, null);
        assertEquals(Boolean.TRUE, coding.isRead(state));
        read(coding, 1, 5, SENT + 1, 0, null);
        assertEquals(Boolean.FALSE, coding.isRead(state));
    }

    @Test
    public void testExtractMessages() throws Exception {
        File dbFile = File.createTempFile("telegram-ios", ".db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath())) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE t7(key BLOB PRIMARY KEY, value BLOB)");
                st.execute("CREATE TABLE t14(key INTEGER PRIMARY KEY, value BLOB)");
            }
            // the peer read the outgoing messages up to id 2
            ByteArrayOutputStream state = new ByteArrayOutputStream();
            writeInt(state, 1);
            writeInt(state, 0);
            state.write(0);
            writeInt(state, 5);
            writeInt(state, 2);
            writeInt(state, 5);
            writeInt(state, 0);
            writeInt(state, 0);
            try (PreparedStatement st = conn.prepareStatement("INSERT INTO t14(key, value) VALUES(20, ?)")) {
                st.setBytes(1, state.toByteArray());
                st.executeUpdate();
            }

            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            writeLongField(reply, "i", 1L << 32);
            writeLongField(reply, "p", 20);
            ByteArrayOutputStream otherChatReply = new ByteArrayOutputStream();
            writeLongField(otherChatReply, "i", 1L << 32);
            writeLongField(otherChatReply, "p", 99);

            insertMessage(conn, 1, 4); // incoming
            insertMessage(conn, 2, 0, object("ReplyMessageAttribute", reply));
            insertMessage(conn, 3, 0);
            insertMessage(conn, 4, 1); // not sent
            insertMessage(conn, 5, 0, object("ReplyMessageAttribute", otherChatReply));

            Extractor e = new Extractor(conn);
            Chat chat = new Chat(20, e.getContact(20), "chat");
            List<MessageMultiMedia> msgs = e.extractMessagesIOS(chat);
            assertEquals(5, msgs.size());
            Message first = msgs.get(0).getMessage();
            Message second = msgs.get(1).getMessage();
            assertFalse(first.isFromMe());
            assertNull(first.getStatus());
            assertTrue(second.isReply());
            assertSame(first, second.getQuotedMessage());
            assertEquals(MessageStatus.VIEWED, second.getStatus());
            assertEquals(MessageStatus.SENT, msgs.get(2).getMessage().getStatus());
            assertEquals(MessageStatus.UNSENT, msgs.get(3).getMessage().getStatus());
            assertTrue(msgs.get(4).getMessage().isReply());
            assertNull(msgs.get(4).getMessage().getQuotedMessage());
        } finally {
            dbFile.delete();
        }
    }

    @Test
    public void testUserIdOfForwardAuthor() throws Exception {
        long peerId = 35854198094L;
        File dbFile = File.createTempFile("telegram-ios", ".db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath())) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE t7(key BLOB PRIMARY KEY, value BLOB)");
            }
            ByteArrayOutputStream fwd = new ByteArrayOutputStream();
            fwd.write(1);
            writeLong(fwd, peerId); // author, not in the contacts table
            writeInt(fwd, SENT - 100);
            try (PreparedStatement st = conn.prepareStatement("INSERT INTO t7(key, value) VALUES(?, ?)")) {
                st.setBytes(1, key(0, 1, SENT));
                st.setBytes(2, value(101, 4, fwd.toByteArray()));
                st.executeUpdate();
            }

            Extractor e = new Extractor(conn);
            Chat chat = new Chat(20, e.getContactIOS(20), "chat");
            Contact author = e.extractMessagesIOS(chat).get(0).getMessage().getForwardedFrom();
            assertEquals(peerId, author.getId());
            assertEquals(5789427022L, author.getUserId());
        } finally {
            dbFile.delete();
        }
    }

    @Test
    public void testChatShownId() {
        // iOS: the id of the chat is the peer id and the shown id is the user id
        Contact contact = new Contact(35854198094L);
        contact.setUserId(5789427022L);
        assertEquals(5789427022L, new Chat(contact.getId(), contact, "chat").getShownId());
        // Android: the user id is not set
        assertEquals(30, new Chat(30, new Contact(30), "chat").getShownId());
        assertEquals(30, new Chat(30, null, "chat").getShownId());
        // Android group: the ids of the chat and of its contact have different signs
        assertEquals(30, new Chat(30, new Contact(-30), "chat").getShownId());
    }

    private static void insertMessage(Connection conn, int id, int flags, byte[]... attributes) throws Exception {
        try (PreparedStatement st = conn.prepareStatement("INSERT INTO t7(key, value) VALUES(?, ?)")) {
            st.setBytes(1, key(0, id, SENT + id));
            st.setBytes(2, value(100 + id, flags, null, attributes));
            st.executeUpdate();
        }
    }

    private static Message read(byte[]... attributes) {
        return read(new PostBoxCoding(), 1, 0, null, attributes);
    }

    private static Message read(PostBoxCoding coding, int id, int flags, byte[] forwardInfo, byte[]... attributes) {
        return read(coding, 0, id, SENT, flags, forwardInfo, attributes);
    }

    private static Message read(PostBoxCoding coding, int namespace, int id, int timestamp, int flags, byte[] forwardInfo,
            byte[]... attributes) {
        Message m = new Message(0, null);
        coding.readMessage(key(namespace, id, timestamp), value(id, flags, forwardInfo, attributes), m, new HashMap<>());
        return m;
    }

    private static byte[] key(int namespace, int id, int timestamp) {
        return ByteBuffer.allocate(20).putLong(20).putInt(namespace).putInt(timestamp).putInt(id).array();
    }

    private static byte[] value(int stableId, int flags, byte[] forwardInfo, byte[]... attributes) {
        ByteArrayOutputStream value = new ByteArrayOutputStream();
        value.write(0);
        writeInt(value, stableId);
        writeInt(value, 1); // stable version
        value.write(0); // data flags
        writeInt(value, flags);
        writeInt(value, 0); // tags
        if (forwardInfo != null) {
            value.writeBytes(forwardInfo);
        } else {
            value.write(0); // forward info flags
        }
        value.write(1); // has author
        writeLong(value, 20);
        byte[] text = "text".getBytes(StandardCharsets.UTF_8);
        writeInt(value, text.length);
        value.writeBytes(text);
        writeInt(value, attributes.length);
        for (byte[] attribute : attributes) {
            writeInt(value, attribute.length);
            value.writeBytes(attribute);
        }
        writeInt(value, 0); // embedded media
        writeInt(value, 0); // referenced media
        return value.toByteArray();
    }

    private static byte[] attribute(int typeHash, int date, int hidden) {
        ByteArrayOutputStream fields = new ByteArrayOutputStream();
        writeIntField(fields, "d", date);
        writeIntField(fields, "h", hidden);
        return object(typeHash, fields);
    }

    private static byte[] object(String type, ByteArrayOutputStream fields) {
        return object(PostBoxCoding.typeHash(type), fields);
    }

    private static byte[] object(int typeHash, ByteArrayOutputStream fields) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1);
        out.write('_');
        out.write(5); // object
        writeInt(out, typeHash);
        writeInt(out, fields.size());
        out.writeBytes(fields.toByteArray());
        return out.toByteArray();
    }

    private static void writeKey(ByteArrayOutputStream out, String key, int type) {
        out.write(key.length());
        out.writeBytes(key.getBytes(StandardCharsets.UTF_8));
        out.write(type);
    }

    private static void writeIntField(ByteArrayOutputStream out, String key, int value) {
        writeKey(out, key, 0);
        writeInt(out, value);
    }

    private static void writeLongField(ByteArrayOutputStream out, String key, long value) {
        writeKey(out, key, 1);
        writeLong(out, value);
    }

    private static void writeBoolField(ByteArrayOutputStream out, String key, boolean value) {
        writeKey(out, key, 2);
        out.write(value ? 1 : 0);
    }

    private static void writeStringField(ByteArrayOutputStream out, String key, String value) {
        writeKey(out, key, 4);
        writeString(out, value);
    }

    private static void writeBytesField(ByteArrayOutputStream out, String key, byte[] value) {
        writeKey(out, key, 10);
        writeInt(out, value.length);
        out.writeBytes(value);
    }

    private static void writeArrayField(ByteArrayOutputStream out, String key, String type, ByteArrayOutputStream... objects) {
        writeKey(out, key, 8);
        writeInt(out, objects.length);
        for (ByteArrayOutputStream object : objects) {
            writeInt(out, PostBoxCoding.typeHash(type));
            writeInt(out, object.size());
            out.writeBytes(object.toByteArray());
        }
    }

    private static void writeString(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array());
    }

    private static void writeLong(ByteArrayOutputStream out, long value) {
        out.writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array());
    }
}
