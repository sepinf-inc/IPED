/*
 * Copyright 2020-2020, João Vitor de Sá Hauck
 * 
 * This file is part of Indexador e Processador de Evidencias Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.parsers.telegram;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.codec.binary.Hex;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dpf.ap.gpinf.interfacetelegram.DecoderTelegramInterface;
import dpf.ap.gpinf.interfacetelegram.ForwardData;
import dpf.ap.gpinf.interfacetelegram.PhotoData;
import dpf.ap.gpinf.interfacetelegram.ReactionData;
import dpf.ap.gpinf.interfacetelegram.ReplyData;
import iped.data.IItemReader;
import iped.parsers.sqlite.SQLite3DBParser;
import iped.parsers.telegram.Message.MessageStatus;
import iped.parsers.util.LRUCache;
import iped.parsers.util.Messages;
import iped.properties.BasicProps;
import iped.search.IItemSearcher;

public class Extractor {

    private static final Logger logger = LoggerFactory.getLogger(Extractor.class);

    protected static final String DECODER_CLASS = "telegramdecoder.DecoderTelegram";

    private Connection conn;
    private IItemSearcher searcher;
    private  ResultSet msgsResultSet = null;

    private File databaseFile;

    private List<Chat> chatList = null;

    private final HashMap<Long, Contact> contacts = new HashMap<>();
    private final HashMap<String, byte[]> mediaKey = new HashMap<>();

    private DecoderTelegramInterface androidDecoder = null;

    private Contact userAccount = null;
    private Map<Long, PostBoxCoding.ReadState> readStatesIOS;
    private LRUCache<String, IItemReader> loadDocumentCache = new LRUCache<String, IItemReader>(1024);
    private final LRUCache<Long, byte[]> customEmojiCache = new LRUCache<>(1024);
    private boolean loadMessageFields = true;

    // max id of the outgoing messages read by the other side, per dialog
    private Map<Long, Long> outboxMax = null;
    private boolean hasMsgStatus = false;

    public Extractor() {
    }

    public Extractor(Connection conn) {
        this.conn = conn;
    }

    public Extractor(Connection conn, DecoderTelegramInterface d) {
        this.conn = conn;
        this.androidDecoder = d;
    }

    public Extractor(File databaseFile) throws SQLException {
        this.databaseFile = databaseFile;
        this.conn = getConnection();
    }

    /**
     * Whether the decoded fields of the messages are kept, see {@link DecodedFields}. They are only used in the
     * metadata of the message items, so they just waste memory when these items are not created.
     */
    public void setLoadMessageFields(boolean loadMessageFields) {
        this.loadMessageFields = loadMessageFields;
    }

    public void setSearcher(IItemSearcher s) {
        searcher = s;
    }

    /**
     * Returns the contact of an iOS peer id, with its user id filled from the
     * peer id, since iOS stores peer ids instead of user ids.
     */
    protected Contact getContactIOS(long peerId) {
        Contact c = getContact(peerId);
        c.setUserId(PostBoxCoding.peerIdToUserId(peerId));
        return c;
    }

    protected Contact getContact(long id) {
        if (contacts.get(id) != null) {
            return contacts.get(id);
        } else {
            Contact c = new Contact(id);
            contacts.put(id, c);
            return c;
        }

    }

    protected Contact extractUserAccountIOS() throws SQLException {
        if (conn != null) {
            try (PreparedStatement stmt = conn.prepareStatement(EXTRACT_USERACCOUNT_SQL_IOS)) {
                ResultSet rs = stmt.executeQuery();
                if (rs != null) {
                    PostBoxCoding p = new PostBoxCoding(rs.getBytes("value"));
                    long id = p.readAccountId();
                    if (id != 0) {
                        this.userAccount = getContactIOS(id);
                    }
                }
            }
        }
        return this.userAccount;
    }

    private boolean hasTables(String... tables) throws SQLException {
        for (String table : tables) {
            if (!SQLite3DBParser.containsTable(table, conn)) {
                logger.warn("Telegram table {} not found, skipping the extraction that depends on it", table);
                return false;
            }
        }
        return true;
    }

    private void addParticipants(Connection conn, ChatGroup cg) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(MEMBERS_CHATS_SQL)) {
            stmt.setLong(1, cg.getId());
            ResultSet rs = stmt.executeQuery();
            while (rs.next()) {
                cg.addMember(rs.getLong("uid"));
            }
        }
    }

    private void addAdmins(Connection conn, ChatGroup cg) throws SQLException {
        if (SQLite3DBParser.containsTable("channel_admins_v3", conn)) {
            try (PreparedStatement stmt = conn.prepareStatement(SELECT_CHANNEL_ADMINS)) {
                stmt.setLong(1, -cg.getId());
                ResultSet rs = stmt.executeQuery();
                while (rs.next()) {
                    cg.addAdmin(rs.getLong("uid"));
                }
            }
        }
    }

    private int getParticipantsCount(Connection conn, ChatGroup cg) throws SQLException {
        int count = 0;
        String table = "chat_settings_v2";
        String column = "participants_count";
        if (SQLite3DBParser.containsTable(table, conn) && SQLite3DBParser.checkIfColumnExists(conn, table, column)) {
            try (PreparedStatement stmt = conn.prepareStatement(SELECT_CHATS_SETTINGS)) {
                stmt.setLong(1, -cg.getId());
                ResultSet rs = stmt.executeQuery();
                if (rs.next()) {
                    count = rs.getInt("participants_count");
                }
            }
        }
        return count;
    }

    protected List<Chat> extractChatList() throws Exception {
        List<Chat> l = new ArrayList<>();
        logger.debug("Extracting chat list Android");
        if (!hasTables("chats", "dialogs", "users")) {
            chatList = l;
            return l;
        }
        boolean hasParticipants = SQLite3DBParser.containsTable("channel_users_v2", conn);
        try (PreparedStatement stmt = conn.prepareStatement(CHATS_SQL_V2)) {
            ResultSet rs = stmt.executeQuery();
            while (rs.next()) {
                long chatId = rs.getLong("chatId");
                byte[] dados;
                Chat cg = null;
                String chatName = null;
                if ((chatName = rs.getString("chatName")) != null) {
                    dados = rs.getBytes("chatData");
                    Contact cont = getContact(chatId);
                    if (cont.getName() == null) {
                        androidDecoder.setDecoderData(dados, DecoderTelegramInterface.USER);
                        androidDecoder.getUserData(cont);
                        cont.setDecodedFields(DecodedFields.select(androidDecoder.getAlltMetadata(), DecodedFields.USER_MAPPED));
                        cont.setPhotos(androidDecoder.getPhotoData());
                    }
                    loadAvatar(cont);
                    cg = new Chat(chatId, cont, cont.getFullname());

                } else if ((chatName = rs.getString("groupName")) != null) {
                    dados = rs.getBytes("groupData");

                    androidDecoder.setDecoderData(dados, DecoderTelegramInterface.CHAT);
                    Contact cont = getContact(chatId);
                    androidDecoder.getChatData(cont);

                    searchAvatar(cont, androidDecoder.getPhotoData());

                    Map<String, Object> m = androidDecoder.getAlltMetadata();
                    cont.setDecodedFields(DecodedFields.select(m, DecodedFields.CHAT_MAPPED));

                    String chatNameToUse = StringUtils.firstNonBlank((String) m.get("title"), chatName);
                    ChatGroup group = new ChatGroup(chatId, cont, chatNameToUse);

                    if (Boolean.parseBoolean(String.valueOf(m.get("broadcast")))) {
                        group.setGroup(false);
                        group.setChannel(true);
                    }

                    group.setDeleted(rs.getString("date") == null);

                    cg = group;
                    if (hasParticipants) {
                        addParticipants(conn, group);
                    }
                    addAdmins(conn, group);

                    // "creator" and "admin_rights" refer to the account owner (current user)
                    if (Boolean.parseBoolean(String.valueOf(m.get("creator"))) || m.get("admin_rights") != null) {
                        group.setOwnerAdmin(true);
                    }
                    // only if the group data was decoded
                    if (m.get("left") != null && !Boolean.parseBoolean(String.valueOf(m.get("left"))) && !Boolean.parseBoolean(String.valueOf(m.get("kicked")))) {
                        group.setOwnerMember(true);
                    }

                    int participantsCount = getParticipantsCount(conn, group);
                    if (participantsCount <= 0 && m.get("participants_count") != null) {
                        // e.g. basic groups, which have the count only in the group data
                        try {
                            participantsCount = Integer.parseInt(m.get("participants_count").toString());
                        } catch (NumberFormatException e) {
                            // ignore
                        }
                    }
                    group.setParticipantsCount(participantsCount);
                }
                if (cg != null) {
                    logger.debug("Telegram chat id ", cg.getId());
                    l.add(cg);
                }
            }
        }
        l.sort((c1, c2) -> {
            if (c1.getId() > c2.getId()) {
                return 1;
            } else if (c1.getId() < c2.getId()) {
                return -1;
            } else {
                return 0;
            }
        });

        chatList = l;
        return l;
    }

    protected int getChatById(long chatId) throws Exception {

        // binary search in the chatList, since it is sorted by id using the library
        // Collections.binarySearch, we need to create a dummy Chat object with the
        // chatId to search for
        if (chatList != null) {
            int index = Collections.binarySearch(chatList, new Chat(chatId, null, null), (c1, c2) -> {
                if (c1.getId() > c2.getId()) {
                    return 1;
                } else if (c1.getId() < c2.getId()) {
                    return -1;
                } else {
                    return 0;
                }
            });

            return index;

        }

        return -1;
    }

    protected ArrayList<Chat> extractChatListIOS() throws SQLException {
        ArrayList<Chat> l = new ArrayList<>();
        if (conn != null) {
            logger.debug("Extracting chat list iOS");
            try (PreparedStatement stmt = conn.prepareStatement(CHATS_SQL_IOS)) {
                ResultSet rs = stmt.executeQuery();
                while (rs.next()) {

                    PostBoxCoding key = new PostBoxCoding(rs.getBytes("chatid"));
                    long chatId = key.readChatId();

                    Contact c = getContactIOS(chatId);
                    Chat cg = null;

                    if (c.isGroupOrChannel()) {
                        cg = new ChatGroup(c.getId(), c, c.getName());
                        if (c.isChannel()) {
                            cg.setGroup(false);
                            cg.setChannel(true);
                        }
                    } else {
                        cg = new Chat(c.getId(), c, c.getFullname());
                    }

                    cg.setDeleted(rs.getBoolean("deleted"));

                    logger.debug("Telegram chat id ", cg.getId());
                    l.add(cg);
                }
            }
        }
        chatList = l;
        return l;
    }

    protected Chat extractMessages() throws Exception {
        boolean first = false;
        if (this.msgsResultSet == null) {
            String SQL;
            try {
                SQL = getAndroidExtractMessagesSQL();
            } catch (NoSuchTable e) {
                logger.warn("{}, skipping messages extraction", e.getMessage());
                return null;
            }
            this.msgsResultSet = conn.prepareStatement(SQL).executeQuery();
            loadOutboxMax();
            first = true;
        }

        ArrayList<MessageMultiMedia> msgs = new ArrayList<>();

        Chat chat = null;

        ChatGroup cg = null;
        
        if (first && !msgsResultSet.next()) {
            return null;
        }
        
        if (msgsResultSet.isAfterLast()) {
            return null;
        }
        

        Map<Long, Message> msgsById = new HashMap<>();

        do {
            byte[] data = msgsResultSet.getBytes("data");
            byte[] msgData = data;
            long mid = data == null ? msgsResultSet.getLong("mdmid") : msgsResultSet.getLong("mid");
            if (chat == null) {
                long chatId = msgsResultSet.getLong("uid");
                int index = getChatById(chatId);
                if (index >= 0) {
                    chat = chatList.get(index);
                }
                if (chat == null) {
                    logger.warn("Chat with id {} not found in chat list, creating a new one",
                            chatId);
                    Contact c = getContact(chatId);
                    chat = new Chat(chatId, c, c.getFullname());
                    chat.setDeleted(true);
                    // add to sorted chat list
                    chatList.add(-index - 1, chat);
                }
                if (chat.isGroupOrChannel()) {
                    cg = (ChatGroup) chat;
                }
            }
            if (chat.getId() != msgsResultSet.getLong("uid")) {
                // the current chat ended, we should break the loop and return the chat with the
                // messages extracted so far, since the query is ordered by chat id
                break;
            }
            Message message = new Message(mid, chat);
            if (data == null) {
                data = msgsResultSet.getBytes("mediaData");
                logger.debug("Message with mid {} has no data, trying to decode media data", mid);
                message.setDeleted(true);
                message.setRecoveryString(Messages.getString("TelegramReport.RecoveredMessage"));
            }
            // if has media data use it to decode the message
            if (msgsResultSet.getBytes("mediaData") != null) {
                data = msgsResultSet.getBytes("mediaData");
                logger.debug("Message with mid {} has media data", mid);
            }


            androidDecoder.setDecoderData(data, DecoderTelegramInterface.MESSAGE);
            androidDecoder.getMessageData(message);
            long fromid = androidDecoder.getRemetenteId();
            if (fromid != 0) {
                message.setFrom(getContact(fromid));
            }
            setFrom(message, chat);

            if (cg != null && message.getFrom().getId() != 0 && Math.abs(message.getFrom().getId()) != Math.abs(cg.getId())) {
                cg.addMember(message.getFrom().getId());
            }

            if (message.getMediaMime() != null) {
                if (message.getMediaMime().startsWith("image")) {
                    List<PhotoData> list = androidDecoder.getPhotoData();
                    loadImage(message, list);
                } else if (message.getMediaMime().startsWith("link")) {
                    loadLink(message, androidDecoder.getPhotoData());
                } else if (message.getMediaMime().length() > 0) {
                    loadDocument(message, androidDecoder.getDocumentNames(), androidDecoder.getDocumentSize());
                }

            }
            if (message.getType() != null) {
                String type = message.getType();
                String msg_decoded;

                if (type.contains(":")) {
                    String[] aux = type.split(":");
                    msg_decoded = MapTypeMSG.decodeMsg(aux[0]) + ":" + aux[1];
                } else {
                    msg_decoded = MapTypeMSG.decodeMsg(type);
                }
                message.setType(msg_decoded);
            }

            if (msgData != null) {
                if (msgData != data) {
                    // the copy in the media table is not updated when the message gets reactions
                    androidDecoder.setDecoderData(msgData, DecoderTelegramInterface.MESSAGE);
                }
                loadReactions(message);
                loadForward(message);
                loadReply(message);
                loadStatus(message, chat);
                msgsById.put(message.getId(), message);
            }
            if (data != null) {
                Map<String, Object> fields = androidDecoder.getAlltMetadata();
                if (loadMessageFields) {
                    message.setDecodedFields(DecodedFields.select(fields, DecodedFields.MESSAGE_MAPPED));
                }
                if (msgData != null) {
                    loadEdit(message, fields);
                }
            }

            if (msgs.size() > 0 && msgs.get(msgs.size() - 1).getId() == message.getId()) {
                logger.debug("Message with mid {} is part of a media group, adding to the last MessageMultiMedia", mid);
                MessageMultiMedia last = msgs.get(msgs.size() - 1);
                last.setMessage(message);

            } else {
                MessageMultiMedia mmm = new MessageMultiMedia(message.getId(), chat);
                mmm.setFrom(message.getFrom());
                mmm.setFromMe(message.isFromMe());
                mmm.setDeleted(message.isDeleted());
                mmm.setMessage(message);
                msgs.add(mmm);
            }



        } while (msgsResultSet.next());

        for (MessageMultiMedia mmm : msgs) {
            Message message = mmm.getMessage();
            if (message != null && message.getReplyToId() != 0) {
                message.setQuotedMessage(msgsById.get(message.getReplyToId()));
            }
        }

        Collections.sort(msgs, MSG_TIME_COMPARATOR);
        chat.setMessages(msgs);
        return chat;
    }

    private void loadReactions(Message message) {
        for (ReactionData r : androidDecoder.getReactions()) {
            Contact from = null;
            if (r.getPeerId() != 0) {
                from = getContact(r.getPeerId());
            } else if (r.isFromMe()) {
                from = userAccount;
            }
            Reaction reaction = new Reaction(r.getEmoji(), r.getCustomEmojiId(), r.isPaid(), r.getCount(), from, r.getDate());
            if (r.getCustomEmojiId() != 0) {
                reaction.setImage(getCustomEmojiImage(r.getCustomEmojiId()));
            }
            message.addReaction(reaction);
        }
    }

    /**
     * Custom emojis have no Unicode equivalent: looks for the image of its document in the app cache.
     */
    private byte[] getCustomEmojiImage(long documentId) {
        if (searcher == null) {
            return null;
        }
        if (customEmojiCache.containsKey(documentId)) {
            return customEmojiCache.get(documentId);
        }
        byte[] image = null;
        long length = -1;
        for (IItemReader item : getItemsFromQuery(getQuery(Long.toString(documentId), 0))) {
            if (item.getThumb() != null && item.getLength() != null && item.getLength() > length) {
                image = item.getThumb();
                length = item.getLength();
            }
        }
        customEmojiCache.put(documentId, image);
        return image;
    }

    private void loadForward(Message message) {
        ForwardData fwd = androidDecoder.getForward();
        if (fwd != null) {
            message.setForwarded(true);
            if (fwd.getFromId() != 0) {
                message.setForwardedFrom(getContact(fwd.getFromId()));
            }
            message.setForwardedFromName(StringUtils.firstNonBlank(fwd.getFromName(), fwd.getPostAuthor()));
            message.setForwardedDate(fwd.getDate());
        }
    }

    private void loadReply(Message message) {
        ReplyData reply = androidDecoder.getReply();
        if (reply != null) {
            message.setReply(true);
            message.setQuoteText(reply.getQuoteText());
            if (reply.getPeerId() == 0 || reply.getPeerId() == message.getChat().getId()) {
                // message ids of other chats can not be searched in this one
                message.setReplyToId(reply.getMessageId());
            }
        }
    }

    /**
     * Date of the last edit. The app also sets it when the message changes without being edited by the user
     * (e.g. when it gets reactions), with the edit_hide flag: these are not shown as edited by the app.
     */
    private void loadEdit(Message message, Map<String, Object> fields) {
        if (Boolean.parseBoolean(String.valueOf(fields.get("edit_hide")))) {
            return;
        }
        try {
            long editDate = Long.parseLong(String.valueOf(fields.get("edit_date")));
            if (editDate > 0) {
                message.setEditDate(new Date(editDate * 1000));
            }
        } catch (NumberFormatException e) {
            // no edit date
        }
    }

    private void loadOutboxMax() throws SQLException {
        outboxMax = new HashMap<>();
        if (SQLite3DBParser.containsTable("dialogs", conn) && SQLite3DBParser.checkIfColumnExists(conn, "dialogs", "outbox_max")) {
            try (PreparedStatement stmt = conn.prepareStatement("SELECT did, outbox_max FROM dialogs")) {
                ResultSet rs = stmt.executeQuery();
                while (rs.next()) {
                    outboxMax.put(rs.getLong("did"), rs.getLong("outbox_max"));
                }
            }
        }
    }

    /**
     * Status of outgoing messages. Telegram has no delivered status: the message is sent (one check) or read
     * (two checks).
     */
    private void loadStatus(Message message, Chat chat) throws SQLException {
        if (!hasMsgStatus || !message.isFromMe() || message.getType() != null || chat.isChannel()) {
            return;
        }
        int sendState = msgsResultSet.getInt("send_state");
        if (sendState == SEND_STATE_SENDING || sendState == SEND_STATE_ERROR) {
            message.setStatus(MessageStatus.UNSENT);
            return;
        }
        boolean read = (msgsResultSet.getInt("read_state") & READ_STATE_READ) != 0;
        if (!read && message.getId() > 0) {
            // ids assigned by the server are positive (e.g. negative in secret chats)
            Long max = outboxMax.get(chat.getId());
            read = max != null && message.getId() <= max;
        }
        message.setStatus(read ? MessageStatus.VIEWED : MessageStatus.SENT);
    }

    public void extractMediaIOS() throws SQLException {
        if (conn != null) {
            try (PreparedStatement stmt = conn.prepareStatement(EXTRACT_MEDIAS_SQL_IOS)) {
                ResultSet rs = stmt.executeQuery();
                if (rs != null) {
                    while (rs.next()) {
                        mediaKey.put(Hex.encodeHexString(rs.getBytes("key")), rs.getBytes("value"));
                    }
                }
            }
        }
    }

    protected void setFrom(Message message, Chat chat) {

        if (message.getFrom() == null) {
            if (userAccount != null && message.isFromMe()) {
                message.setFrom(userAccount);
            } else if (!message.isFromMe() && !chat.isGroupOrChannel()) {
                message.setFrom(getContact(chat.getId()));
            } else {
                // impossible to determine from
                message.setFrom(getContact(0));
            }
        } else {
            if (message.getFrom().getId() != 0) {
                // use the contact already saved in the contact database
                message.setFrom(getContact(message.getFrom().getId()));
            }
            if (userAccount == null && message.isFromMe() && message.getFrom().getId() != 0) {
                // set the userAccount based on the author info
                userAccount = message.getFrom();
            }

        }

    }

    protected ArrayList<MessageMultiMedia> extractMessagesIOS(Chat chat) throws SQLException {
        ArrayList<MessageMultiMedia> msgs = new ArrayList<MessageMultiMedia>();
        if (conn != null) {
            try (PreparedStatement stmt = conn.prepareStatement(EXTRACT_MESSAGES_SQL_IOS)) {
                byte[] bytesChatId = ByteBuffer.allocate(Long.BYTES).putLong(chat.getId()).array();
                byte[] bytesMin = Arrays.copyOf(bytesChatId, 20);
                byte[] bytesMax = Arrays.copyOf(bytesChatId, 20);
                Arrays.fill(bytesMax, 8, 20, (byte) 0xFF);
                stmt.setBytes(1, bytesMin);
                stmt.setBytes(2, bytesMax);
                ResultSet rs = stmt.executeQuery();
                if (rs != null) {
                    ChatGroup cg = null;
                    if (chat.isGroupOrChannel()) {
                        cg = (ChatGroup) chat;
                    }
                    PostBoxCoding.ReadState readState = getReadStatesIOS().get(chat.getId());
                    Map<Long, Message> msgsByRef = new HashMap<>();
                    Map<Message, Long> replies = new HashMap<>();
                    while (rs.next()) {
                        PostBoxCoding p = new PostBoxCoding();
                        p.setContacts(this::getContactIOS);
                        p.setAccount(userAccount);
    
                        Message message = new Message(0, chat);
    
                        p.readMessage(rs.getBytes("key"), rs.getBytes("value"), message, mediaKey);
    
                        setFrom(message, chat);

                        if (p.getMessageRef() != null) {
                            msgsByRef.put(p.getMessageRef(), message);
                        }
                        if (p.getReplyRef() != null && (p.getReplyPeerId() == 0 || p.getReplyPeerId() == chat.getId())) {
                            // messages of other chats can not be searched in this one
                            replies.put(message, p.getReplyRef());
                        }
                        loadStatusIOS(message, chat, p, readState);
                        for (Reaction reaction : message.getReactions()) {
                            if (reaction.getCustomEmojiId() != 0) {
                                reaction.setImage(getCustomEmojiImage(reaction.getCustomEmojiId()));
                            }
                        }

                        if (!chat.isGroupOrChannel()) {
                            if (message.isFromMe()) {
                                message.setToId(chat.getId());
                            } else if (this.userAccount != null) {
                                message.setToId(this.userAccount.getId());
                            }
                        }
    
                        if (cg != null && message.getFrom().getId() != 0 && Math.abs(message.getFrom().getId()) != Math.abs(cg.getId())) {
                            cg.addMember(message.getFrom().getId());
                        }
    
                        List<PhotoData> l = message.getNames();
                        if (l != null && !l.isEmpty()) {
                            if (l.size() > 1) {
                                Collections.sort(l, new Comparator<PhotoData>() {
                                    public int compare(PhotoData a, PhotoData b) {
                                        return Long.compare(b.getSize(), a.getSize());
                                    }
                                });
                            }
                            for (PhotoData f : l) {
                                List<String> name = new ArrayList<>(1);
                                name.add(f.getName());
                                if (loadDocument(message, name, f.getSize())) {
                                    break;
                                }
                            }
                            if (message.getMediaMime() == null && message.getType() == null) {
                                message.setMediaMime("attach");
                            }
                        }
    
                        message.setFrom(getContactIOS(message.getFrom().getId()));
                        MessageMultiMedia mmm = new MessageMultiMedia(message.getId(), chat);
                        mmm.setFrom(message.getFrom());
                        mmm.setFromMe(message.isFromMe());
                        mmm.setDeleted(message.isDeleted());
                        mmm.setMessage(message);
                        msgs.add(mmm);
                    }
                    for (Map.Entry<Message, Long> reply : replies.entrySet()) {
                        reply.getKey().setQuotedMessage(msgsByRef.get(reply.getValue()));
                    }
                }
            }
            Collections.sort(msgs, MSG_TIME_COMPARATOR);
        }
        return msgs;
    }

    /**
     * Status of outgoing messages. Telegram has no delivered status: the message is sent (one check) or read
     * (two checks).
     */
    private void loadStatusIOS(Message message, Chat chat, PostBoxCoding p, PostBoxCoding.ReadState readState) {
        if (!message.isFromMe() || message.getType() != null || chat.isChannel()) {
            return;
        }
        if (p.isUnsent()) {
            message.setStatus(MessageStatus.UNSENT);
            return;
        }
        Boolean read = p.isRead(readState);
        if (read != null) {
            message.setStatus(read ? MessageStatus.VIEWED : MessageStatus.SENT);
        }
    }

    /** Read state of each chat, by its id. */
    private Map<Long, PostBoxCoding.ReadState> getReadStatesIOS() throws SQLException {
        if (readStatesIOS == null) {
            readStatesIOS = new HashMap<>();
            if (SQLite3DBParser.containsTable("t14", conn)) {
                try (PreparedStatement stmt = conn.prepareStatement(EXTRACT_READ_STATES_SQL_IOS); ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        byte[] value = rs.getBytes("value");
                        if (value != null) {
                            PostBoxCoding.ReadState state = new PostBoxCoding(value).readReadState();
                            if (state != null) {
                                readStatesIOS.put(rs.getLong("key"), state);
                            }
                        }
                    }
                }
            }
        }
        return readStatesIOS;
    }

    private boolean loadDocument(Message message, List<String> names, long size) {
        boolean found = false;
        for (String name : names) {
            String query = getQuery(name, size);
            IItemReader item = null;
            if (loadDocumentCache.containsKey(query)) {
                item = loadDocumentCache.get(query);
            } else {
                if (size <= 0) {
                    List<IItemReader> items = getItemsFromQuery(query);
                    for (IItemReader a : items) {
                        if (a.getThumb() != null) {
                            if (item == null || a.getLength() > item.getLength()) {
                                item = a;
                            }
                        }
                    }
                } else {
                    item = getItemFromQuery(query);
                }
                loadDocumentCache.put(query, item);
            }
            if (item != null) {
                if (size != -1) {
                    if (message.getMediaMime() == null) {
                        message.setMediaMime(item.getMediaType().toString());
                    }
                    message.setMediaHash(item.getHash());
                    message.setMediaExtension(item.getType());
                    message.setMediaItem(item);
                    message.setMediaComment(query);
                }
                message.setThumb(item.getThumb());
                found = true;
                break;
            }
        }
        return found;
    }

    private void loadLink(Message message, List<PhotoData> list) {
        for (PhotoData p : list) {
            String query = getQuery(p.getName(), p.getSize());
            IItemReader r = getItemFromQuery(query);
            if (r != null) {
                message.setLinkImage(r.getThumb());
                message.setMediaHash(r.getHash());
                message.setMediaName(r.getName());
                message.setMediaExtension(r.getType());
                message.setMediaItem(r);
                message.setMediaComment(query);
            }
        }
    }

    private void loadImage(Message message, List<PhotoData> list) {
        for (PhotoData p : list) {
            String query = getQuery(p.getName(), p.getSize());
            IItemReader r = getItemFromQuery(query);
            if (r != null) {
                message.setThumb(r.getThumb());
                message.setMediaHash(r.getHash());
                message.setMediaName(r.getName());
                message.setMediaExtension(r.getType());
                message.setMediaItem(r);
                message.setMediaComment(query);
            }
        }
    }

    private String getQuery(String name, long size) {
        if (searcher != null) {
            name = searcher.escapeQuery(name.toLowerCase());
        }
        String query = BasicProps.NAME + ":\"" + name + "\" && " + BasicProps.LENGTH + ":";
        if (size > 0) {
            query += size;
        } else {
            query += "[100 TO *]";
        }
        return query;
    }

    private IItemReader getItemFromQuery(String query) {
        return iped.parsers.util.Util.getFirstItem(query, searcher);
    }

    private List<IItemReader> getItemsFromQuery(String query) {
        return iped.parsers.util.Util.getItems(query, searcher);
    }
    
    protected void extractContacts() throws Exception {

        if (conn != null && hasTables("users")) {
            Set<Long> usersWithChat = loadUsersWithChat();
            try (PreparedStatement stmt = conn.prepareStatement(EXTRACT_CONTACTS_SQL)) {
                ResultSet rs = stmt.executeQuery();
                if (rs == null)
                    return;
                //int nphones = 0;
                while (rs.next()) {
                    Contact c = Contact.getContactFromBytes(rs.getBytes("data"), androidDecoder);
                    /*
                     * d.setDecoderData(rs.getBytes("data"), DecoderTelegramInterface.USER); Contact
                     * c = new Contact(0); d.getUserData(c);
                     */

                    if (c != null && c.getId() > 0) {
                        Contact cont = getContact(c.getId());
                        if (cont.getName() == null) {
                            cont.setName(c.getName());
                            cont.setLastName(c.getLastName());
                            cont.setUsername(c.getUsername());
                            cont.setPhone(c.getPhone());
                        }
                        cont.setDecodedFields(c.getDecodedFields());
                        cont.setPhotos(c.getPhotos());

                        // searching the avatars of all the known users would be too slow
                        if (cont.getPhone() != null || usersWithChat.contains(cont.getId())) {
                            loadAvatar(cont);
                        }

                        if (Boolean.parseBoolean(String.valueOf(androidDecoder.getAlltMetadata().get("self")))) {
                            userAccount = c;
                        }
                    }
                }
            }
        }

    }

    protected void extractContactsIOS() throws SQLException {
        if (conn != null) {
            try (PreparedStatement stmt = conn.prepareStatement(EXTRACT_CONTACTS_SQL_IOS)) {
                ResultSet rs = stmt.executeQuery();
                if (rs == null)
                    return;

                while (rs.next()) {
                    long id = rs.getLong("key");
                    if (id != 0) {
                        Contact c = getContactIOS(id);
                        if (c.getName() == null) {
                            PostBoxCoding p = new PostBoxCoding(rs.getBytes("value"));
                            p.readContact(c);
                        }
                        if (c.getAvatar() == null && c.getPhotos() != null && !c.getPhotos().isEmpty()) {
                            try {
                                searchAvatar(c, c.getPhotos());
                            } catch (IOException e) {
                                e.printStackTrace();
                            }
                        }
                    }
                }
            }
        }
    }

    /** Ids of the users that have a one-to-one chat. */
    private Set<Long> loadUsersWithChat() throws SQLException {
        Set<Long> users = new HashSet<>();
        if (hasTables("dialogs")) {
            try (PreparedStatement stmt = conn.prepareStatement("SELECT did FROM dialogs WHERE did > 0"); ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    users.add(rs.getLong(1));
                }
            }
        }
        return users;
    }

    /** Searches the avatar of the user in the case, using the profile photos decoded from the user data. */
    private void loadAvatar(Contact contact) {
        if (contact.getAvatar() != null || contact.getPhotos() == null || contact.getPhotos().isEmpty()) {
            return;
        }
        try {
            searchAvatar(contact, contact.getPhotos());
        } catch (IOException e) {
            logger.warn("Error searching the avatar of the user " + contact.getId(), e);
        }
    }

    protected void searchAvatar(Contact contact, List<PhotoData> photos) throws IOException {
        if (photos == null || photos.isEmpty() || searcher == null) {
            return;
        }
        for (PhotoData photo : photos) {
            String name = photo.getName();
            if (name != null && !name.isBlank()) {
                String query = BasicProps.NAME + ":\"" + searcher.escapeQuery(name.toLowerCase()) + "\" && "
                        + BasicProps.LENGTH + ":[100 TO 10000000]";
                List<IItemReader> items = iped.parsers.util.Util.getItems(query, searcher);
                if (items != null) {
                    IItemReader best = null;
                    for (IItemReader item : items) {
                        if (item.getThumb() != null) {
                            if (best == null || item.getLength() > best.getLength()) {
                                best = item;
                            }
                        }
                    }
                    if (best != null) {
                        // the photos are sorted from the biggest to the smallest
                        contact.setAvatar(best.getThumb());
                        return;
                    }
                }
            }
        }
    }

    protected Connection getConnection() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + databaseFile.getAbsolutePath());
    }

    public List<Chat> getChatList() {
        return chatList;
    }

    public Map<Long, Contact> getContacts() {
        return contacts;
    }

    public Contact getUserAccount() {
        return userAccount;
    }

    private static final Comparator<MessageMultiMedia> MSG_TIME_COMPARATOR = new Comparator<MessageMultiMedia>() {
        public int compare(MessageMultiMedia o1, MessageMultiMedia o2) {
            boolean o1Empty = o1 == null || o1.getTimeStamp() == null;
            boolean o2Empty = o2 == null || o2.getTimeStamp() == null;
            if (o1Empty && o2Empty) {
                return 0;
            } else if (o1Empty && !o2Empty) {
                return -1;
            } else if (!o1Empty && o2Empty) {
                return 1;
            } else {
                return o1.getTimeStamp().compareTo(o2.getTimeStamp());
            }
        }
    };

    class NoSuchTable extends SQLException {
		private static final long serialVersionUID = 1L;

		public NoSuchTable(String table) {
            super("There is no table named '" + table + "'");
        }
    }

    private String findTableVersion(String table, int maxVersion) throws SQLException {
        for (int version = 0; version < maxVersion; version++) {
            String table_version = table + (version > 0 ? "_v" + version : "");
            if (SQLite3DBParser.containsTable(table_version, conn)) {
                return table_version;
            }
        }

        throw new NoSuchTable(table);

    }

    private String getAndroidExtractMessagesSQL() throws SQLException {
        String tmessage = findTableVersion("messages", 5);
        String tmedia = findTableVersion("media", 5);

        hasMsgStatus = SQLite3DBParser.checkIfColumnExists(conn, tmessage, "read_state")
                && SQLite3DBParser.checkIfColumnExists(conn, tmessage, "send_state");
        String status = hasMsgStatus ? ", m.read_state, m.send_state " : " ";

        return "SELECT * FROM (SELECT m.uid, m.mid, m.data, md.data as mediaData, md.mid as mdmid" + status + "FROM " + tmessage
                + " m  LEFT JOIN " + tmedia + " md ON (md.mid=m.mid AND m.uid=md.uid)" + "UNION ALL "
                + "SELECT md.uid,m.mid as mid, m.data as data, md.data as mediaData, md.mid as mdmid" + status + "FROM "
                + tmessage + " m " + "RIGHT JOIN " + tmedia + " md ON (md.mid=m.mid AND m.uid=md.uid) "
                + "WHERE m.mid IS NULL) ORDER BY uid,IFNULL(mid,mdmid)";
    }

    // values of messages.send_state and bit of messages.read_state
    private static final int SEND_STATE_SENDING = 1;
    private static final int SEND_STATE_ERROR = 2;
    private static final int READ_STATE_READ = 1;

    private static final String EXTRACT_USERACCOUNT_SQL_IOS = "SELECT t0.value FROM T0 where key=2";

    private static final String CHATS_SQL_V2 = "SELECT -c.uid as chatId,null as chatName,null as chatData, c.name as groupName, c.data as groupData ,d.date"
            + "            from chats c  LEFT join dialogs d on c.uid=-d.did "
            + "            UNION "
            + " SELECT d.did as chatId,u.name as chatName,u.data as chatData, null as groupName, null as groupData, d.date"
            + "           from dialogs d LEFT join users u on u.uid=d.did  WHERE d.did NOT IN (SELECT -uid FROM chats) "
            + "            order by date desc";

    private static final String MEMBERS_CHATS_SQL = "SELECT * from channel_users_v2 where did=? AND uid > 0";

    private static final String SELECT_CHATS_SETTINGS = "SELECT participants_count FROM chat_settings_v2 WHERE uid=?";

    private static final String SELECT_CHANNEL_ADMINS = "SELECT uid FROM channel_admins_v3 WHERE did=? AND uid > 0";

    private static final String CHATS_SQL_IOS = "select substr(key,16,8) as chatid, false as deleted from t9 "
            + "UNION SELECT  substr(t7.key,1,8) as chatid, true as deleted from t7  "
            + "where substr(t7.value,1,1)=x'00' and chatid not in (select substr(key,16,8) as chatid from t9) "
            + "group by chatid";

    private static final String EXTRACT_MEDIAS_SQL_IOS = "SELECT key,value from t6 ";

    private static final String EXTRACT_MESSAGES_SQL_IOS = "SELECT t7.key, t7.value FROM t7 where t7.key between ? and ? and "
            + "substr(t7.value,1,1)=x'00'";

    private static final String EXTRACT_CONTACTS_SQL = "SELECT * FROM users";
    private static final String EXTRACT_CONTACTS_SQL_IOS = "SELECT * FROM t2";

    // MessageHistoryReadStateTable
    private static final String EXTRACT_READ_STATES_SQL_IOS = "SELECT key, value FROM t14";
}
