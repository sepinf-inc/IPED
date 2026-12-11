package iped.parsers.telegram;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import dpf.ap.gpinf.interfacetelegram.ContactInterface;
import dpf.ap.gpinf.interfacetelegram.DecoderTelegramInterface;
import dpf.ap.gpinf.interfacetelegram.ForwardData;
import dpf.ap.gpinf.interfacetelegram.MessageInterface;
import dpf.ap.gpinf.interfacetelegram.PhotoData;
import dpf.ap.gpinf.interfacetelegram.ReactionData;
import dpf.ap.gpinf.interfacetelegram.ReplyData;
import iped.parsers.telegram.Message.MessageStatus;
import iped.parsers.util.Messages;

/**
 * Reactions, forwards, replies, status and edit date of Android messages, using a synthetic database and a decoder of a
 * simple "key=value;key=value" blob format, so it does not depend on the TL serialization.
 */
public class TelegramMessageExtrasTest {

    private static final long OWNER = 10;
    private static final long FRIEND = 20;
    private static final long STRANGER = 30;
    private static final long CUSTOM_EMOJI = 5000000000000000001L;

    private File dbFile;
    private Connection conn;

    @Before
    public void setUp() throws Exception {
        dbFile = File.createTempFile("telegram-extras", ".db");
        conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE users(uid INTEGER PRIMARY KEY, name TEXT, status INTEGER, data BLOB)");
            st.execute("CREATE TABLE chats(uid INTEGER PRIMARY KEY, name TEXT, data BLOB)");
            st.execute("CREATE TABLE dialogs(did INTEGER PRIMARY KEY, date INTEGER, outbox_max INTEGER)");
            st.execute("CREATE TABLE messages_v2(mid INTEGER, uid INTEGER, read_state INTEGER, send_state INTEGER, data BLOB, PRIMARY KEY(mid, uid))");
            st.execute("CREATE TABLE media_v4(mid INTEGER, uid INTEGER, type INTEGER, data BLOB, PRIMARY KEY(mid, uid, type))");
        }
        insert("INSERT INTO users(uid, name, data) VALUES(?, 'owner', ?)", OWNER, "id=" + OWNER + ";name=Owner;self=true");
        insert("INSERT INTO users(uid, name, data) VALUES(?, 'friend', ?)", FRIEND, "id=" + FRIEND + ";name=Friend;photo=friend_1");
        // user with a photo, but without chat and phone
        insert("INSERT INTO users(uid, name, data) VALUES(?, 'stranger', ?)", STRANGER, "id=" + STRANGER + ";name=Stranger;photo=stranger_1");
        try (Statement st = conn.createStatement()) {
            // the peer read the outgoing messages up to id 3
            st.execute("INSERT INTO dialogs(did, date, outbox_max) VALUES(" + FRIEND + ", 1700000000, 3)");
        }

        // incoming, with reactions of both sides, a custom emoji and reactions without author: the app sets the
        // edit date when a message gets reactions, with the edit_hide flag
        message(1, 0, 0, "from=" + FRIEND + ";text=first;date=1700000001;edit_date=1700000100;edit_hide=true"
                + ";reactions=E👍:1:" + FRIEND + ":1700000100,E👍:1:" + OWNER + ":0,C" + CUSTOM_EMOJI + ":1:" + OWNER + ":0,P:5:0:0");
        // outgoing reply, read according to read_state and edited
        message(2, 1, 0, "out=true;from=" + OWNER + ";text=second;date=1700000002;reply=1;edit_date=1700000050;edit_hide=false");
        // outgoing forward of a hidden account, read according to the dialog
        message(3, 0, 0, "out=true;from=" + OWNER + ";text=third;date=1700000003;fwdName=Hidden;fwdDate=1600000000");
        // outgoing, not read, replying only a part of a message that is not in the database
        message(4, 0, 0, "out=true;from=" + OWNER + ";text=fourth;date=1700000004;reply=99;quote=part");
        // outgoing, not sent
        message(5, 0, 2, "out=true;from=" + OWNER + ";text=fifth;date=1700000005");
        // incoming forward of a known contact, with reactions only in the messages table
        message(6, 0, 0, "from=" + FRIEND + ";text=sixth;date=1700000006;fwdId=" + OWNER + ";reactions=E❤:1:" + OWNER + ":0");
        insert("INSERT INTO media_v4(mid, uid, type, data) VALUES(6, " + FRIEND + ", 0, ?)", null,
                "from=" + FRIEND + ";text=sixth;date=1700000006;fwdId=" + OWNER);
    }

    @After
    public void tearDown() throws Exception {
        conn.close();
        dbFile.delete();
    }

    private void insert(String sql, Long id, String data) throws Exception {
        try (PreparedStatement st = conn.prepareStatement(sql)) {
            int i = 1;
            if (id != null) {
                st.setLong(i++, id);
            }
            st.setBytes(i, data.getBytes(StandardCharsets.UTF_8));
            st.executeUpdate();
        }
    }

    private void message(long mid, int readState, int sendState, String data) throws Exception {
        insert("INSERT INTO messages_v2(mid, uid, read_state, send_state, data) VALUES(" + mid + ", " + FRIEND + ", " + readState + ", " + sendState + ", ?)", null, data);
    }

    private Chat extractChat() throws Exception {
        Extractor e = new Extractor(conn, new FakeDecoder());
        e.extractContacts();
        e.extractChatList();
        Chat chat = e.extractMessages();
        assertNotNull(chat);
        assertEquals(6, chat.getMessages().size());
        assertNull(e.extractMessages());
        return chat;
    }

    private static Message msg(Chat chat, int index) {
        return chat.getMessages().get(index).getMessage();
    }

    @Test
    public void testReactions() throws Exception {
        Chat chat = extractChat();

        List<Reaction> reactions = msg(chat, 0).getReactions();
        assertEquals(4, reactions.size());
        assertEquals("👍", reactions.get(0).getEmoji());
        assertEquals(FRIEND, reactions.get(0).getFrom().getId());
        assertEquals("Friend", reactions.get(0).getFrom().getName());
        assertEquals(new Date(1700000100000L), reactions.get(0).getDate());
        assertEquals(OWNER, reactions.get(1).getFrom().getId());
        assertNull(reactions.get(1).getDate());
        assertEquals(CUSTOM_EMOJI, reactions.get(2).getCustomEmojiId());
        assertNull(reactions.get(2).getEmoji());
        assertTrue(reactions.get(3).isPaid());
        assertEquals(5, reactions.get(3).getCount());
        assertNull(reactions.get(3).getFrom());

        assertTrue(msg(chat, 1).getReactions().isEmpty());

        // reactions are read from the messages table, not from the copy of the message in the media table
        assertEquals(1, msg(chat, 5).getReactions().size());
        assertEquals("❤", msg(chat, 5).getReactions().get(0).getEmoji());
    }

    @Test
    public void testForwardReplyAndStatus() throws Exception {
        Chat chat = extractChat();

        assertFalse(msg(chat, 0).isForwarded());
        assertFalse(msg(chat, 0).isReply());
        assertNull(msg(chat, 0).getStatus());

        assertTrue(msg(chat, 1).isReply());
        assertSame(msg(chat, 0), msg(chat, 1).getQuotedMessage());
        assertEquals(MessageStatus.VIEWED, msg(chat, 1).getStatus());

        assertTrue(msg(chat, 2).isForwarded());
        assertNull(msg(chat, 2).getForwardedFrom());
        assertEquals("Hidden", msg(chat, 2).getForwardedFromName());
        assertEquals(new Date(1600000000000L), msg(chat, 2).getForwardedDate());
        assertEquals(MessageStatus.VIEWED, msg(chat, 2).getStatus());

        assertTrue(msg(chat, 3).isReply());
        assertNull(msg(chat, 3).getQuotedMessage());
        assertEquals("part", msg(chat, 3).getQuoteText());
        assertEquals(MessageStatus.SENT, msg(chat, 3).getStatus());

        assertEquals(MessageStatus.UNSENT, msg(chat, 4).getStatus());

        assertTrue(msg(chat, 5).isForwarded());
        assertEquals(OWNER, msg(chat, 5).getForwardedFrom().getId());
        assertNull(msg(chat, 5).getStatus());
    }

    @Test
    public void testEdit() throws Exception {
        Chat chat = extractChat();

        // changed by the app, not edited by the user
        assertNull(msg(chat, 0).getEditDate());
        assertEquals(new Date(1700000050000L), msg(chat, 1).getEditDate());
        assertEquals(new Date(1700000050000L), chat.getMessages().get(1).getEditDate());
        // no edit date
        assertNull(msg(chat, 2).getEditDate());

        String html = new String(new ReportGenerator(null).generateNextChatHtml(chat), StandardCharsets.UTF_8);
        String edited = Messages.getString("WhatsAppReport.EditedOn");
        assertEquals(1, html.split(edited, -1).length - 1);
        int pos = html.indexOf(edited);
        assertTrue(pos > html.indexOf("id=\"2\"") && pos < html.indexOf("id=\"3\""));
    }

    @Test
    public void testDecodedFields() throws Exception {
        Extractor e = new Extractor(conn, new FakeDecoder());
        e.extractContacts();
        e.extractChatList();
        Chat chat = e.extractMessages();

        // fields without a standard property are kept, the mapped ones and the default values are not
        Map<String, String> fields = msg(chat, 1).getDecodedFields();
        assertEquals("1", fields.get("reply"));
        assertFalse(fields.containsKey("out"));
        assertFalse(fields.containsKey("date"));
        assertFalse(fields.containsKey("edit_date"));
        assertFalse(fields.containsKey("edit_hide"));
        assertEquals("true", msg(chat, 0).getDecodedFields().get("edit_hide"));

        // the copy of the messages table is the one used, as it is the updated one
        assertTrue(msg(chat, 5).getDecodedFields().containsKey("reactions"));

        assertEquals("true", e.getContact(OWNER).getDecodedFields().get("self"));
        assertFalse(e.getContact(OWNER).getDecodedFields().containsKey("id"));
        assertFalse(e.getContact(FRIEND).getDecodedFields().containsKey("self"));
    }

    @Test
    public void testDecodedFieldsNotLoaded() throws Exception {
        Extractor e = new Extractor(conn, new FakeDecoder());
        e.setLoadMessageFields(false);
        e.extractContacts();
        e.extractChatList();
        Chat chat = e.extractMessages();

        for (MessageMultiMedia m : chat.getMessages()) {
            assertTrue(m.getMessage().getDecodedFields().isEmpty());
        }
        // the edit date, read from the same fields, is still loaded
        assertEquals(new Date(1700000050000L), msg(chat, 1).getEditDate());
        // the fields of the users are used in the contact items, that are always created
        assertEquals("true", e.getContact(OWNER).getDecodedFields().get("self"));
    }

    @Test
    public void testAvatar() throws Exception {
        List<String> searched = new ArrayList<>();
        Extractor e = new Extractor(conn, new FakeDecoder()) {
            @Override
            protected void searchAvatar(Contact contact, List<PhotoData> photos) {
                searched.add(photos.get(0).getName());
                contact.setAvatar(new byte[] { 1 });
            }
        };
        e.extractContacts();

        // the avatar is loaded with the contacts, before the contact items are created
        assertNotNull(e.getContact(FRIEND).getAvatar());
        // no photo
        assertNull(e.getContact(OWNER).getAvatar());
        // not searched: the user has no chat and is not in the contact list
        assertNull(e.getContact(STRANGER).getAvatar());

        e.extractChatList();
        Chat chat = e.extractMessages();
        assertNotNull(chat.getC().getAvatar());
        assertEquals(Collections.singletonList("friend_1"), searched);
    }

    @Test
    public void testReport() throws Exception {
        Chat chat = extractChat();
        String html = new String(new ReportGenerator(null).generateNextChatHtml(chat), StandardCharsets.UTF_8);

        // reactions below the first message: one thumbs up for two reactions, custom emoji, stars and the total
        int reaction = html.indexOf("<div class=\"reaction from\">");
        assertTrue(reaction > html.indexOf("id=\"1\"") && reaction < html.indexOf("id=\"2\""));
        // emojis are replaced by images in the report
        String pill = html.substring(reaction, html.indexOf("</div>", reaction));
        assertTrue(pill.contains("8<span class=\"tt\">"));
        assertTrue(pill.contains(" " + CUSTOM_EMOJI + "] "));
        assertTrue(pill.contains(" 5</span>"));
        assertTrue(pill.contains("Friend"));
        assertTrue(pill.contains("Owner"));

        // reply to a message of this page and to a message that was not found
        assertTrue(html.contains("<div class=\"quoteBlock quoteTo\" onclick=\"goToAnchorId(1);\">"));
        assertTrue(html.contains("<span class=\"quoteMsg\">part</span>"));
        assertFalse(html.contains("goToAnchorId(99)"));

        // forwards
        assertEquals(2, html.split("<img class=\"fwd\">", -1).length - 1);
        assertTrue(html.contains(" Hidden ["));

        // status of the 4 outgoing messages
        assertEquals(2, html.split("<div class=\"viewed\">", -1).length - 1);
        assertEquals(1, html.split("<div class=\"sent\">", -1).length - 1);
        assertEquals(1, html.split("<div class=\"unsent\">", -1).length - 1);
    }

    private static class FakeDecoder implements DecoderTelegramInterface {

        private Map<String, String> fields = Collections.emptyMap();

        @Override
        public void setDecoderData(byte[] bytes, int type) {
            fields = new HashMap<>();
            if (bytes != null) {
                for (String field : new String(bytes, StandardCharsets.UTF_8).split(";")) {
                    String[] kv = field.split("=", 2);
                    fields.put(kv[0], kv[1]);
                }
            }
        }

        private long getLong(String key) {
            return fields.containsKey(key) ? Long.parseLong(fields.get(key)) : 0;
        }

        private static Date toDate(long seconds) {
            return seconds == 0 ? null : new Date(seconds * 1000);
        }

        @Override
        public void getUserData(ContactInterface ci) {
            ci.setId(getLong("id"));
            ci.setName(fields.get("name"));
        }

        @Override
        public void getChatData(ContactInterface ci) {
            getUserData(ci);
        }

        @Override
        public void getMessageData(MessageInterface mi) {
            mi.setFromMe(Boolean.parseBoolean(fields.get("out")));
            mi.setData(fields.get("text"));
            mi.setTimeStamp(toDate(getLong("date")));
        }

        @Override
        public long getRemetenteId() {
            return getLong("from");
        }

        @Override
        public List<String> getDocumentNames() {
            return Collections.emptyList();
        }

        @Override
        public List<PhotoData> getPhotoData() {
            String name = fields.get("photo");
            if (name == null) {
                return Collections.emptyList();
            }
            return Collections.singletonList(new PhotoData() {
                @Override
                public String getName() {
                    return name;
                }

                @Override
                public long getSize() {
                    return 0;
                }
            });
        }

        @Override
        public long getDocumentSize() {
            return -1;
        }

        @Override
        public Map<String, Object> getAlltMetadata() {
            return new HashMap<>(fields);
        }

        @Override
        public List<ReactionData> getReactions() {
            List<ReactionData> list = new ArrayList<>();
            if (fields.containsKey("reactions")) {
                // <E + emoji | C + custom emoji id | P>:count:peer:date
                for (String reaction : fields.get("reactions").split(",")) {
                    String[] r = reaction.split(":");
                    list.add(new ReactionData() {
                        @Override
                        public String getEmoji() {
                            return r[0].startsWith("E") ? r[0].substring(1) : null;
                        }

                        @Override
                        public long getCustomEmojiId() {
                            return r[0].startsWith("C") ? Long.parseLong(r[0].substring(1)) : 0;
                        }

                        @Override
                        public boolean isPaid() {
                            return r[0].equals("P");
                        }

                        @Override
                        public int getCount() {
                            return Integer.parseInt(r[1]);
                        }

                        @Override
                        public long getPeerId() {
                            return Long.parseLong(r[2]);
                        }

                        @Override
                        public Date getDate() {
                            return toDate(Long.parseLong(r[3]));
                        }

                        @Override
                        public boolean isFromMe() {
                            return false;
                        }
                    });
                }
            }
            return list;
        }

        @Override
        public ForwardData getForward() {
            if (!fields.containsKey("fwdId") && !fields.containsKey("fwdName")) {
                return null;
            }
            long fromId = getLong("fwdId");
            String fromName = fields.get("fwdName");
            Date date = toDate(getLong("fwdDate"));
            return new ForwardData() {
                @Override
                public long getFromId() {
                    return fromId;
                }

                @Override
                public String getFromName() {
                    return fromName;
                }

                @Override
                public String getPostAuthor() {
                    return null;
                }

                @Override
                public Date getDate() {
                    return date;
                }
            };
        }

        @Override
        public ReplyData getReply() {
            if (!fields.containsKey("reply")) {
                return null;
            }
            long messageId = getLong("reply");
            String quote = fields.get("quote");
            return new ReplyData() {
                @Override
                public long getMessageId() {
                    return messageId;
                }

                @Override
                public long getPeerId() {
                    return 0;
                }

                @Override
                public String getQuoteText() {
                    return quote;
                }

                @Override
                public long getStoryId() {
                    return 0;
                }
            };
        }
    }
}
