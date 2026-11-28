package iped.parsers.signal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SignalExtractor {

    private static final Logger LOGGER = LoggerFactory.getLogger(SignalExtractor.class);

    // Signal Android column names (RecipientTable.kt / MessageTable.kt).
    // to_recipient_id is unused; aci and username are read only when present, since
    // older schemas do not have them.
    private static final String SELECT_RECIPIENTS_COLUMNS =
            "SELECT _id, e164, profile_given_name, profile_family_name, " +
            "profile_joined_name, system_joined_name, group_id";

    private static final String COL_ACI = "aci";
    private static final String COL_PNI = "pni";
    private static final String COL_USERNAME = "username";

    private static final String SELECT_THREADS_COLUMNS = "SELECT _id, recipient_id, date";
    private static final String SELECT_THREADS_TAIL = " FROM thread ORDER BY date DESC";

    // Signal only lists threads with active = 1; a conversation removed by the user keeps
    // its row marked inactive, with the messages still in the database.
    private static final String COL_ACTIVE = "active";

    // Calls are read per conversation, but a call whose peer has no thread — a call link,
    // for one, which Signal keeps in the calls tab only — would then never be read.
    private static final String SELECT_CALL_PEERS = "SELECT DISTINCT peer FROM call";

    private static final String SELECT_MESSAGES_COLUMNS =
            "SELECT _id, thread_id, from_recipient_id, date_sent, date_received, body, type";

    private static final String SELECT_MESSAGES_TAIL =
            " FROM message WHERE thread_id = ? ORDER BY COALESCE(NULLIF(date_sent, 0), date_received) ASC";

    // Columns Signal added along the way. They all exist from 6.19 on, but are read only
    // when present so that a schema variant does not fail the whole query.
    private static final String COL_LATEST_REVISION = "latest_revision_id";
    private static final String COL_REMOTE_DELETED = "remote_deleted";
    private static final String COL_STORY_TYPE = "story_type";
    private static final String COL_PARENT_STORY = "parent_story_id";
    private static final String COL_SCHEDULED_DATE = "scheduled_date";
    // Since Signal 8.x deletions are recorded in deleted_by, which also names who deleted
    // the message; remote_deleted is no longer written, only kept for older rows.
    private static final String COL_DELETED_BY = "deleted_by";
    private static final String COL_VIEW_ONCE = "view_once";
    private static final String COL_QUOTE_ID = "quote_id";
    private static final String COL_QUOTE_AUTHOR = "quote_author";
    private static final String COL_QUOTE_BODY = "quote_body";
    private static final String COL_QUOTE_MISSING = "quote_missing";
    // Details of conversation events, a serialized MessageExtras (protobuf)
    private static final String COL_MESSAGE_EXTRAS = "message_extras";
    // Timer of a disappearing messages change
    private static final String COL_EXPIRES_IN = "expires_in";
    // Contact cards, as JSON
    private static final String COL_SHARED_CONTACTS = "shared_contacts";

    private static final String SELECT_REACTIONS =
            "SELECT message_id, author_id, emoji, date_sent FROM reaction ORDER BY message_id, date_sent, _id";

    // Attachments live in the attachment table since Signal 7.x (migration V215); before
    // that the same rows were in part, with mid, ct and _data for the renamed columns.
    // Every column is resolved per database, so a missing one reads as NULL.
    private static final String[][] ATTACHMENT_COLUMNS = {
            { "_id", "_id" },
            { "message_id", "mid" },
            { "content_type", "ct" },
            { "data_file", "_data" },
            { "data_size", "data_size" },
            { "data_random", "data_random" },
            { "data_hash_start", "data_hash_start" },
            { "data_hash_end", "data_hash_end" },
            { "file_name", "file_name" },
            { "caption", "caption" },
            { "voice_note", "voice_note" },
            { "quote", "quote" },
            { "sticker_id", "sticker_id" },
            { "display_order", "display_order" } };

    private static final String SELECT_GROUP_TITLE =
            "SELECT title FROM groups WHERE recipient_id = ?";

    private static final String SELECT_GROUP_MEMBERS =
            "SELECT gm.recipient_id FROM group_membership gm " +
            "INNER JOIN groups g ON g.group_id = gm.group_id WHERE g.recipient_id = ?";

    // The call table (since Signal 6.7) holds every call event with its direction and
    // outcome. Its message_id is nullable, so calls with no row in the message table
    // exist and would be missed if only messages were read.
    // The body of a group call's message row holds its GroupCallUpdateDetails
    private static final String SELECT_CALLS_COLUMNS =
            "SELECT c._id, c.message_id, c.peer, c.type, c.direction, c.event, c.timestamp, c.ringer, " +
            "m.body AS message_body";
    private static final String SELECT_CALLS_TAIL =
            " FROM call c LEFT JOIN message m ON m._id = c.message_id WHERE c.peer = ? ORDER BY c.timestamp ASC";
    private static final String COL_LOCAL_JOINED = "local_joined";
    private static final String COL_GROUP_CALL_ACTIVE = "group_call_active";

    // MessageTypes.BASE_TYPE_MASK in Signal-Android: the lower 5 bits of the type
    // column hold the base type, the remaining bits are flags.
    private static final long BASE_TYPE_MASK = 0x1F;

    private static final String VALIDATE_TABLES =
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' " +
            "AND name IN ('recipient','thread','message')";

    // Identifies the device owner: the recipient who appears most frequently as the
    // sender in outgoing messages. The base types are Signal's OUTGOING_MESSAGE_TYPES
    // (MessageTypes.java).
    private static final String SELECT_SELF_ID =
            "SELECT from_recipient_id FROM message " +
            "WHERE (type & 31) IN (2,11,21,22,23,24,25,26,28) AND from_recipient_id > 0 " +
            "GROUP BY from_recipient_id ORDER BY COUNT(*) DESC LIMIT 1";

    private final Connection connection;
    private final String itemPath;
    private List<String> optionalMessageColumns;
    private Map<Long, SignalContact> recipients;
    private Map<Long, List<SignalAttachment>> attachments;
    private Map<Long, List<SignalReaction>> reactions;
    private SignalContact selfContact;
    private boolean selfResolved;
    private SignalEvents events;

    public SignalExtractor(Connection connection, String itemPath) {
        this.connection = connection;
        this.itemPath = itemPath;
    }

    /**
     * Identifies the device owner by finding the recipient who most frequently
     * appears as sender in outgoing messages. Returns null when no outgoing
     * messages exist or the recipient cannot be resolved.
     */
    public SignalContact findSelfContact() {
        if (!selfResolved) {
            selfContact = querySelfContact();
            selfResolved = true;
        }
        return selfContact;
    }

    private SignalContact querySelfContact() {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(SELECT_SELF_ID)) {
            if (rs.next()) {
                // Taken from the same map as every other contact, so the owner is not
                // identified one way here and another way as the sender of their messages
                return recipients().get(rs.getLong("from_recipient_id"));
            }
        } catch (SQLException e) {
            LOGGER.warn("Could not identify device owner from {}: {}", itemPath, e.getMessage());
        }
        return null;
    }

    /**
     * True when the file can be read as SQLite at all. An encrypted database (Signal
     * encrypts it by default) fails here, and there is nothing any parser can do with it.
     */
    public boolean isReadableDatabase() {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM sqlite_master")) {
            return rs.next();
        } catch (SQLException e) {
            return false;
        }
    }

    public boolean isValidSignalDatabase() {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(VALIDATE_TABLES)) {
            if (!rs.next() || rs.getInt(1) != 3) {
                return false;
            }
        } catch (SQLException e) {
            return false;
        }
        // The message table alone is not enough: it already exists since Signal
        // 6.7 (sms and mms were merged into it), but from_recipient_id was only
        // added in 6.19. Without this check such databases would be accepted and
        // then yield empty chats, since every message query would fail.
        if (!hasColumn("message", "from_recipient_id")) {
            LOGGER.warn("Signal database at {} predates version 6.19 (message.from_recipient_id is missing), skipping it",
                    itemPath);
            return false;
        }
        // The recipient query selects these; missing any of them would fail it and leave
        // every thread without a contact, which reads as an empty case
        return hasColumns("recipient", "e164", "profile_given_name", "profile_family_name",
                    "profile_joined_name", "system_joined_name", "group_id")
                && hasColumns("thread", "recipient_id", "date")
                && hasColumns("message", "thread_id", "date_sent", "date_received", "body", "type");
    }

    private boolean hasTable(String table) {
        try (PreparedStatement st = connection
                .prepareStatement("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name = ?")) {
            st.setString(1, table);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        } catch (SQLException e) {
            return false;
        }
    }

    private static SignalMessage.MessageType callMessageType(int type, int direction, int event) {
        if (event == SignalEvents.CALL_EVENT_MISSED || event == SignalEvents.CALL_EVENT_MISSED_NOTIFICATION_PROFILE)
            return SignalMessage.MessageType.CALL_MISSED;
        if (type == SignalEvents.CALL_TYPE_GROUP || type == SignalEvents.CALL_TYPE_AD_HOC)
            return SignalMessage.MessageType.CALL_GROUP;
        return direction == SignalEvents.CALL_DIRECTION_OUTGOING ? SignalMessage.MessageType.CALL_OUTGOING
                : SignalMessage.MessageType.CALL_INCOMING;
    }

    /** All columns the queries need must be there, or the case would come out empty. */
    private boolean hasColumns(String table, String... columns) {
        for (String column : columns) {
            if (!hasColumn(table, column)) {
                LOGGER.warn("Signal database at {} has no {}.{} column, skipping it", itemPath, table, column);
                return false;
            }
        }
        return true;
    }

    private boolean hasColumn(String table, String column) {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return true;
                }
            }
        } catch (SQLException e) {
            LOGGER.warn("Could not read columns of table {} from {}: {}", table, itemPath, e.getMessage());
        }
        return false;
    }

    public List<SignalChat> extractChats() {
        return loadThreads(recipients());
    }

    /** Describes conversation events, from the point of view of the device owner. */
    private SignalEvents events() {
        if (events == null)
            events = new SignalEvents(recipients(), findSelfContact());
        return events;
    }

    /** The recipient table, loaded once per database. */
    private Map<Long, SignalContact> recipients() {
        if (recipients == null)
            recipients = loadRecipients();
        return recipients;
    }

    private Map<Long, SignalContact> loadRecipients() {
        Map<Long, SignalContact> map = new HashMap<>();
        List<String> optional = new ArrayList<>();
        for (String column : new String[] { COL_ACI, COL_PNI, COL_USERNAME }) {
            if (hasColumn("recipient", column))
                optional.add(column);
        }
        StringBuilder sql = new StringBuilder(SELECT_RECIPIENTS_COLUMNS);
        for (String column : optional)
            sql.append(", ").append(column);
        sql.append(" FROM recipient");

        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(sql.toString())) {
            while (rs.next()) {
                long id = rs.getLong("_id");
                SignalContact c = new SignalContact(
                        id,
                        rs.getString("e164"),
                        rs.getString("profile_given_name"),
                        rs.getString("profile_family_name"),
                        rs.getString("profile_joined_name"),
                        rs.getString("system_joined_name"),
                        rs.getString("group_id"));
                if (optional.contains(COL_ACI))
                    c.setAci(rs.getString(COL_ACI));
                if (optional.contains(COL_PNI))
                    c.setPni(rs.getString(COL_PNI));
                if (optional.contains(COL_USERNAME))
                    c.setUsername(rs.getString(COL_USERNAME));
                map.put(id, c);
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal recipients from {}: {}", itemPath, e.getMessage());
        }
        return map;
    }

    private List<SignalChat> loadThreads(Map<Long, SignalContact> recipients) {
        List<SignalChat> chats = new ArrayList<>();
        boolean callsAvailable = hasTable("call");
        boolean hasActive = hasColumn("thread", COL_ACTIVE);
        Set<Long> peersWithThread = new HashSet<>();
        String sql = SELECT_THREADS_COLUMNS + (hasActive ? ", " + COL_ACTIVE : "") + SELECT_THREADS_TAIL;

        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                long threadId = rs.getLong("_id");
                long recipientId = rs.getLong("recipient_id");
                peersWithThread.add(recipientId);
                SignalContact contact = recipients.get(recipientId);
                if (contact == null) {
                    LOGGER.warn("Signal thread {} in {} was skipped: its recipient {} is not in the database",
                            threadId, itemPath, recipientId);
                    continue;
                }

                SignalChat chat = new SignalChat();
                chat.setId(threadId);
                chat.setContact(contact);
                if (hasActive) {
                    int active = rs.getInt(COL_ACTIVE);
                    chat.setListed(rs.wasNull() || active != 0);
                }

                if (contact.isGroup()) {
                    chat.setGroupTitle(loadGroupTitle(recipientId));
                    loadGroupMembers(recipientId, recipients, chat);
                }

                // Calls are read first: only the message rows they actually replace are
                // skipped, so a call event that exists only in the message table (or one
                // whose query failed) is still extracted
                Set<Long> replacedMessageIds = new HashSet<>();
                List<SignalMessage> calls = callsAvailable
                        ? loadCalls(threadId, recipientId, recipients, replacedMessageIds)
                        : new ArrayList<>();

                List<SignalMessage> messages = loadMessages(threadId, contact, recipients, replacedMessageIds);
                messages.addAll(calls);
                // SQLite sorts rows with no usable date first; keep that order here so the
                // report does not depend on whether the database has a call table
                messages.sort(Comparator.comparing(SignalExtractor::effectiveDate,
                        Comparator.nullsFirst(Comparator.naturalOrder())));
                chat.setMessages(messages);

                // Groups are kept even when empty, since their membership is evidence on
                // its own; 1:1 threads only when they have messages or the contact is an
                // account: Signal's release notes channel, a local recipient, holds stories
                // only and would otherwise become an empty conversation
                if (!chat.getMessages().isEmpty() || contact.isGroup() || contact.hasAccountId()) {
                    chats.add(chat);
                }
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal threads from {}: {}", itemPath, e.getMessage());
        }

        if (callsAvailable)
            chats.addAll(loadThreadlessCalls(peersWithThread, recipients));

        return chats;
    }

    /**
     * Conversations holding only calls, for peers that have no thread of their own. Signal
     * keeps call link calls in the calls tab without creating a conversation for them.
     */
    private List<SignalChat> loadThreadlessCalls(Set<Long> peersWithThread,
            Map<Long, SignalContact> recipients) {
        List<SignalChat> chats = new ArrayList<>();
        List<Long> peers = new ArrayList<>();
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(SELECT_CALL_PEERS)) {
            while (rs.next()) {
                long peer = rs.getLong("peer");
                if (!peersWithThread.contains(peer))
                    peers.add(peer);
            }
        } catch (SQLException e) {
            LOGGER.warn("Error listing Signal call peers from {}: {}", itemPath, e.getMessage());
            return chats;
        }

        for (long peer : peers) {
            SignalContact contact = recipients.get(peer);
            if (contact == null) {
                LOGGER.warn("Signal calls with peer {} in {} were skipped: it is not in the recipient table",
                        peer, itemPath);
                continue;
            }
            List<SignalMessage> calls = loadCalls(0, peer, recipients, new HashSet<>());
            if (calls.isEmpty())
                continue;

            SignalChat chat = new SignalChat();
            chat.setId(-peer);
            chat.setContact(contact);
            if (contact.isGroup())
                chat.setGroupTitle(loadGroupTitle(peer));
            chat.setMessages(calls);
            chats.add(chat);
        }
        return chats;
    }

    private String loadGroupTitle(long recipientId) {
        try (PreparedStatement st = connection.prepareStatement(SELECT_GROUP_TITLE)) {
            st.setLong(1, recipientId);
            try (ResultSet rs = st.executeQuery()) {
                if (rs.next())
                    return rs.getString("title");
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal group title: {}", e.getMessage());
        }
        return null;
    }

    private void loadGroupMembers(long recipientId, Map<Long, SignalContact> recipients, SignalChat chat) {
        try (PreparedStatement st = connection.prepareStatement(SELECT_GROUP_MEMBERS)) {
            st.setLong(1, recipientId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    long memberId = rs.getLong("recipient_id");
                    SignalContact member = recipients.get(memberId);
                    if (member != null)
                        chat.getParticipants().add(member);
                }
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal group members: {}", e.getMessage());
        }
    }

    private static Date effectiveDate(SignalMessage m) {
        return m.getDateSent() != null ? m.getDateSent() : m.getDateReceived();
    }

    /**
     * Loads the call events of a conversation from the call table, which carries the
     * direction and the outcome of each call. Calls whose message row was deleted have
     * a null message_id and only show up here.
     */
    private List<SignalMessage> loadCalls(long threadId, long peerRecipientId,
            Map<Long, SignalContact> recipients, Set<Long> replacedMessageIds) {
        List<SignalMessage> calls = new ArrayList<>();
        boolean hasLocalJoined = hasColumn("call", COL_LOCAL_JOINED);
        boolean hasGroupCallActive = hasColumn("call", COL_GROUP_CALL_ACTIVE);
        String sql = SELECT_CALLS_COLUMNS + (hasLocalJoined ? ", c." + COL_LOCAL_JOINED : "")
                + (hasGroupCallActive ? ", c." + COL_GROUP_CALL_ACTIVE : "") + SELECT_CALLS_TAIL;
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setLong(1, peerRecipientId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    int type = rs.getInt("type");
                    int direction = rs.getInt("direction");
                    int event = rs.getInt("event");

                    long messageId = rs.getLong("message_id");
                    boolean hasMessageRow = !rs.wasNull();

                    SignalMessage m = new SignalMessage();
                    m.setMessageType(callMessageType(type, direction, event));
                    m.setCallDetail(events().describeCall(type, direction, event, rs.getString("message_body"),
                            // Without the column, whether the owner joined is unknown: the
                            // call is then not taken for a missed one
                            !hasLocalJoined || rs.getInt(COL_LOCAL_JOINED) != 0,
                            hasGroupCallActive && rs.getInt(COL_GROUP_CALL_ACTIVE) != 0));
                    m.setFromMe(direction == SignalEvents.CALL_DIRECTION_OUTGOING);
                    if (!m.isFromMe()) {
                        // On a group thread the peer is the group itself; the caller is the
                        // ringer, and is left unset when the column is absent or null
                        long ringer = rs.getLong("ringer");
                        boolean hasRinger = !rs.wasNull();
                        boolean groupCall = type == SignalEvents.CALL_TYPE_GROUP || type == SignalEvents.CALL_TYPE_AD_HOC;
                        // On a group thread the peer is the group, so the caller comes from
                        // the ringer column, which Signal only fills for ring events; with
                        // no ringer the caller was simply not recorded and stays unset
                        // With no ringer on a group call the caller was not recorded, so the
                        // sender is left unset rather than pointing at the group itself
                        if (!groupCall || hasRinger)
                            m.setSender(recipients.get(groupCall ? ringer : peerRecipientId));
                    }

                    long timestamp = rs.getLong("timestamp");
                    if (timestamp > 0) {
                        m.setDateSent(new Date(timestamp));
                        m.setDateReceived(new Date(timestamp));
                    }
                    calls.add(m);
                    // Only now, with the call row built: otherwise a failure halfway
                    // through would drop the message row too and lose the call entirely
                    if (hasMessageRow)
                        replacedMessageIds.add(messageId);
                }
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal calls from {}: {}", itemPath, e.getMessage());
        }
        return calls;
    }

    /** Every attachment row, in the order Signal shows them within each message. */
    public List<SignalAttachment> extractAttachments() {
        List<SignalAttachment> all = new ArrayList<>();
        for (List<SignalAttachment> list : attachments().values())
            all.addAll(list);
        return all;
    }

    /** Attachments by message id, loaded once per database. */
    private Map<Long, List<SignalAttachment>> attachments() {
        if (attachments == null)
            attachments = loadAttachments();
        return attachments;
    }

    private Map<Long, List<SignalAttachment>> loadAttachments() {
        // In message order, so that attachments are extracted in a stable order
        Map<Long, List<SignalAttachment>> map = new LinkedHashMap<>();
        String table = hasTable("attachment") ? "attachment" : hasTable("part") ? "part" : null;
        if (table == null)
            return map;

        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < ATTACHMENT_COLUMNS.length; i++) {
            String[] names = ATTACHMENT_COLUMNS[i];
            String column = hasColumn(table, names[0]) ? names[0] : hasColumn(table, names[1]) ? names[1] : null;
            if (i > 0)
                sql.append(", ");
            sql.append(column != null ? column : "NULL").append(" AS ").append(names[0]);
        }
        sql.append(" FROM ").append(table).append(" ORDER BY message_id, display_order, _id");

        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(sql.toString())) {
            while (rs.next()) {
                long messageId = rs.getLong("message_id");
                if (rs.wasNull())
                    continue;
                SignalAttachment a = new SignalAttachment();
                a.setId(rs.getLong("_id"));
                a.setMessageId(messageId);
                a.setContentType(rs.getString("content_type"));
                a.setDataFile(rs.getString("data_file"));
                a.setDataSize(rs.getLong("data_size"));
                a.setDataRandom(rs.getBytes("data_random"));
                a.setDataHashStart(rs.getString("data_hash_start"));
                a.setDataHashEnd(rs.getString("data_hash_end"));
                a.setFileName(rs.getString("file_name"));
                a.setCaption(rs.getString("caption"));
                a.setVoiceNote(rs.getInt("voice_note") != 0);
                a.setQuote(rs.getInt("quote") != 0);
                // -1 when the attachment is not a sticker
                long stickerId = rs.getLong("sticker_id");
                a.setSticker(!rs.wasNull() && stickerId >= 0);
                if (a.getStoredFileName() == null)
                    a.setState(SignalAttachment.State.NO_FILE);
                map.computeIfAbsent(messageId, k -> new ArrayList<>()).add(a);
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal attachments from {}: {}", itemPath, e.getMessage());
        }
        return map;
    }

    /** Reactions by message id, loaded once per database. */
    private Map<Long, List<SignalReaction>> reactions(Map<Long, SignalContact> recipients) {
        if (reactions != null)
            return reactions;
        reactions = new HashMap<>();
        if (!hasTable("reaction"))
            return reactions;
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(SELECT_REACTIONS)) {
            while (rs.next()) {
                SignalReaction r = new SignalReaction();
                r.setAuthor(recipients.get(rs.getLong("author_id")));
                r.setEmoji(rs.getString("emoji"));
                long dateSent = rs.getLong("date_sent");
                if (dateSent > 0)
                    r.setDateSent(new Date(dateSent));
                reactions.computeIfAbsent(rs.getLong("message_id"), k -> new ArrayList<>()).add(r);
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal reactions from {}: {}", itemPath, e.getMessage());
        }
        return reactions;
    }

    /** The optional columns this database actually has, resolved once. */
    private List<String> optionalMessageColumns() {
        if (optionalMessageColumns == null) {
            optionalMessageColumns = new ArrayList<>();
            for (String column : new String[] { COL_LATEST_REVISION, COL_REMOTE_DELETED,
                    COL_STORY_TYPE, COL_PARENT_STORY, COL_SCHEDULED_DATE, COL_DELETED_BY,
                    COL_VIEW_ONCE, COL_QUOTE_ID, COL_QUOTE_AUTHOR, COL_QUOTE_BODY, COL_QUOTE_MISSING,
                    COL_MESSAGE_EXTRAS, COL_EXPIRES_IN, COL_SHARED_CONTACTS }) {
                if (hasColumn("message", column))
                    optionalMessageColumns.add(column);
            }
        }
        return optionalMessageColumns;
    }

    private List<SignalMessage> loadMessages(long threadId, SignalContact threadContact,
            Map<Long, SignalContact> recipients, Set<Long> replacedMessageIds) {
        List<SignalMessage> messages = new ArrayList<>();
        List<String> optional = optionalMessageColumns();
        StringBuilder sql = new StringBuilder(SELECT_MESSAGES_COLUMNS);
        for (String column : optional)
            sql.append(", ").append(column);
        sql.append(SELECT_MESSAGES_TAIL);

        // A quote names the original by its date_sent and author, as Signal finds it
        Map<String, SignalMessage> byDateAndAuthor = new HashMap<>();
        try (PreparedStatement st = connection.prepareStatement(sql.toString())) {
            st.setLong(1, threadId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    long messageId = rs.getLong("_id");
                    // Already covered by the richer row from the call table
                    if (replacedMessageIds.contains(messageId))
                        continue;

                    // Stories are not conversation messages. For replies, ParentStoryId
                    // serializes a group reply as a positive id and a direct reply as a
                    // negative one, and Signal's own conversation query keeps
                    // parent_story_id <= 0: a direct reply to a story is a message in the
                    // conversation, a group reply belongs to the story view
                    if (optional.contains(COL_STORY_TYPE) && rs.getInt(COL_STORY_TYPE) != 0)
                        continue;
                    if (optional.contains(COL_PARENT_STORY) && rs.getLong(COL_PARENT_STORY) > 0)
                        continue;

                    SignalMessage m = new SignalMessage();
                    m.setId(messageId);
                    m.setSender(recipients.get(rs.getLong("from_recipient_id")));
                    m.getAttachments().addAll(attachments().getOrDefault(messageId, List.of()));
                    m.getReactions().addAll(reactions(recipients).getOrDefault(messageId, List.of()));

                    long dateSentMs = rs.getLong("date_sent");
                    if (dateSentMs > 0)
                        m.setDateSent(new Date(dateSentMs));

                    long dateReceivedMs = rs.getLong("date_received");
                    if (dateReceivedMs > 0)
                        m.setDateReceived(new Date(dateReceivedMs));

                    m.setBody(rs.getString("body"));

                    // Signal hides superseded revisions and deleted messages from the
                    // conversation; here they are kept and flagged, since the edit history
                    // and the deletion are themselves evidence
                    if (optional.contains(COL_LATEST_REVISION)) {
                        rs.getLong(COL_LATEST_REVISION);
                        m.setEarlierRevision(!rs.wasNull());
                    }
                    if (optional.contains(COL_REMOTE_DELETED))
                        m.setRemoteDeleted(rs.getInt(COL_REMOTE_DELETED) != 0);
                    if (optional.contains(COL_DELETED_BY)) {
                        // 0 and -1 are Signal's UNKNOWN recipient ids, and a schema variant
                        // may store 0 instead of NULL for "not deleted"
                        long deletedBy = rs.getLong(COL_DELETED_BY);
                        if (!rs.wasNull() && deletedBy > 0) {
                            m.setRemoteDeleted(true);
                            m.setDeletedBy(recipients.get(deletedBy));
                        }
                    }
                    if (optional.contains(COL_VIEW_ONCE))
                        m.setViewOnce(rs.getInt(COL_VIEW_ONCE) != 0);
                    if (optional.contains(COL_QUOTE_ID) && optional.contains(COL_QUOTE_AUTHOR)) {
                        m.setQuoteId(rs.getLong(COL_QUOTE_ID));
                        m.setQuoteAuthorId(rs.getLong(COL_QUOTE_AUTHOR));
                        m.setQuoteAuthor(recipients.get(m.getQuoteAuthorId()));
                        if (optional.contains(COL_QUOTE_BODY))
                            m.setQuoteBody(rs.getString(COL_QUOTE_BODY));
                        if (optional.contains(COL_QUOTE_MISSING))
                            m.setQuoteMissing(rs.getInt(COL_QUOTE_MISSING) != 0);
                    }
                    // Composed with "send later" and never sent: Signal keeps it out of the
                    // conversation, and its date is a future one
                    if (optional.contains(COL_SCHEDULED_DATE)) {
                        // -1 means "not scheduled", and NULL (read as 0) must not be taken
                        // for a schedule either: only a real date counts
                        long scheduledDate = rs.getLong(COL_SCHEDULED_DATE);
                        m.setScheduled(!rs.wasNull() && scheduledDate > 0);
                    }

                    long rawType = rs.getLong("type");
                    SignalMessage.MessageType msgType = classifyMessageType(rawType);
                    m.setMessageType(msgType);
                    // outgoing calls are initiated by self; missed/incoming are from the other party
                    m.setFromMe(msgType == SignalMessage.MessageType.OUTGOING
                            || msgType == SignalMessage.MessageType.CALL_OUTGOING);
                    if (msgType != SignalMessage.MessageType.OUTGOING && msgType != SignalMessage.MessageType.INCOMING) {
                        // Events and calls: the body holds serialized details, not text
                        String description = events().describe(rawType, m.getBody(),
                                optional.contains(COL_MESSAGE_EXTRAS) ? rs.getBytes(COL_MESSAGE_EXTRAS) : null,
                                optional.contains(COL_EXPIRES_IN) ? rs.getLong(COL_EXPIRES_IN) : 0,
                                m.getSender(), threadContact, threadContact != null && threadContact.isGroup());
                        if (msgType == SignalMessage.MessageType.SYSTEM)
                            m.setSystemDetail(description);
                        else
                            m.setCallDetail(description);
                    }
                    if (optional.contains(COL_SHARED_CONTACTS))
                        m.getSharedContacts().addAll(SignalSharedContacts.describe(rs.getString(COL_SHARED_CONTACTS)));

                    // Should revisions of an edited message share a date_sent, the latest
                    // revision is preferred
                    if (dateSentMs > 0) {
                        String key = dateSentMs + ":" + rs.getLong("from_recipient_id");
                        if (m.isEarlierRevision())
                            byDateAndAuthor.putIfAbsent(key, m);
                        else
                            byDateAndAuthor.put(key, m);
                    }
                    messages.add(m);
                }
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal messages for thread {}: {}", threadId, e.getMessage());
        }
        for (SignalMessage m : messages)
            if (m.isReply())
                m.setQuotedMessage(byDateAndAuthor.get(m.getQuoteId() + ":" + m.getQuoteAuthorId()));
        return messages;
    }

    // Signal message type classification based on the lower 5 bits.
    // Values taken from MessageTypes.java (BASE_TYPE_MASK area) in Signal-Android.
    private static SignalMessage.MessageType classifyMessageType(long rawType) {
        // Calls are compared with the whole type, as Signal's MessageTypes does
        if (rawType == 12)
            return SignalMessage.MessageType.CALL_GROUP;
        if (SignalEvents.isCall(rawType)) {
            if (rawType == 1 || rawType == 10)
                return SignalMessage.MessageType.CALL_INCOMING;
            if (rawType == 2 || rawType == 11)
                return SignalMessage.MessageType.CALL_OUTGOING;
            return SignalMessage.MessageType.CALL_MISSED;
        }
        // Event rows come with an ordinary base type and a flag: they are not messages
        if (SignalEvents.isEvent(rawType))
            return SignalMessage.MessageType.SYSTEM;

        switch ((int) (rawType & BASE_TYPE_MASK)) {
            case 20: // BASE_INBOX_TYPE
                return SignalMessage.MessageType.INCOMING;
            case 21: // BASE_OUTBOX_TYPE
            case 22: // BASE_SENDING_TYPE
            case 23: // BASE_SENT_TYPE
            case 24: // BASE_SENT_FAILED_TYPE
            case 25: // BASE_PENDING_SECURE_SMS_FALLBACK
            case 26: // BASE_PENDING_INSECURE_SMS_FALLBACK
            case 28: // BASE_SENDING_SKIPPED_TYPE
                return SignalMessage.MessageType.OUTGOING;
            default:
                // BASE_DRAFT_TYPE and any base type of a newer version
                return SignalMessage.MessageType.SYSTEM;
        }
    }
}
