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
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads Signal for Android's signal.db.
 *
 * Supported from Signal 6.10 (database version 172, when the group_membership table was
 * created) on. Column names that changed since then are resolved per database, as the
 * migrations of Signal-Android renamed them:
 * <ul>
 * <li>the message table was named mms until V174_ReactionForeignKeyMigration;</li>
 * <li>message.recipient_id was the sender of incoming messages and the recipient of
 * outgoing ones until V185_MessageRecipientsAndEditMessageMigration (Signal 6.19)
 * introduced from_recipient_id and to_recipient_id;</li>
 * <li>recipient.uuid became aci in V200_ResetPniColumn, and phone, group_type,
 * signal_profile_name and system_display_name became e164, type, profile_given_name and
 * system_joined_name in V201_RecipientTableValidations (Signal 6.28);</li>
 * <li>the receipt counts became has_delivery_receipt, has_read_receipt and viewed in
 * V211_ReceiptColumnRenames;</li>
 * <li>attachments were in part (mid, ct, _data) until V215, and their data_hash was split
 * into data_hash_start and data_hash_end in V222_DataHashRefactor.</li>
 * </ul>
 */
public class SignalExtractor {

    private static final Logger LOGGER = LoggerFactory.getLogger(SignalExtractor.class);

    // DistributionId.MY_STORY: the name Signal stores for the "My Story" list
    private static final String MY_STORY_ID = "00000000-0000-0000-0000-000000000000";

    // Attachments: the column of each version for each value read
    private static final String[][] ATTACHMENT_COLUMNS = {
            { "_id", "_id" },
            { "message_id", "mid" },
            { "content_type", "ct" },
            { "data_file", "_data" },
            { "data_size", "data_size" },
            { "data_random", "data_random" },
            { "data_hash_start", "data_hash" },
            { "data_hash_end", "data_hash_end" },
            { "file_name", "file_name" },
            { "caption", "caption" },
            { "voice_note", "voice_note" },
            { "quote", "quote" },
            { "sticker_id", "sticker_id" },
            { "display_order", "display_order" },
            { "thumbnail_file", "thumbnail_file" },
            { "thumbnail_random", "thumbnail_random" } };

    // MessageTypes.BASE_TYPE_MASK in Signal-Android: the lower 5 bits of the type
    // column hold the base type, the remaining bits are flags.
    private static final long BASE_TYPE_MASK = 0x1F;

    // Identifies the device owner when the key-value store is not available: the recipient
    // who appears most often as the sender of outgoing messages (OUTGOING_MESSAGE_TYPES in
    // MessageTypes.java). Only valid with from_recipient_id.
    private static final String OUTGOING_TYPES = "(2,11,21,22,23,24,25,26,28)";

    private final Connection connection;
    private final String itemPath;
    private String databaseTag;
    private final Map<String, Set<String>> columns = new HashMap<>();
    private String messageTable;
    private Map<Long, SignalContact> recipients;
    private Map<Long, List<SignalAttachment>> attachments;
    private Map<Long, List<SignalReaction>> reactions;
    private SignalAccount account;
    private SignalContact selfContact;
    private boolean selfResolved;
    private SignalEvents events;

    public SignalExtractor(Connection connection, String itemPath) {
        this.connection = connection;
        this.itemPath = itemPath;
    }

    /** Tag of the database, which qualifies the recipient ids of unidentified contacts. */
    public void setDatabaseTag(String databaseTag) {
        this.databaseTag = databaseTag;
    }

    /** The owner's account from the key-value store, which identifies the owner for sure. */
    public void setAccount(SignalAccount account) {
        this.account = account;
    }

    // ---------------------------------------------------------------- schema

    /** Lower case column names of a table; empty when the table does not exist. */
    private Set<String> columns(String table) {
        return columns.computeIfAbsent(table, t -> {
            Set<String> set = new HashSet<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery("PRAGMA table_info(" + t + ")")) {
                while (rs.next())
                    set.add(rs.getString("name").toLowerCase(Locale.ROOT));
            } catch (SQLException e) {
                LOGGER.warn("Could not read columns of table {} from {}: {}", t, itemPath, e.getMessage());
            }
            return set;
        });
    }

    private boolean hasTable(String table) {
        return !columns(table).isEmpty();
    }

    private boolean hasColumn(String table, String column) {
        return columns(table).contains(column.toLowerCase(Locale.ROOT));
    }

    /** The first of the names the table has, or null. */
    private String column(String table, String... names) {
        for (String name : names)
            if (hasColumn(table, name))
                return name;
        return null;
    }

    /** "column AS alias", with the column of this version, or "NULL AS alias". */
    private String select(String table, String alias, String... names) {
        String column = column(table, names);
        return (column != null ? column : "NULL") + " AS " + alias;
    }

    /** As select(), for a table queried under an alias. */
    private String selectQualified(String table, String tableAlias, String alias, String name) {
        return (hasColumn(table, name) ? tableAlias + "." + name : "NULL") + " AS " + alias;
    }

    /** The table of messages: mms until Signal 6.11. */
    private String messageTable() {
        if (messageTable == null)
            messageTable = hasTable("message") ? "message" : hasTable("mms") ? "mms" : "message";
        return messageTable;
    }

    /** Before 6.19, recipient_id is the sender of incoming messages and the recipient of outgoing ones. */
    private boolean legacySender() {
        return !hasColumn(messageTable(), "from_recipient_id") && hasColumn(messageTable(), "recipient_id");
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
        if (!hasTable("recipient") || !hasTable("thread") || !hasTable(messageTable()))
            return false;
        // Before Signal 6.10 messages were split in sms and mms, with other columns
        if (column(messageTable(), "from_recipient_id", "recipient_id") == null) {
            LOGGER.warn("Signal database at {} predates version 6.10 (no message sender column), skipping it", itemPath);
            return false;
        }
        // Every other value is read as NULL when its column is missing, but without these
        // no conversation could be put together
        return hasColumns("recipient", "_id", "group_id") && column("recipient", "e164", "phone") != null
                && hasColumns("thread", "_id", "recipient_id", "date")
                && hasColumns(messageTable(), "_id", "thread_id", "date_sent", "date_received", "body", "type");
    }

    /** All columns the queries need must be there, or the case would come out empty. */
    private boolean hasColumns(String table, String... names) {
        for (String name : names) {
            if (!hasColumn(table, name)) {
                LOGGER.warn("Signal database at {} has no {}.{} column, skipping it", itemPath, table, name);
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- owner

    /**
     * The device owner: the recipient of the account in the key-value store when it is
     * available, otherwise the recipient who most often sends the outgoing messages.
     * Returns null when neither identifies one.
     */
    public SignalContact findSelfContact() {
        if (!selfResolved) {
            selfContact = account != null ? contactOfAccount(account) : null;
            if (selfContact == null && !legacySender())
                selfContact = mostFrequentSender();
            selfResolved = true;
        }
        return selfContact;
    }

    private SignalContact contactOfAccount(SignalAccount account) {
        UUID aci = parseUuid(account.getAci());
        UUID pni = parseUuid(account.getPni());
        String e164 = account.getE164();
        SignalContact byPni = null, byE164 = null;
        for (SignalContact c : recipients().values()) {
            if (aci != null && aci.equals(parseUuid(c.getAci())))
                return c;
            if (pni != null && pni.equals(parseUuid(c.getPni())))
                byPni = c;
            if (e164 != null && e164.equals(c.getPhone()))
                byE164 = c;
        }
        return byPni != null ? byPni : byE164;
    }

    static UUID parseUuid(String s) {
        if (s == null || s.isBlank())
            return null;
        s = s.strip();
        int colon = s.indexOf(':');
        if (colon >= 0)
            s = s.substring(colon + 1);
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private SignalContact mostFrequentSender() {
        String sql = "SELECT from_recipient_id FROM " + messageTable() + " WHERE (type & 31) IN " + OUTGOING_TYPES
                + " AND from_recipient_id > 0 GROUP BY from_recipient_id ORDER BY COUNT(*) DESC LIMIT 1";
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            if (rs.next())
                // Taken from the same map as every other contact, so the owner is not
                // identified one way here and another way as the sender of their messages
                return recipients().get(rs.getLong(1));
        } catch (SQLException e) {
            LOGGER.warn("Could not identify device owner from {}: {}", itemPath, e.getMessage());
        }
        return null;
    }

    // ---------------------------------------------------------------- recipients

    /** Every recipient: people, groups, story lists and call links. */
    public Map<Long, SignalContact> getRecipients() {
        return recipients();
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
        String t = "recipient";
        String sql = "SELECT _id, group_id, " + String.join(", ",
                select(t, "r_e164", "e164", "phone"),
                select(t, "r_aci", "aci", "uuid"),
                select(t, "r_pni", "pni"),
                select(t, "r_username", "username"),
                select(t, "r_given", "profile_given_name", "signal_profile_name"),
                select(t, "r_family", "profile_family_name"),
                select(t, "r_joined", "profile_joined_name"),
                select(t, "r_system", "system_joined_name", "system_display_name"),
                select(t, "r_type", "type", "group_type"),
                select(t, "r_list", "distribution_list_id"),
                select(t, "r_blocked", "blocked"),
                select(t, "r_hidden", "hidden"),
                select(t, "r_about", "about"),
                select(t, "r_note", "note"),
                select(t, "r_registered", "registered")) + " FROM recipient";

        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                long id = rs.getLong("_id");
                SignalContact c = new SignalContact(id, rs.getString("r_e164"), rs.getString("r_given"),
                        rs.getString("r_family"), rs.getString("r_joined"), rs.getString("r_system"),
                        rs.getString("group_id"));
                c.setDatabase(databaseTag);
                c.setAci(rs.getString("r_aci"));
                c.setPni(rs.getString("r_pni"));
                c.setUsername(rs.getString("r_username"));
                c.setRecipientType(rs.getInt("r_type"));
                c.setBlocked(rs.getInt("r_blocked") != 0);
                c.setHidden(rs.getInt("r_hidden") != 0);
                c.setAbout(rs.getString("r_about"));
                c.setNote(rs.getString("r_note"));
                c.setRegistered(rs.getInt("r_registered"));
                long list = rs.getLong("r_list");
                if (!rs.wasNull() && list > 0)
                    c.setDistributionListName(distributionListName(list));
                map.put(id, c);
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal recipients from {}: {}", itemPath, e.getMessage());
        }
        return map;
    }

    private String distributionListName(long listId) {
        if (!hasTable("distribution_list"))
            return null;
        try (PreparedStatement st = connection.prepareStatement("SELECT name FROM distribution_list WHERE _id = ?")) {
            st.setLong(1, listId);
            try (ResultSet rs = st.executeQuery()) {
                if (rs.next()) {
                    String name = rs.getString(1);
                    return MY_STORY_ID.equals(name) ? SignalEvents.text("MyStory") : name;
                }
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal distribution list from {}: {}", itemPath, e.getMessage());
        }
        return null;
    }

    // ---------------------------------------------------------------- threads

    public List<SignalChat> extractChats() {
        return loadThreads(recipients());
    }

    private List<SignalChat> loadThreads(Map<Long, SignalContact> recipients) {
        List<SignalChat> chats = new ArrayList<>();
        boolean callsAvailable = hasTable("call");
        Set<Long> peersWithThread = new HashSet<>();
        String sql = "SELECT _id, recipient_id, date, " + select("thread", "t_active", "active")
                + " FROM thread ORDER BY date DESC";

        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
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
                // Signal only lists threads with active = 1; a conversation removed by the
                // user keeps its row marked inactive, with the messages still there
                int active = rs.getInt("t_active");
                chat.setListed(rs.wasNull() || active != 0);

                if (contact.isGroup())
                    loadGroup(recipientId, recipients, chat);

                // Calls are read first: only the message rows they actually replace are
                // skipped, so a call event that exists only in the message table (or one
                // whose query failed) is still extracted
                Set<Long> replacedMessageIds = new HashSet<>();
                List<SignalMessage> calls = callsAvailable
                        ? loadCalls(recipientId, recipients, replacedMessageIds)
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
                // account: a local recipient, as Signal's release notes channel, would
                // otherwise become an empty conversation
                if (!chat.getMessages().isEmpty() || contact.isGroup() || contact.hasAccountId())
                    chats.add(chat);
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
    private List<SignalChat> loadThreadlessCalls(Set<Long> peersWithThread, Map<Long, SignalContact> recipients) {
        List<SignalChat> chats = new ArrayList<>();
        List<Long> peers = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT DISTINCT peer FROM call WHERE peer IS NOT NULL")) {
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
            List<SignalMessage> calls = loadCalls(peer, recipients, new HashSet<>());
            if (calls.isEmpty())
                continue;

            SignalChat chat = new SignalChat();
            chat.setId(-peer);
            chat.setContact(contact);
            if (contact.isGroup())
                loadGroup(peer, recipients, chat);
            chat.setMessages(calls);
            chats.add(chat);
        }
        return chats;
    }

    // ---------------------------------------------------------------- groups

    /** Title, members and details of a group (GroupTable). */
    private void loadGroup(long recipientId, Map<Long, SignalContact> recipients, SignalChat chat) {
        String sql = "SELECT title, group_id, " + select("groups", "g_timestamp", "timestamp") + ", "
                + select("groups", "g_decrypted", "decrypted_group") + ", " + select("groups", "g_members", "members")
                + " FROM groups WHERE recipient_id = ?";
        String groupId = null;
        String legacyMembers = null;
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setLong(1, recipientId);
            try (ResultSet rs = st.executeQuery()) {
                if (rs.next()) {
                    chat.setGroupTitle(rs.getString("title"));
                    groupId = rs.getString("group_id");
                    long timestamp = rs.getLong("g_timestamp");
                    if (timestamp > 0)
                        chat.setGroupCreatedOnDevice(new Date(timestamp));
                    legacyMembers = rs.getString("g_members");
                    readDecryptedGroup(SignalProto.parse(rs.getBytes("g_decrypted")), chat);
                }
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal group from {}: {}", itemPath, e.getMessage());
        }

        if (hasTable("group_membership") && groupId != null) {
            try (PreparedStatement st = connection
                    .prepareStatement("SELECT recipient_id FROM group_membership WHERE group_id = ?")) {
                st.setString(1, groupId);
                try (ResultSet rs = st.executeQuery()) {
                    while (rs.next()) {
                        SignalContact member = recipients.get(rs.getLong(1));
                        if (member != null)
                            chat.getParticipants().add(member);
                    }
                }
            } catch (SQLException e) {
                LOGGER.warn("Error loading Signal group members: {}", e.getMessage());
            }
        } else if (legacyMembers != null) {
            // Before V172_GroupMembershipMigration: comma separated recipient ids
            for (String id : legacyMembers.split(",")) {
                try {
                    SignalContact member = recipients.get(Long.parseLong(id.strip()));
                    if (member != null)
                        chat.getParticipants().add(member);
                } catch (NumberFormatException e) {
                    // not a recipient id
                }
            }
        }
    }

    /** DecryptedGroup (DecryptedGroups.proto): description, admins, invitations and requests. */
    private void readDecryptedGroup(SignalProto group, SignalChat chat) {
        if (group == null)
            return;
        String description = group.getString(11);
        if (description != null && !description.isBlank())
            chat.setGroupDescription(description);
        for (SignalProto member : group.getMessages(7)) {
            // Member.Role.ADMINISTRATOR = 2
            if (member.getInt(2) == 2) {
                SignalContact admin = contactOf(member.getNonEmptyBytes(1));
                if (admin != null)
                    chat.getAdmins().add(admin);
            }
        }
        for (SignalProto pending : group.getMessages(8))
            chat.getInvited().add(nameOf(pending.getNonEmptyBytes(1)));
        for (SignalProto requesting : group.getMessages(9))
            chat.getRequesting().add(nameOf(requesting.getNonEmptyBytes(1)));
    }

    private SignalContact contactOf(byte[] serviceId) {
        UUID uuid = SignalProto.toUuid(serviceId);
        if (uuid == null)
            return null;
        for (SignalContact c : recipients().values())
            if (uuid.equals(parseUuid(c.getAci())) || uuid.equals(parseUuid(c.getPni())))
                return c;
        return null;
    }

    private String nameOf(byte[] serviceId) {
        SignalContact c = contactOf(serviceId);
        if (c != null)
            return c.getFullId();
        UUID uuid = SignalProto.toUuid(serviceId);
        return uuid != null ? uuid.toString() : SignalEvents.text("Someone");
    }

    private static Date effectiveDate(SignalMessage m) {
        return m.getDateSent() != null ? m.getDateSent() : m.getDateReceived();
    }

    // ---------------------------------------------------------------- calls

    private static SignalMessage.MessageType callMessageType(int type, int direction, int event) {
        if (event == SignalEvents.CALL_EVENT_MISSED || event == SignalEvents.CALL_EVENT_MISSED_NOTIFICATION_PROFILE)
            return SignalMessage.MessageType.CALL_MISSED;
        if (type == SignalEvents.CALL_TYPE_GROUP || type == SignalEvents.CALL_TYPE_AD_HOC)
            return SignalMessage.MessageType.CALL_GROUP;
        return direction == SignalEvents.CALL_DIRECTION_OUTGOING ? SignalMessage.MessageType.CALL_OUTGOING
                : SignalMessage.MessageType.CALL_INCOMING;
    }

    /**
     * Loads the call events of a conversation from the call table (since Signal 6.7),
     * which carries the direction and the outcome of each call. Calls whose message row
     * was deleted have a null message_id and only show up here.
     */
    private List<SignalMessage> loadCalls(long peerRecipientId, Map<Long, SignalContact> recipients,
            Set<Long> replacedMessageIds) {
        List<SignalMessage> calls = new ArrayList<>();
        boolean hasLocalJoined = hasColumn("call", "local_joined");
        // The body of a group call's message row holds its GroupCallUpdateDetails
        String sql = "SELECT c._id, c.message_id, c.peer, c.type, c.direction, c.event, c.timestamp, c.ringer, "
                + "m.body AS message_body, " + selectQualified("call", "c", "c_local_joined", "local_joined") + ", "
                + selectQualified("call", "c", "c_active", "group_call_active") + ", "
                + selectQualified("call", "c", "c_deleted", "deletion_timestamp")
                + " FROM call c LEFT JOIN " + messageTable() + " m ON m._id = c.message_id"
                + " WHERE c.peer = ? ORDER BY c.timestamp ASC";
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
                    // Negative, so that the anchor of a call in the report never collides
                    // with the one of a message row
                    m.setId(-rs.getLong("_id"));
                    m.setMessageType(callMessageType(type, direction, event));
                    m.setCallDetail(events().describeCall(type, direction, event, rs.getString("message_body"),
                            // Without the column, whether the owner joined is unknown: the
                            // call is then not taken for a missed one
                            !hasLocalJoined || rs.getInt("c_local_joined") != 0, rs.getInt("c_active") != 0));
                    m.setFromMe(direction == SignalEvents.CALL_DIRECTION_OUTGOING);
                    if (!m.isFromMe()) {
                        // On a group thread the peer is the group itself, so the caller comes
                        // from the ringer column, which Signal only fills for ring events;
                        // with no ringer the caller was not recorded, and the sender is left
                        // unset rather than pointing at the group
                        long ringer = rs.getLong("ringer");
                        boolean hasRinger = !rs.wasNull();
                        boolean groupCall = type == SignalEvents.CALL_TYPE_GROUP || type == SignalEvents.CALL_TYPE_AD_HOC;
                        if (!groupCall || hasRinger)
                            m.setSender(recipients.get(groupCall ? ringer : peerRecipientId));
                    }

                    long timestamp = rs.getLong("timestamp");
                    if (timestamp > 0) {
                        m.setDateSent(new Date(timestamp));
                        m.setDateReceived(new Date(timestamp));
                    }
                    // Removed from the calls tab by the user
                    long deleted = rs.getLong("c_deleted");
                    if (deleted > 0)
                        m.setCallDeletedAt(new Date(deleted));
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

    // ---------------------------------------------------------------- attachments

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

        List<String> selects = new ArrayList<>();
        for (String[] names : ATTACHMENT_COLUMNS)
            selects.add(select(table, names[0], names));
        String sql = "SELECT " + String.join(", ", selects) + " FROM " + table
                + " ORDER BY message_id, display_order, _id";

        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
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
                a.setThumbnailFile(rs.getString("thumbnail_file"));
                a.setThumbnailRandom(rs.getBytes("thumbnail_random"));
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
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT message_id, author_id, emoji, date_sent FROM reaction ORDER BY message_id, date_sent, _id")) {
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

    // ---------------------------------------------------------------- messages

    private List<SignalMessage> loadMessages(long threadId, SignalContact threadContact,
            Map<Long, SignalContact> recipients, Set<Long> replacedMessageIds) {
        List<SignalMessage> messages = new ArrayList<>();
        String t = messageTable();
        boolean legacy = legacySender();
        // Columns Signal added or renamed along the way are read as NULL when absent
        String sql = "SELECT _id, date_sent, date_received, body, type, "
                + column(t, "from_recipient_id", "recipient_id") + " AS m_sender, " + String.join(", ",
                select(t, "m_latest_revision", "latest_revision_id"),
                select(t, "m_original", "original_message_id"),
                select(t, "m_remote_deleted", "remote_deleted"),
                select(t, "m_deleted_by", "deleted_by"),
                select(t, "m_story_type", "story_type"),
                select(t, "m_parent_story", "parent_story_id"),
                select(t, "m_scheduled", "scheduled_date"),
                select(t, "m_view_once", "view_once"),
                select(t, "m_quote_id", "quote_id"),
                select(t, "m_quote_author", "quote_author"),
                select(t, "m_quote_body", "quote_body"),
                select(t, "m_quote_missing", "quote_missing"),
                select(t, "m_extras", "message_extras"),
                select(t, "m_expires_in", "expires_in"),
                select(t, "m_shared_contacts", "shared_contacts"),
                select(t, "m_read", "read"),
                select(t, "m_delivery", "has_delivery_receipt", "delivery_receipt_count"),
                select(t, "m_read_receipt", "has_read_receipt", "read_receipt_count"),
                select(t, "m_viewed", "viewed", "viewed_receipt_count"))
                + " FROM " + t + " WHERE thread_id = ? ORDER BY COALESCE(NULLIF(date_sent, 0), date_received) ASC";
        boolean hasQuotes = hasColumn(t, "quote_id") && hasColumn(t, "quote_author");
        boolean hasRead = hasColumn(t, "read");

        // A quote names the original by its date_sent and author, as Signal finds it
        Map<String, SignalMessage> byDateAndAuthor = new HashMap<>();
        Map<Long, SignalMessage> byId = new HashMap<>();
        // Earlier revisions of edited messages, by the id of the last revision
        Map<Long, List<SignalMessage>> earlierRevisions = new LinkedHashMap<>();
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setLong(1, threadId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    long messageId = rs.getLong("_id");
                    // Already covered by the richer row from the call table
                    if (replacedMessageIds.contains(messageId))
                        continue;

                    long rawType = rs.getLong("type");
                    SignalMessage m = new SignalMessage();
                    m.setId(messageId);
                    SignalMessage.MessageType msgType = classifyMessageType(rawType);
                    m.setMessageType(msgType);
                    // outgoing calls are initiated by self; missed/incoming are from the other party
                    m.setFromMe(msgType == SignalMessage.MessageType.OUTGOING
                            || msgType == SignalMessage.MessageType.CALL_OUTGOING);

                    long senderId = rs.getLong("m_sender");
                    if (legacy && SignalEvents.isOutgoing(rawType)) {
                        // recipient_id was who an outgoing message went to; the sender is
                        // the owner, as V185_MessageRecipientsAndEditMessageMigration sets it
                        SignalContact self = findSelfContact();
                        m.setSender(self);
                        senderId = self != null ? self.getId() : -1;
                    } else {
                        m.setSender(recipients.get(senderId));
                    }
                    m.getAttachments().addAll(attachments().getOrDefault(messageId, List.of()));
                    m.getReactions().addAll(reactions(recipients).getOrDefault(messageId, List.of()));

                    long dateSentMs = rs.getLong("date_sent");
                    if (dateSentMs > 0)
                        m.setDateSent(new Date(dateSentMs));
                    long dateReceivedMs = rs.getLong("date_received");
                    if (dateReceivedMs > 0)
                        m.setDateReceived(new Date(dateReceivedMs));
                    m.setBody(rs.getString("body"));

                    // Stories: kept in the thread of their sender (incoming), of their group,
                    // or of their distribution list (outgoing). A text story keeps its
                    // StoryTextPost, base64 encoded, as its body
                    int storyType = rs.getInt("m_story_type");
                    m.setStoryType(storyType);
                    if (storyType == 3 || storyType == 4) {
                        SignalProto post = SignalProto.parseBase64(m.getBody());
                        if (post != null && post.getString(1) != null)
                            m.setBody(post.getString(1));
                    }
                    // ParentStoryId serializes a group reply as a positive id and a direct
                    // reply, which belongs to the 1:1 conversation, as a negative one
                    long parentStory = rs.getLong("m_parent_story");
                    if (parentStory != 0)
                        m.setStoryReplyTo(Math.abs(parentStory));

                    // Signal hides superseded revisions and deleted messages from the
                    // conversation; here they are kept, since the edit history and the
                    // deletion are themselves evidence. An edit is a new row that names the
                    // first revision in original_message_id, and the rows it supersedes
                    // name it in latest_revision_id
                    long latestRevision = rs.getLong("m_latest_revision");
                    m.setEarlierRevision(!rs.wasNull());
                    if (m.isEarlierRevision())
                        earlierRevisions.computeIfAbsent(latestRevision, k -> new ArrayList<>()).add(m);
                    long originalMessage = rs.getLong("m_original");
                    m.setEdited(!rs.wasNull() && originalMessage > 0 && !m.isEarlierRevision());
                    m.setRemoteDeleted(rs.getInt("m_remote_deleted") != 0);
                    // Since Signal 8.x deletions are recorded in deleted_by, which also names
                    // who deleted the message; 0 and -1 are Signal's UNKNOWN recipient ids
                    long deletedBy = rs.getLong("m_deleted_by");
                    if (!rs.wasNull() && deletedBy > 0) {
                        m.setRemoteDeleted(true);
                        m.setDeletedBy(recipients.get(deletedBy));
                    }
                    m.setViewOnce(rs.getInt("m_view_once") != 0);
                    if (hasQuotes) {
                        m.setQuoteId(rs.getLong("m_quote_id"));
                        m.setQuoteAuthorId(rs.getLong("m_quote_author"));
                        m.setQuoteAuthor(recipients.get(m.getQuoteAuthorId()));
                        m.setQuoteBody(rs.getString("m_quote_body"));
                        m.setQuoteMissing(rs.getInt("m_quote_missing") != 0);
                    }
                    // Composed with "send later" and never sent; -1 means "not scheduled",
                    // and NULL must not be taken for a schedule either
                    long scheduledDate = rs.getLong("m_scheduled");
                    m.setScheduled(!rs.wasNull() && scheduledDate > 0);
                    m.setExpiresIn(Math.max(0, rs.getLong("m_expires_in")));

                    if (msgType == SignalMessage.MessageType.OUTGOING)
                        m.setStatus(status(rawType, rs.getInt("m_delivery") > 0, rs.getInt("m_read_receipt") > 0,
                                rs.getInt("m_viewed") > 0));
                    else if (msgType == SignalMessage.MessageType.INCOMING && hasRead)
                        m.setRead(rs.getInt("m_read") != 0);

                    if (msgType != SignalMessage.MessageType.OUTGOING && msgType != SignalMessage.MessageType.INCOMING) {
                        // Events and calls: the body holds serialized details, not text
                        String description = events().describe(rawType, rs.getString("body"), rs.getBytes("m_extras"),
                                rs.getLong("m_expires_in"), m.getSender(), threadContact,
                                threadContact != null && threadContact.isGroup());
                        if (msgType == SignalMessage.MessageType.SYSTEM)
                            m.setSystemDetail(description);
                        else
                            m.setCallDetail(description);
                    }
                    m.getSharedContacts().addAll(SignalSharedContacts.describe(rs.getString("m_shared_contacts")));

                    // Should revisions of an edited message share a date_sent, the latest
                    // revision is preferred
                    if (dateSentMs > 0) {
                        String key = dateSentMs + ":" + senderId;
                        if (m.isEarlierRevision())
                            byDateAndAuthor.putIfAbsent(key, m);
                        else
                            byDateAndAuthor.put(key, m);
                    }
                    byId.put(messageId, m);
                    messages.add(m);
                }
            }
        } catch (SQLException e) {
            LOGGER.warn("Error loading Signal messages for thread {}: {}", threadId, e.getMessage());
        }
        Map<SignalMessage, SignalMessage> lastRevisionOf = foldRevisions(messages, earlierRevisions, byId);
        for (SignalMessage m : messages) {
            if (m.isReply()) {
                // A reply to a revision that was edited later points to the message as it is now
                SignalMessage quoted = byDateAndAuthor.get(m.getQuoteId() + ":" + m.getQuoteAuthorId());
                m.setQuotedMessage(lastRevisionOf.getOrDefault(quoted, quoted));
            }
            if (m.isStoryReply())
                m.setRepliedStory(byId.get(m.getStoryReplyTo()));
        }
        return messages;
    }

    /**
     * Joins the revisions of each edited message. Signal keeps every revision in its own
     * row and shows only the last one, with the others in its edit history
     * (MessageTable.getPreviousEditIds): here they become the previous versions of the
     * last revision and leave the conversation. An earlier revision whose last one is
     * not in the database stays as a message, flagged.
     *
     * @return the last revision of each revision that left the conversation
     */
    private static Map<SignalMessage, SignalMessage> foldRevisions(List<SignalMessage> messages,
            Map<Long, List<SignalMessage>> earlierRevisions, Map<Long, SignalMessage> byId) {
        Map<SignalMessage, SignalMessage> lastRevisionOf = new IdentityHashMap<>();
        for (Map.Entry<Long, List<SignalMessage>> revisions : earlierRevisions.entrySet()) {
            SignalMessage last = byId.get(revisions.getKey());
            if (last == null || last.isEarlierRevision())
                continue;
            last.setEdited(true);
            // Already in the order of the query, by date_sent, as the edit history is
            for (SignalMessage earlier : revisions.getValue()) {
                last.getPreviousVersions().add(earlier);
                lastRevisionOf.put(earlier, last);
            }
        }
        messages.removeIf(lastRevisionOf::containsKey);

        for (SignalMessage m : messages) {
            if (!m.isEdited())
                continue;
            // The date_sent of an edit is when the edit was sent, and its date_received is
            // copied from the edited message, which keeps it in place in the conversation.
            // The message keeps the date it was first sent
            m.setEditDate(m.getDateSent());
            List<SignalMessage> previous = m.getPreviousVersions();
            Date firstSent = previous.isEmpty() ? null : previous.get(0).getDateSent();
            if (firstSent != null)
                m.setDateSent(firstSent);
            else if (m.getDateReceived() != null && m.getEditDate() != null
                    && m.getDateReceived().before(m.getEditDate()))
                m.setDateSent(null);
        }
        return lastRevisionOf;
    }

    /** Delivery state of an outgoing message, as DisplayRecord tells it. */
    private static SignalMessage.Status status(long rawType, boolean delivered, boolean read, boolean viewed) {
        long base = rawType & BASE_TYPE_MASK;
        if (base == 24 || base == 25 || base == 26)
            return SignalMessage.Status.FAILED;
        if (viewed)
            return SignalMessage.Status.VIEWED;
        if (read)
            return SignalMessage.Status.READ;
        if (delivered)
            return SignalMessage.Status.DELIVERED;
        if (base == 21 || base == 22)
            return SignalMessage.Status.PENDING;
        return SignalMessage.Status.SENT;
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
