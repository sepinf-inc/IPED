package iped.parsers.signal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import iped.parsers.util.Messages;

/**
 * Describes the conversation events Signal stores as message rows: group changes, profile
 * and number changes, safety number changes, calls and so on.
 *
 * The logic follows Signal-Android (MessageRecord.getUpdateDisplayBody,
 * GroupsV2UpdateMessageProducer, GroupsV2UpdateMessageConverter and
 * GroupCallUpdateMessageFactory), while the texts are IPED's own: every description is in
 * the third person, naming the device owner as such, so that a single text per event reads
 * well in every language.
 */
public class SignalEvents {

    private static final String PREFIX = "SignalReport.";

    // MessageTypes.java
    private static final long BASE_TYPE_MASK = 0x1F;
    private static final long INCOMING_AUDIO_CALL_TYPE = 1, OUTGOING_AUDIO_CALL_TYPE = 2,
            MISSED_AUDIO_CALL_TYPE = 3, JOINED_TYPE = 4, UNSUPPORTED_MESSAGE_TYPE = 5,
            INVALID_MESSAGE_TYPE = 6, PROFILE_CHANGE_TYPE = 7, MISSED_VIDEO_CALL_TYPE = 8,
            GV1_MIGRATION_TYPE = 9, INCOMING_VIDEO_CALL_TYPE = 10, OUTGOING_VIDEO_CALL_TYPE = 11,
            GROUP_CALL_TYPE = 12, BAD_DECRYPT_TYPE = 13, CHANGE_NUMBER_TYPE = 14,
            RELEASE_CHANNEL_DONATION_REQUEST_TYPE = 15, THREAD_MERGE_TYPE = 16, SMS_EXPORT_TYPE = 17,
            SESSION_SWITCHOVER_TYPE = 18;
    private static final long[] OUTGOING_BASE_TYPES = { 21, 23, 22, 24, 25, 26, OUTGOING_AUDIO_CALL_TYPE,
            OUTGOING_VIDEO_CALL_TYPE, 28 };
    private static final long KEY_EXCHANGE_BIT = 0x8000, KEY_EXCHANGE_IDENTITY_VERIFIED_BIT = 0x4000,
            KEY_EXCHANGE_IDENTITY_DEFAULT_BIT = 0x2000, KEY_EXCHANGE_IDENTITY_UPDATE_BIT = 0x200;
    private static final long END_SESSION_BIT = 0x400000;
    private static final long GROUP_UPDATE_BIT = 0x10000, GROUP_LEAVE_BIT = 0x20000,
            EXPIRATION_TIMER_UPDATE_BIT = 0x40000, GROUP_V2_BIT = 0x80000;
    private static final long ENCRYPTION_REMOTE_BIT = 0x20000000, ENCRYPTION_REMOTE_FAILED_BIT = 0x10000000,
            ENCRYPTION_REMOTE_NO_SESSION_BIT = 0x08000000, ENCRYPTION_REMOTE_DUPLICATE_BIT = 0x04000000,
            ENCRYPTION_REMOTE_LEGACY_BIT = 0x02000000;
    private static final long SPECIAL_TYPES_MASK = 0xF00000000L;
    private static final long SPECIAL_TYPE_PAYMENTS_ACTIVATE_REQUEST = 0x400000000L,
            SPECIAL_TYPE_REPORTED_SPAM = 0x500000000L, SPECIAL_TYPE_MESSAGE_REQUEST_ACCEPTED = 0x600000000L,
            SPECIAL_TYPE_PAYMENTS_ACTIVATED = 0x800000000L, SPECIAL_TYPE_BLOCKED = 0xA00000000L,
            SPECIAL_TYPE_UNBLOCKED = 0xB00000000L, SPECIAL_TYPE_POLL_TERMINATE = 0xC00000000L,
            SPECIAL_TYPE_PINNED_MESSAGE = 0xD00000000L;

    // MessageExtras (Database.proto)
    private static final int EXTRAS_GV2_UPDATE = 1, EXTRAS_PROFILE_CHANGE = 3, EXTRAS_POLL_TERMINATE = 5;
    // GV2UpdateDescription
    private static final int GV2_CHANGE_DESCRIPTION = 1, GV2_GROUP_CHANGE_UPDATE = 2;

    // GroupChangeChatUpdate.Update (Backup.proto): the case of its oneof
    static final int U_GENERIC = 1, U_CREATION = 2, U_NAME = 3, U_AVATAR = 4, U_DESCRIPTION = 5,
            U_MEMBERSHIP_ACCESS = 6, U_ATTRIBUTES_ACCESS = 7, U_ANNOUNCEMENT_ONLY = 8, U_ADMIN_STATUS = 9,
            U_MEMBER_LEFT = 10, U_MEMBER_REMOVED = 11, U_SELF_INVITED = 12, U_SELF_INVITED_OTHER = 13,
            U_UNKNOWN_INVITEE = 14, U_INVITATION_ACCEPTED = 15, U_INVITATION_DECLINED = 16,
            U_MEMBER_JOINED = 17, U_MEMBER_ADDED = 18, U_SELF_INVITATION_REVOKED = 19,
            U_INVITATION_REVOKED = 20, U_JOIN_REQUEST = 21, U_JOIN_REQUEST_APPROVAL = 22,
            U_JOIN_REQUEST_CANCELED = 23, U_LINK_RESET = 24, U_LINK_ENABLED = 25, U_LINK_ADMIN_APPROVAL = 26,
            U_LINK_DISABLED = 27, U_JOINED_BY_LINK = 28, U_V2_MIGRATION = 29, U_V2_MIGRATION_SELF_INVITED = 30,
            U_V2_MIGRATION_INVITED = 31, U_V2_MIGRATION_DROPPED = 32, U_REQUESTS_AND_CANCELS = 33,
            U_EXPIRATION_TIMER = 34, U_MEMBER_LABEL_ACCESS = 35, U_TERMINATE = 36;

    // DecryptedGroupV2Context, DecryptedGroupChange and DecryptedGroup (DecryptedGroups.proto)
    private static final int CTX_CHANGE = 2, CTX_GROUP_STATE = 3, CTX_PREVIOUS_GROUP_STATE = 4;
    private static final int CH_EDITOR = 1, CH_NEW_MEMBERS = 3, CH_DELETE_MEMBERS = 4, CH_MODIFY_ROLES = 5,
            CH_NEW_PENDING = 7, CH_DELETE_PENDING = 8, CH_PROMOTE_PENDING = 9, CH_NEW_TITLE = 10,
            CH_NEW_AVATAR = 11, CH_NEW_TIMER = 12, CH_ATTRIBUTE_ACCESS = 13, CH_MEMBER_ACCESS = 14,
            CH_INVITE_LINK_ACCESS = 15, CH_NEW_REQUESTING = 16, CH_DELETE_REQUESTING = 17,
            CH_PROMOTE_REQUESTING = 18, CH_INVITE_LINK_PASSWORD = 19, CH_NEW_DESCRIPTION = 20,
            CH_ANNOUNCEMENT_GROUP = 21, CH_PROMOTE_PENDING_PNI_ACI = 24, CH_MEMBER_LABEL_ACCESS = 27,
            CH_TERMINATE = 28;
    private static final int GS_ACCESS_CONTROL = 5, GS_REVISION = 6, GS_MEMBERS = 7, GS_PENDING = 8,
            GS_TERMINATED = 14;
    private static final int ACCESS_ADD_FROM_INVITE_LINK = 3;
    private static final int ACCESS_UNKNOWN = 0, ACCESS_ANY = 1, ACCESS_MEMBER = 2, ACCESS_ADMINISTRATOR = 3,
            ACCESS_UNSATISFIABLE = 4;
    private static final int ROLE_ADMINISTRATOR = 2;
    private static final int ENABLED = 1, DISABLED = 2;

    // CallTable codes
    static final int CALL_TYPE_AUDIO = 0, CALL_TYPE_VIDEO = 1, CALL_TYPE_GROUP = 3, CALL_TYPE_AD_HOC = 4;
    static final int CALL_DIRECTION_INCOMING = 0, CALL_DIRECTION_OUTGOING = 1;
    static final int CALL_EVENT_ONGOING = 0, CALL_EVENT_ACCEPTED = 1, CALL_EVENT_NOT_ACCEPTED = 2,
            CALL_EVENT_MISSED = 3, CALL_EVENT_DELETE = 4, CALL_EVENT_GENERIC_GROUP = 5, CALL_EVENT_JOINED = 6,
            CALL_EVENT_RINGING = 7, CALL_EVENT_DECLINED = 8, CALL_EVENT_OUTGOING_RING = 9,
            CALL_EVENT_MISSED_NOTIFICATION_PROFILE = 10;

    private final Map<UUID, SignalContact> byServiceId = new HashMap<>();
    private final SignalContact self;
    private final UUID selfAci, selfPni;

    public SignalEvents(Map<Long, SignalContact> recipients, SignalContact self) {
        for (SignalContact c : recipients.values()) {
            UUID aci = parseUuid(c.getAci());
            if (aci != null)
                byServiceId.putIfAbsent(aci, c);
            UUID pni = parseUuid(c.getPni());
            if (pni != null)
                byServiceId.putIfAbsent(pni, c);
        }
        this.self = self;
        this.selfAci = self != null ? parseUuid(self.getAci()) : null;
        this.selfPni = self != null ? parseUuid(self.getPni()) : null;
    }

    private static UUID parseUuid(String s) {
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

    static String text(String key, Object... args) {
        return Messages.getString(PREFIX + key, args);
    }

    // ---------------------------------------------------------------- message types

    private static long base(long type) {
        return type & BASE_TYPE_MASK;
    }

    static boolean isOutgoing(long type) {
        long base = base(type);
        for (long t : OUTGOING_BASE_TYPES)
            if (base == t)
                return true;
        return false;
    }

    /** Calls are compared with the whole type, as MessageTypes does. */
    static boolean isCall(long type) {
        return type == INCOMING_AUDIO_CALL_TYPE || type == OUTGOING_AUDIO_CALL_TYPE || type == MISSED_AUDIO_CALL_TYPE
                || type == INCOMING_VIDEO_CALL_TYPE || type == OUTGOING_VIDEO_CALL_TYPE
                || type == MISSED_VIDEO_CALL_TYPE || type == GROUP_CALL_TYPE;
    }

    private static boolean isChatSessionRefresh(long type) {
        return (type & (ENCRYPTION_REMOTE_FAILED_BIT | ENCRYPTION_REMOTE_NO_SESSION_BIT
                | ENCRYPTION_REMOTE_DUPLICATE_BIT | ENCRYPTION_REMOTE_LEGACY_BIT | ENCRYPTION_REMOTE_BIT)) != 0;
    }

    private static long special(long type) {
        return type & SPECIAL_TYPES_MASK;
    }

    /**
     * Whether the row is a conversation event rather than a message (MessageRecord.isUpdate),
     * calls aside: those are told apart by {@link #isCall(long)}.
     */
    static boolean isEvent(long type) {
        long special = special(type);
        return (type & (GROUP_UPDATE_BIT | GROUP_LEAVE_BIT | EXPIRATION_TIMER_UPDATE_BIT | END_SESSION_BIT
                | KEY_EXCHANGE_IDENTITY_UPDATE_BIT | KEY_EXCHANGE_IDENTITY_VERIFIED_BIT
                | KEY_EXCHANGE_IDENTITY_DEFAULT_BIT | KEY_EXCHANGE_BIT)) != 0
                || base(type) == JOINED_TYPE || type == PROFILE_CHANGE_TYPE || type == GV1_MIGRATION_TYPE
                || isChatSessionRefresh(type) || base(type) == BAD_DECRYPT_TYPE || type == CHANGE_NUMBER_TYPE
                || type == RELEASE_CHANNEL_DONATION_REQUEST_TYPE || base(type) == THREAD_MERGE_TYPE
                || type == SMS_EXPORT_TYPE || base(type) == SESSION_SWITCHOVER_TYPE
                || base(type) == UNSUPPORTED_MESSAGE_TYPE || base(type) == INVALID_MESSAGE_TYPE
                || special == SPECIAL_TYPE_PAYMENTS_ACTIVATE_REQUEST || special == SPECIAL_TYPE_PAYMENTS_ACTIVATED
                || special == SPECIAL_TYPE_REPORTED_SPAM || special == SPECIAL_TYPE_MESSAGE_REQUEST_ACCEPTED
                || special == SPECIAL_TYPE_BLOCKED || special == SPECIAL_TYPE_UNBLOCKED
                || special == SPECIAL_TYPE_POLL_TERMINATE || special == SPECIAL_TYPE_PINNED_MESSAGE;
    }

    // ---------------------------------------------------------------- names

    private boolean isSelf(byte[] serviceId) {
        UUID uuid = SignalProto.toUuid(serviceId);
        return uuid != null && (uuid.equals(selfAci) || uuid.equals(selfPni));
    }

    private boolean isSelf(SignalContact c) {
        return c != null && self != null && c.getId() == self.getId();
    }

    /** How a person is named in a description: the device owner is flagged as such. */
    String name(SignalContact c) {
        if (c == null)
            return text("Someone");
        if (isSelf(c))
            return c.isIdentified() ? text("DeviceOwnerNamed", c.getDisplayName()) : text("DeviceOwner");
        return c.getDisplayName();
    }

    /** The person behind a service id; the id itself when it is not in the recipient table. */
    String name(byte[] serviceId) {
        if (serviceId == null || serviceId.length == 0)
            return text("Someone");
        UUID uuid = SignalProto.toUuid(serviceId);
        if (uuid == null || (uuid.getMostSignificantBits() == 0 && uuid.getLeastSignificantBits() == 0))
            return text("Someone");
        SignalContact c = byServiceId.get(uuid);
        if (c != null)
            return name(c);
        if (isSelf(serviceId))
            return text("DeviceOwner");
        return uuid.toString();
    }

    private String name(String uuid) {
        UUID u = parseUuid(uuid);
        if (u == null)
            return text("Someone");
        SignalContact c = byServiceId.get(u);
        if (c != null)
            return name(c);
        if (u.equals(selfAci))
            return text("DeviceOwner");
        return u.toString();
    }

    // ---------------------------------------------------------------- events

    /**
     * The description of an event row, or null when the row is not an event.
     *
     * @param from
     *            the sender of the row
     * @param to
     *            the other party: the conversation's recipient
     * @param groupConversation
     *            whether the row belongs to a group
     */
    public String describe(long type, String body, byte[] extrasBytes, long expiresIn, SignalContact from,
            SignalContact to, boolean groupConversation) {
        SignalProto extras = SignalProto.parse(extrasBytes);
        boolean outgoing = isOutgoing(type);
        // The device owner acts on outgoing rows, whose sender is not always set
        SignalContact actor = outgoing && self != null ? self : from;
        long special = special(type);

        if ((type & GROUP_UPDATE_BIT) != 0 && (type & GROUP_V2_BIT) != 0)
            return String.join("\n", describeGroupV2(body, extras));
        if ((type & GROUP_UPDATE_BIT) != 0)
            return text("Group.Updated", name(actor));
        if ((type & GROUP_LEAVE_BIT) != 0 && (type & GROUP_V2_BIT) == 0)
            return text("Group.Left", name(actor));
        if (isCall(type))
            return describeCallMessage(type, body);
        if (base(type) == JOINED_TYPE)
            return text("Event.JoinedSignal", name(from));
        if ((type & EXPIRATION_TIMER_UPDATE_BIT) != 0) {
            int seconds = (int) (expiresIn / 1000);
            return seconds <= 0 ? text("Timer.Disabled", name(actor))
                    : text("Timer.Set", name(actor), duration(seconds));
        }
        if ((type & KEY_EXCHANGE_IDENTITY_UPDATE_BIT) != 0)
            return text("Event.SafetyNumberChanged", name(from));
        if ((type & KEY_EXCHANGE_IDENTITY_VERIFIED_BIT) != 0)
            return outgoing ? text("Event.MarkedVerified", name(self), name(to))
                    : text("Event.MarkedVerifiedOtherDevice", name(self), name(from));
        if ((type & KEY_EXCHANGE_IDENTITY_DEFAULT_BIT) != 0)
            return outgoing ? text("Event.MarkedUnverified", name(self), name(to))
                    : text("Event.MarkedUnverifiedOtherDevice", name(self), name(from));
        if (type == PROFILE_CHANGE_TYPE)
            return describeProfileChange(body, extras, from);
        if (type == CHANGE_NUMBER_TYPE)
            return text("Event.ChangedNumber", name(from));
        if (type == RELEASE_CHANNEL_DONATION_REQUEST_TYPE)
            return text("Event.DonationRequest");
        if ((type & END_SESSION_BIT) != 0)
            return text("Event.SessionReset", name(actor));
        if (type == GV1_MIGRATION_TYPE)
            return describeGroupMigration(body);
        if (isChatSessionRefresh(type))
            return text("Event.ChatSessionRefreshed");
        if (base(type) == BAD_DECRYPT_TYPE)
            return text("Event.BadDecrypt", name(from));
        if (base(type) == THREAD_MERGE_TYPE) {
            SignalProto event = SignalProto.parseBase64(body);
            String e164 = event != null ? event.getString(1) : null;
            return e164 == null || e164.isEmpty() ? text("Event.ThreadMerged", name(from))
                    : text("Event.ThreadMergedNumber", name(from), e164);
        }
        if (base(type) == SESSION_SWITCHOVER_TYPE) {
            SignalProto event = SignalProto.parseBase64(body);
            String e164 = event != null ? event.getString(1) : null;
            return e164 == null || e164.isEmpty() ? text("Event.SafetyNumberChanged", name(from))
                    : text("Event.BelongsTo", e164, name(from));
        }
        if (type == SMS_EXPORT_TYPE)
            return text("Event.SmsExport");
        if (special == SPECIAL_TYPE_PAYMENTS_ACTIVATE_REQUEST)
            return outgoing ? text("Event.PaymentsRequest", name(self), name(to))
                    : text("Event.PaymentsRequest", name(from), name(self));
        if (special == SPECIAL_TYPE_PAYMENTS_ACTIVATED)
            return text("Event.PaymentsActivated", name(actor));
        if (special == SPECIAL_TYPE_REPORTED_SPAM)
            return text("Event.ReportedSpam", name(self));
        if (special == SPECIAL_TYPE_MESSAGE_REQUEST_ACCEPTED)
            return groupConversation ? text("Event.GroupRequestAccepted", name(self))
                    : text("Event.MessageRequestAccepted", name(self), name(to));
        if (special == SPECIAL_TYPE_BLOCKED)
            return text(groupConversation ? "Event.BlockedGroup" : "Event.Blocked", name(self));
        if (special == SPECIAL_TYPE_UNBLOCKED)
            return text(groupConversation ? "Event.UnblockedGroup" : "Event.Unblocked", name(self));
        if (base(type) == UNSUPPORTED_MESSAGE_TYPE)
            return text("Event.Unsupported", name(from));
        if (special == SPECIAL_TYPE_POLL_TERMINATE) {
            SignalProto poll = extras != null ? extras.getMessage(EXTRAS_POLL_TERMINATE) : null;
            String question = poll != null ? poll.getString(1) : null;
            return text("Event.PollEnded", name(actor), question != null ? question : "");
        }
        if (special == SPECIAL_TYPE_PINNED_MESSAGE)
            return text("Event.Pinned", name(actor));
        // Rows Signal itself does not describe as events
        if (base(type) == INVALID_MESSAGE_TYPE)
            return text("Event.InvalidMessage");
        if ((type & KEY_EXCHANGE_BIT) != 0)
            return text("Event.KeyExchange");
        return null;
    }

    private String describeProfileChange(String body, SignalProto extras, SignalContact from) {
        SignalProto details = extras != null ? extras.getMessage(EXTRAS_PROFILE_CHANGE) : SignalProto.parseBase64(body);
        if (details != null) {
            SignalProto nameChange = details.getMessage(1);
            SignalProto deprecatedLearned = details.getMessage(2);
            SignalProto learned = details.getMessage(3);
            if (nameChange != null)
                return text("Event.ProfileNameChanged", name(from), profileName(nameChange.getString(1)),
                        profileName(nameChange.getString(2)));
            if (deprecatedLearned != null && deprecatedLearned.getString(1) != null)
                return text("Event.StartedChat", name(self), deprecatedLearned.getString(1));
            if (learned != null) {
                // Oneof: e164, username or shared name
                for (int field = 1; field <= 3; field++) {
                    String known = learned.getString(field);
                    if (known != null && !known.isEmpty())
                        return text("Event.StartedChat", name(self), known);
                }
            }
        }
        return text("Event.ProfileChanged", name(from));
    }

    /** ProfileName.serialize joins the given and the family names with a NUL. */
    private static String profileName(String serialized) {
        return serialized == null ? "" : serialized.replace('\0', ' ').strip();
    }

    private String describeGroupMigration(String body) {
        if (body == null || body.isBlank())
            return text("Group.Migrated");
        // GroupMigrationMembershipChange: pending and dropped recipient ids, "1,2|3"
        String[] parts = body.split("\\|", -1);
        List<String> lines = new ArrayList<>();
        int pending = count(parts.length > 0 ? parts[0] : "");
        int dropped = count(parts.length > 1 ? parts[1] : "");
        if (pending == 1 && self != null && parts[0].strip().equals(Long.toString(self.getId())))
            lines.add(text("Group.MigrationSelfInvited", name(self)));
        else if (pending > 0)
            lines.add(text("Group.MigrationInvited", pending));
        if (dropped > 0)
            lines.add(text("Group.MigrationDropped", dropped));
        return lines.isEmpty() ? text("Group.Migrated") : String.join("\n", lines);
    }

    private static int count(String ids) {
        int n = 0;
        for (String id : ids.split(","))
            if (!id.isBlank())
                n++;
        return n;
    }

    // ---------------------------------------------------------------- calls

    /** A call row of the message table, for databases or calls the call table lacks. */
    private String describeCallMessage(long type, String body) {
        if (type == GROUP_CALL_TYPE)
            return describeGroupCall(body, false);
        if (type == INCOMING_AUDIO_CALL_TYPE)
            return text("Call.IncomingVoice");
        if (type == INCOMING_VIDEO_CALL_TYPE)
            return text("Call.IncomingVideo");
        if (type == OUTGOING_AUDIO_CALL_TYPE)
            return text("Call.OutgoingVoice");
        if (type == OUTGOING_VIDEO_CALL_TYPE)
            return text("Call.OutgoingVideo");
        if (type == MISSED_AUDIO_CALL_TYPE)
            return text("Call.MissedVoice");
        return text("Call.MissedVideo");
    }

    /** A call of the call table, as MmsMessageRecord and CallRowResources describe it. */
    String describeCall(int type, int direction, int event, String messageBody, boolean localJoined,
            boolean groupCallActive) {
        String description;
        if (type == CALL_TYPE_GROUP || type == CALL_TYPE_AD_HOC) {
            // The conversation shows the row's own details, when the message row survives
            if (messageBody != null && !messageBody.isBlank())
                description = describeGroupCall(messageBody, groupCallActive);
            else if (direction == CALL_DIRECTION_INCOMING && (isMissed(event)
                    || (event == CALL_EVENT_GENERIC_GROUP && !localJoined && !groupCallActive)))
                description = text("Call.MissedGroup");
            else if (event == CALL_EVENT_GENERIC_GROUP || event == CALL_EVENT_JOINED)
                description = text("Call.Group");
            else
                description = text(direction == CALL_DIRECTION_OUTGOING ? "Call.OutgoingGroup" : "Call.IncomingGroup");
        } else {
            boolean video = type == CALL_TYPE_VIDEO;
            if (direction == CALL_DIRECTION_OUTGOING) {
                if (event == CALL_EVENT_NOT_ACCEPTED)
                    description = text(video ? "Call.UnansweredVideo" : "Call.UnansweredVoice");
                else
                    description = text(video ? "Call.OutgoingVideo" : "Call.OutgoingVoice");
            } else if (event == CALL_EVENT_ACCEPTED || !isMissed(event)) {
                description = text(video ? "Call.IncomingVideo" : "Call.IncomingVoice");
            } else if (event == CALL_EVENT_NOT_ACCEPTED || event == CALL_EVENT_DECLINED) {
                description = text(video ? "Call.DeclinedVideo" : "Call.DeclinedVoice");
            } else {
                description = text(video ? "Call.MissedVideo" : "Call.MissedVoice");
            }
        }
        String outcome = callOutcome(event);
        return outcome != null ? description + " (" + outcome + ")" : description;
    }

    /** CallTable.Event.DISPLAY_AS_MISSED_CALL */
    private static boolean isMissed(int event) {
        return event == CALL_EVENT_MISSED || event == CALL_EVENT_MISSED_NOTIFICATION_PROFILE
                || event == CALL_EVENT_DECLINED || event == CALL_EVENT_NOT_ACCEPTED;
    }

    /**
     * What the call table records about how the call ended, when Signal's wording does not
     * already say it (missed, declined and unanswered calls are named as such).
     */
    private static String callOutcome(int event) {
        switch (event) {
            case CALL_EVENT_ONGOING: return text("Call.Outcome.Ongoing");
            case CALL_EVENT_ACCEPTED: return text("Call.Outcome.Accepted");
            case CALL_EVENT_MISSED_NOTIFICATION_PROFILE: return text("Call.Outcome.MissedNotificationProfile");
            case CALL_EVENT_DELETE: return text("Call.Outcome.Deleted");
            case CALL_EVENT_JOINED: return text("Call.Outcome.Joined");
            case CALL_EVENT_RINGING:
            case CALL_EVENT_OUTGOING_RING: return text("Call.Outcome.Ringing");
            default: return null;
        }
    }

    /**
     * A group call from the GroupCallUpdateDetails Signal keeps base64 encoded in the body of
     * its row (GroupCallUpdateMessageFactory). A call shown as ongoing in the app is only
     * ongoing as of the extraction.
     */
    private String describeGroupCall(String body, boolean active) {
        SignalProto details = SignalProto.parseBase64(body);
        if (details == null)
            return text("Call.Group");
        String startedBy = details.getString(2);
        long endedTimestamp = details.getLong(7);
        boolean localUserJoined = details.getBool(6);
        List<String> inCall = new ArrayList<>(details.getStrings(4));
        boolean outgoing = selfAci != null && Objects.equals(parseUuid(startedBy), selfAci);

        if (inCall.isEmpty()) {
            if (endedTimestamp == 0 || localUserJoined)
                return text(outgoing ? "Call.OutgoingVideo" : "Call.IncomingVideo");
            return text("Call.MissedVideo");
        }
        if (inCall.size() == 1 && Objects.equals(parseUuid(inCall.get(0)), parseUuid(startedBy)))
            return text("Call.StartedVideo", name(startedBy));
        List<String> names = new ArrayList<>();
        for (String uuid : inCall)
            names.add(name(uuid));
        return text("Call.InCall", String.join(", ", names));
    }

    // ---------------------------------------------------------------- durations

    /** ExpirationUtil.getExpirationDisplayValue, abbreviated. */
    static String duration(int seconds) {
        if (seconds <= 0)
            return text("Duration.Off");
        int weeks = seconds / 604800;
        seconds -= weeks * 604800;
        int days = seconds / 86400;
        seconds -= days * 86400;
        int hours = seconds / 3600;
        seconds -= hours * 3600;
        int minutes = seconds / 60;
        seconds -= minutes * 60;
        List<String> parts = new ArrayList<>();
        if (weeks > 0)
            parts.add(text("Duration.Weeks", weeks));
        if (days > 0)
            parts.add(text("Duration.Days", days));
        if (weeks == 0 && hours > 0)
            parts.add(text("Duration.Hours", hours));
        if (weeks == 0 && days == 0 && minutes > 0)
            parts.add(text("Duration.Minutes", minutes));
        if (weeks == 0 && days == 0 && hours == 0 && seconds > 0)
            parts.add(text("Duration.Seconds", seconds));
        return String.join(" ", parts);
    }

    private static String accessLevel(int level) {
        switch (level) {
            case ACCESS_ANY: return text("Access.Anyone");
            case ACCESS_MEMBER: return text("Access.AllMembers");
            case ACCESS_ADMINISTRATOR: return text("Access.OnlyAdmins");
            default: return text("Access.Unknown");
        }
    }

    // ---------------------------------------------------------------- group v2 changes

    /** MessageRecord.getGv2ChangeDescription: one line per change. */
    List<String> describeGroupV2(String body, SignalProto extras) {
        SignalProto gv2 = extras != null ? extras.getMessage(EXTRAS_GV2_UPDATE) : null;
        List<SignalProto> updates = null;
        if (gv2 != null) {
            SignalProto changeUpdate = gv2.getMessage(GV2_GROUP_CHANGE_UPDATE);
            if (changeUpdate != null)
                updates = changeUpdate.getMessages(1);
            else if (gv2.getMessage(GV2_CHANGE_DESCRIPTION) != null)
                updates = translateDecryptedChange(gv2.getMessage(GV2_CHANGE_DESCRIPTION));
        } else {
            // Before message extras, the DecryptedGroupV2Context was the body, base64 encoded
            SignalProto context = SignalProto.parseBase64(body);
            if (context != null)
                updates = translateDecryptedChange(context);
        }
        List<String> lines = new ArrayList<>();
        if (updates != null)
            for (SignalProto update : updates)
                describeUpdate(update, lines);
        if (lines.isEmpty())
            lines.add(text("Group.UpdatedNoActor"));
        return lines;
    }

    /** GroupsV2UpdateMessageProducer.describeUpdate */
    private void describeUpdate(SignalProto update, List<String> lines) {
        int kind = update.firstField();
        SignalProto u = update.getMessage(kind);
        if (u == null)
            u = new SignalProto();
        byte[] f1 = u.getNonEmptyBytes(1);
        byte[] f2 = u.getNonEmptyBytes(2);
        switch (kind) {
            case U_GENERIC:
                lines.add(f1 == null ? text("Group.UpdatedNoActor") : text("Group.Updated", name(f1)));
                break;
            case U_CREATION:
                lines.add(f1 == null ? text("Group.UpdatedNoActor") : text("Group.Created", name(f1)));
                break;
            case U_NAME:
                lines.add(text("Group.Name", name(f1), u.getString(2) != null ? u.getString(2) : ""));
                break;
            case U_AVATAR:
                lines.add(text(u.getBool(2) ? "Group.AvatarRemoved" : "Group.AvatarChanged", name(f1)));
                break;
            case U_DESCRIPTION:
                lines.add(text("Group.Description", name(f1)));
                break;
            case U_MEMBERSHIP_ACCESS:
            case U_ATTRIBUTES_ACCESS:
            case U_MEMBER_LABEL_ACCESS:
                if (u.getInt(2) != ACCESS_UNKNOWN) {
                    String key = kind == U_MEMBERSHIP_ACCESS ? "Group.WhoCanEditMembership"
                            : kind == U_ATTRIBUTES_ACCESS ? "Group.WhoCanEditInfo" : "Group.WhoCanAddLabels";
                    lines.add(text(key, name(f1), accessLevel(u.getInt(2))));
                }
                break;
            case U_ANNOUNCEMENT_ONLY:
                lines.add(text(u.getBool(2) ? "Group.OnlyAdminsSend" : "Group.AllMembersSend", name(f1)));
                break;
            case U_ADMIN_STATUS:
                lines.add(text(u.getBool(3) ? "Group.AdminGranted" : "Group.AdminRevoked", name(f1), name(f2)));
                break;
            case U_MEMBER_LEFT:
                if (f1 != null)
                    lines.add(text("Group.Left", name(f1)));
                break;
            case U_MEMBER_REMOVED:
                if (f1 != null && Arrays.equals(f1, f2))
                    lines.add(text("Group.Left", name(f2)));
                else
                    lines.add(text("Group.Removed", name(f1), name(f2)));
                break;
            case U_SELF_INVITED:
                lines.add(0, text("Group.Invited", name(f1), name(self)));
                break;
            case U_SELF_INVITED_OTHER:
                lines.add(text("Group.Invited", name(self), name(f1)));
                break;
            case U_UNKNOWN_INVITEE:
                lines.add(text("Group.InvitedCount", name(f1), u.getInt(2)));
                break;
            case U_INVITATION_ACCEPTED:
                lines.add(text("Group.InvitationAccepted", name(f2)));
                break;
            case U_INVITATION_DECLINED:
                lines.add(text("Group.InvitationDeclined", name(f2)));
                break;
            case U_MEMBER_JOINED:
                lines.add(text("Group.Joined", name(f1)));
                break;
            case U_MEMBER_ADDED:
                if (f1 == null)
                    lines.add(text("Group.Joined", name(f2)));
                else
                    lines.add(text(u.getBool(3) ? "Group.AddedInvited" : "Group.Added", name(f1), name(f2)));
                break;
            case U_SELF_INVITATION_REVOKED:
                lines.add(text("Group.InvitationRevoked", name(f1), name(self)));
                break;
            case U_INVITATION_REVOKED:
                for (SignalProto invitee : u.getMessages(2)) {
                    byte[] id = invitee.getNonEmptyBytes(2) != null ? invitee.getNonEmptyBytes(2) : invitee.getNonEmptyBytes(3);
                    lines.add(text("Group.InvitationRevoked", name(f1), name(id)));
                }
                break;
            case U_JOIN_REQUEST:
                lines.add(text("Group.JoinRequest", name(f1)));
                break;
            case U_JOIN_REQUEST_APPROVAL:
                // requestorAci = 1, updaterAci = 2
                lines.add(text(u.getBool(3) ? "Group.JoinApproved" : "Group.JoinDenied", name(f2), name(f1)));
                break;
            case U_JOIN_REQUEST_CANCELED:
                lines.add(text("Group.JoinCanceled", name(f1)));
                break;
            case U_REQUESTS_AND_CANCELS:
                lines.add(text("Group.JoinRequestedAndCanceled", name(f1), u.getInt(2)));
                break;
            case U_LINK_RESET:
                lines.add(text("Group.LinkReset", name(f1)));
                break;
            case U_LINK_ENABLED:
                lines.add(text(u.getBool(2) ? "Group.LinkOnApprovalOn" : "Group.LinkOnApprovalOff", name(f1)));
                break;
            case U_LINK_ADMIN_APPROVAL:
                lines.add(text(u.getBool(2) ? "Group.LinkApprovalOn" : "Group.LinkApprovalOff", name(f1)));
                break;
            case U_LINK_DISABLED:
                lines.add(text("Group.LinkOff", name(f1)));
                break;
            case U_JOINED_BY_LINK:
                lines.add(text("Group.JoinedByLink", name(f1)));
                break;
            case U_V2_MIGRATION:
                lines.add(text("Group.Migrated"));
                break;
            case U_V2_MIGRATION_SELF_INVITED:
                lines.add(text("Group.MigrationSelfInvited", name(self)));
                break;
            case U_V2_MIGRATION_INVITED:
                lines.add(text("Group.MigrationInvited", u.getInt(1)));
                break;
            case U_V2_MIGRATION_DROPPED:
                lines.add(text("Group.MigrationDropped", u.getInt(1)));
                break;
            case U_EXPIRATION_TIMER: {
                // expiresInMs = 1, updaterAci = 2
                int seconds = (int) (u.getLong(1) / 1000);
                lines.add(seconds <= 0 ? text("Timer.Disabled", name(f2)) : text("Timer.Set", name(f2), duration(seconds)));
                break;
            }
            case U_TERMINATE:
                lines.add(text("Group.Terminated", name(f1)));
                break;
            default:
                break;
        }
    }

    /**
     * GroupsV2UpdateMessageConverter.translateDecryptedChange: expresses a legacy
     * DecryptedGroupV2Context as the list of updates newer versions store.
     */
    List<SignalProto> translateDecryptedChange(SignalProto context) {
        SignalProto change = context.getMessage(CTX_CHANGE);
        SignalProto groupState = context.getMessage(CTX_GROUP_STATE);
        boolean hasPrevious = context.has(CTX_PREVIOUS_GROUP_STATE);
        if (change != null && ((groupState != null && groupState.getInt(GS_REVISION) != 0) || hasPrevious))
            return translateUpdate(change, context.getMessage(CTX_PREVIOUS_GROUP_STATE));
        return translateNewGroup(change, groupState);
    }

    private static SignalProto update(int kind, SignalProto body) {
        return new SignalProto().add(kind, body);
    }

    private static SignalProto msg() {
        return new SignalProto();
    }

    private List<SignalProto> translateNewGroup(SignalProto change, SignalProto group) {
        List<SignalProto> updates = new ArrayList<>();
        if (group != null) {
            for (SignalProto pending : group.getMessages(GS_PENDING)) {
                if (isSelf(pending.getNonEmptyBytes(1))) {
                    updates.add(update(U_SELF_INVITED, msg().add(1, pending.getNonEmptyBytes(3))));
                    return updates;
                }
            }
        }
        byte[] founder = change != null ? change.getNonEmptyBytes(CH_EDITOR) : null;
        if (founder != null) {
            if (isSelf(founder))
                updates.add(update(U_CREATION, msg().add(1, founder)));
            else
                updates.add(update(U_MEMBER_ADDED, msg().add(1, founder).add(2, selfAciBytes())));
            // MessageRecord also describes the timer of a new group
            if (change.getMessage(CH_NEW_TIMER) != null)
                translateNewTimer(change, false, updates);
            return updates;
        }
        if (group != null && group.getBool(GS_TERMINATED)) {
            updates.add(update(U_TERMINATE, msg()));
            return updates;
        }
        if (group != null) {
            for (SignalProto member : group.getMessages(GS_MEMBERS))
                if (isSelf(member.getNonEmptyBytes(1))) {
                    updates.add(update(U_MEMBER_JOINED, msg().add(1, member.getNonEmptyBytes(1))));
                    break;
                }
        }
        return updates;
    }

    private byte[] selfAciBytes() {
        if (selfAci == null)
            return null;
        return java.nio.ByteBuffer.allocate(16).putLong(selfAci.getMostSignificantBits())
                .putLong(selfAci.getLeastSignificantBits()).array();
    }

    private List<SignalProto> translateUpdate(SignalProto change, SignalProto previousGroupState) {
        List<SignalProto> updates = new ArrayList<>();
        byte[] editor = change.getNonEmptyBytes(CH_EDITOR);
        UUID editorUuid = SignalProto.toUuid(editor);
        boolean editorUnknown = editorUuid == null
                || (editorUuid.getMostSignificantBits() == 0 && editorUuid.getLeastSignificantBits() == 0);
        boolean editorIsPni = editor != null && editor.length == 17;
        byte[] editorAci = editorUnknown ? null : editor;
        boolean editorIsYou = isSelf(editor);

        // Member additions
        for (SignalProto member : change.getMessages(CH_NEW_MEMBERS)) {
            byte[] aci = member.getNonEmptyBytes(1);
            if (!editorUnknown && Arrays.equals(aci, editor))
                updates.add(update(U_JOINED_BY_LINK, msg().add(1, aci)));
            else
                updates.add(update(U_MEMBER_ADDED, msg().add(1, editorUnknown || editorIsPni ? null : editor).add(2, aci)));
        }
        // Role changes
        for (SignalProto role : change.getMessages(CH_MODIFY_ROLES))
            updates.add(update(U_ADMIN_STATUS, msg().add(1, editorAci).add(2, role.getNonEmptyBytes(1))
                    .add(3, role.getInt(2) == ROLE_ADMINISTRATOR)));
        // Invitations
        int notYouInvites = 0;
        for (SignalProto invitee : change.getMessages(CH_NEW_PENDING)) {
            byte[] id = invitee.getNonEmptyBytes(1);
            if (isSelf(id)) {
                byte[] inviter = editorUnknown ? knownOrNull(invitee.getNonEmptyBytes(3)) : editor;
                updates.add(update(U_SELF_INVITED, msg().add(1, inviter)));
            } else if (editorIsYou) {
                updates.add(update(U_SELF_INVITED_OTHER, msg().add(1, id)));
            } else {
                notYouInvites++;
            }
        }
        if (notYouInvites > 0)
            updates.add(update(U_UNKNOWN_INVITEE, msg().add(1, editorAci).add(2, notYouInvites)));
        // Revoked invitations
        SignalProto revoked = msg().add(1, editorAci);
        boolean anyRevoked = false;
        for (SignalProto invitee : change.getMessages(CH_DELETE_PENDING)) {
            byte[] id = invitee.getNonEmptyBytes(1);
            if (editorAci != null && Arrays.equals(id, editorAci)) {
                updates.add(update(U_INVITATION_DECLINED, msg().add(2, id != null && id.length == 16 ? id : null)));
            } else if (isSelf(id)) {
                updates.add(update(U_SELF_INVITATION_REVOKED, msg().add(1, editorAci)));
            } else {
                revoked.add(2, id != null && id.length == 17 ? msg().add(3, id) : msg().add(2, id));
                anyRevoked = true;
            }
        }
        if (anyRevoked)
            updates.add(update(U_INVITATION_REVOKED, revoked));
        // Accepted invitations
        for (SignalProto member : change.getMessages(CH_PROMOTE_PENDING)) {
            byte[] aci = member.getNonEmptyBytes(1);
            if (editorIsYou && isSelf(aci))
                updates.add(update(U_INVITATION_ACCEPTED, msg().add(2, aci)));
            else if (editorIsYou)
                updates.add(update(U_MEMBER_ADDED, msg().add(1, editorAci).add(2, aci).add(3, true)));
            else if (editorUnknown)
                updates.add(update(U_MEMBER_JOINED, msg().add(1, aci)));
            else if (Arrays.equals(aci, editor))
                updates.add(update(U_INVITATION_ACCEPTED, msg().add(2, aci)));
            else
                updates.add(update(U_MEMBER_ADDED, msg().add(1, editorAci).add(2, aci).add(3, true)));
        }
        // Title, description, avatar and timer
        SignalProto title = change.getMessage(CH_NEW_TITLE);
        if (title != null)
            updates.add(update(U_NAME, msg().add(1, editorAci).add(2, title.getString(1))));
        SignalProto description = change.getMessage(CH_NEW_DESCRIPTION);
        if (description != null)
            updates.add(update(U_DESCRIPTION, msg().add(1, editorAci).add(2, description.getString(1))));
        SignalProto avatar = change.getMessage(CH_NEW_AVATAR);
        if (avatar != null) {
            String value = avatar.getString(1);
            updates.add(update(U_AVATAR, msg().add(1, editorAci).add(2, value == null || value.isEmpty())));
        }
        translateNewTimer(change, editorUnknown, updates);
        // Access levels
        if (change.getInt(CH_ATTRIBUTE_ACCESS) != ACCESS_UNKNOWN)
            updates.add(update(U_ATTRIBUTES_ACCESS, msg().add(1, editorAci).add(2, change.getInt(CH_ATTRIBUTE_ACCESS))));
        if (change.getInt(CH_MEMBER_ACCESS) != ACCESS_UNKNOWN)
            updates.add(update(U_MEMBERSHIP_ACCESS, msg().add(1, editorAci).add(2, change.getInt(CH_MEMBER_ACCESS))));
        if (change.getInt(CH_MEMBER_LABEL_ACCESS) != ACCESS_UNKNOWN)
            updates.add(update(U_MEMBER_LABEL_ACCESS, msg().add(1, editorAci).add(2, change.getInt(CH_MEMBER_LABEL_ACCESS))));
        // Group link
        int previousLinkAccess = -1;
        SignalProto accessControl = previousGroupState != null ? previousGroupState.getMessage(GS_ACCESS_CONTROL) : null;
        if (accessControl != null)
            previousLinkAccess = accessControl.getInt(ACCESS_ADD_FROM_INVITE_LINK);
        boolean linkEnabled = false;
        int linkAccess = change.getInt(CH_INVITE_LINK_ACCESS);
        if (linkAccess == ACCESS_ANY || linkAccess == ACCESS_ADMINISTRATOR) {
            linkEnabled = true;
            boolean approval = linkAccess == ACCESS_ADMINISTRATOR;
            int other = approval ? ACCESS_ANY : ACCESS_ADMINISTRATOR;
            updates.add(update(previousLinkAccess == other ? U_LINK_ADMIN_APPROVAL : U_LINK_ENABLED,
                    msg().add(1, editorAci).add(2, approval)));
        } else if (linkAccess == ACCESS_UNSATISFIABLE) {
            updates.add(update(U_LINK_DISABLED, msg().add(1, editorAci)));
        }
        if (!linkEnabled && change.getNonEmptyBytes(CH_INVITE_LINK_PASSWORD) != null)
            updates.add(update(U_LINK_RESET, msg().add(1, editorAci)));
        // Join requests
        List<byte[]> deleteRequesting = change.getBytesList(CH_DELETE_REQUESTING);
        List<byte[]> newRequesting = new ArrayList<>();
        for (SignalProto member : change.getMessages(CH_NEW_REQUESTING)) {
            byte[] aci = member.getNonEmptyBytes(1);
            newRequesting.add(aci);
            if (!isSelf(aci) && contains(deleteRequesting, aci))
                updates.add(update(U_REQUESTS_AND_CANCELS, msg().add(1, aci).add(2, deleteRequesting.size())));
            else
                updates.add(update(U_JOIN_REQUEST, msg().add(1, aci)));
        }
        for (SignalProto member : change.getMessages(CH_PROMOTE_REQUESTING))
            updates.add(update(U_JOIN_REQUEST_APPROVAL, msg().add(1, member.getNonEmptyBytes(1)).add(2, editorAci).add(3, true)));
        for (byte[] requesting : deleteRequesting) {
            if (contains(newRequesting, requesting))
                continue;
            if ((isSelf(requesting) && editorIsYou) || Arrays.equals(editor, requesting))
                updates.add(update(U_JOIN_REQUEST_CANCELED, msg().add(1, requesting)));
            else
                updates.add(update(U_JOIN_REQUEST_APPROVAL, msg().add(1, requesting).add(2, editorAci).add(3, false)));
        }
        // Announcement only
        int announcement = change.getInt(CH_ANNOUNCEMENT_GROUP);
        if (announcement == ENABLED || announcement == DISABLED)
            updates.add(update(U_ANNOUNCEMENT_ONLY, msg().add(1, editorAci).add(2, announcement == ENABLED)));
        // Invitations by phone number accepted
        for (SignalProto member : change.getMessages(CH_PROMOTE_PENDING_PNI_ACI)) {
            byte[] aci = member.getNonEmptyBytes(1);
            if (editorUnknown)
                updates.add(update(U_MEMBER_JOINED, msg().add(1, aci)));
            else if ((isSelf(aci) && editorIsYou) || Arrays.equals(aci, editor))
                updates.add(update(U_INVITATION_ACCEPTED, msg().add(2, aci)));
            else
                updates.add(update(U_MEMBER_ADDED, msg().add(1, editor).add(2, aci).add(3, true)));
        }
        // Removals
        for (byte[] member : change.getBytesList(CH_DELETE_MEMBERS)) {
            if ((editorIsYou && isSelf(member)) || Arrays.equals(member, editor))
                updates.add(update(U_MEMBER_LEFT, msg().add(1, member)));
            else
                updates.add(update(U_MEMBER_REMOVED, msg().add(1, editorAci).add(2, member)));
        }
        if (change.getBool(CH_TERMINATE))
            updates.add(update(U_TERMINATE, msg().add(1, editorAci)));
        if (updates.isEmpty())
            updates.add(update(U_GENERIC, msg().add(1, editorAci)));
        return updates;
    }

    private static void translateNewTimer(SignalProto change, boolean editorUnknown, List<SignalProto> updates) {
        SignalProto timer = change.getMessage(CH_NEW_TIMER);
        if (timer != null)
            updates.add(update(U_EXPIRATION_TIMER, msg().add(1, timer.getLong(1) * 1000L)
                    .add(2, editorUnknown ? null : change.getNonEmptyBytes(CH_EDITOR))));
    }

    private static boolean contains(List<byte[]> list, byte[] value) {
        for (byte[] v : list)
            if (Arrays.equals(v, value))
                return true;
        return false;
    }

    private static byte[] knownOrNull(byte[] id) {
        UUID uuid = SignalProto.toUuid(id);
        return uuid == null || (uuid.getMostSignificantBits() == 0 && uuid.getLeastSignificantBits() == 0) ? null : id;
    }
}
