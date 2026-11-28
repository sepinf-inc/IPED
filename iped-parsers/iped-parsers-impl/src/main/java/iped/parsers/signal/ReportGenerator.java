package iped.parsers.signal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItemReader;
import iped.parsers.util.Util;
import iped.utils.IOUtil;

public class ReportGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReportGenerator.class);

    private static final String TEMPLATE;
    private static final String CSS;
    private static final String JS;

    // Single-pass substitution prevents user data containing ${placeholder}
    // from being re-processed by subsequent replace() calls (template injection).
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(css|title|messages|javascript)\\}");

    static {
        TEMPLATE = readResource("/iped/parsers/signal/signal-html-template.txt");
        CSS      = readResource("/iped/parsers/signal/css/signal.css");
        JS       = readResource("/iped/parsers/signal/js/signal.js");
    }

    private static final ThreadLocal<SimpleDateFormat> DATE_FMT = ThreadLocal.withInitial(() -> {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd");
        f.setTimeZone(TimeZone.getDefault());
        return f;
    });

    private static final ThreadLocal<SimpleDateFormat> TIME_FMT = ThreadLocal.withInitial(() -> {
        // Times are shown in the timezone of the machine that processed the case, as the
        // WhatsApp and Threema reports do; the UTC offset is printed so that the instant
        // is still unambiguous for whoever reads the report
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss XXX");
        f.setTimeZone(TimeZone.getDefault());
        return f;
    });

    /** Id of the element of a message in the report: "m" and the row id, negative for calls. */
    static String anchor(SignalMessage m) {
        return "m" + m.getId();
    }

    /** A date and time as the reports show them, with the UTC offset. */
    static String formatDateTime(Date date) {
        return date != null ? TIME_FMT.get().format(date) : "";
    }

    private static String text(String key, Object... args) {
        return SignalEvents.text(key, args);
    }

    /** A page with the look of the conversations, holding the given block. */
    private static byte[] page(String title, String body) {
        final String escapedTitle = escapeHtml(title);
        String html = PLACEHOLDER.matcher(TEMPLATE).replaceAll(mr -> {
            switch (mr.group(1)) {
                case "css":        return Matcher.quoteReplacement(CSS);
                case "title":      return Matcher.quoteReplacement(escapedTitle);
                case "messages":   return Matcher.quoteReplacement(body);
                case "javascript": return Matcher.quoteReplacement(JS);
                default:           return Matcher.quoteReplacement(mr.group(0));
            }
        });
        return html.getBytes(StandardCharsets.UTF_8);
    }

    /** A card with a picture and a table of label and value rows; empty values are left out. */
    private static String infoCard(byte[] avatar, List<String[]> rows) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("<div class=\"info-card\">");
        if (avatar != null && avatar.length > 0)
            sb.append("<img class=\"avatar\" src=\"data:image/jpg;base64,")
                    .append(Base64.getEncoder().encodeToString(avatar)).append("\"/>");
        sb.append("<table class=\"info-table\">");
        for (String[] row : rows) {
            if (row[1] == null || row[1].isBlank())
                continue;
            sb.append("<tr><th>").append(escapeHtml(row[0])).append("</th><td>")
                    .append(escapeHtml(row[1]).replace("\n", "<br/>")).append("</td></tr>");
        }
        sb.append("</table></div>\n");
        return sb.toString();
    }

    private static String yesNo(boolean value) {
        return text(value ? "Yes" : "No");
    }

    /** The page of a contact: names, identifiers and what Signal records about it. */
    public byte[] generateContactHtml(SignalContact c) {
        List<String[]> rows = new java.util.ArrayList<>();
        rows.add(new String[] { text("Contact.Name"), c.getDisplayName() });
        rows.add(new String[] { text("Contact.ProfileName"), c.getProfileName() });
        rows.add(new String[] { text("Contact.SystemName"), c.getSystemName() });
        rows.add(new String[] { text("Contact.Phone"), c.getPhone() });
        rows.add(new String[] { text("Contact.Username"), c.getUsername() });
        rows.add(new String[] { text("Contact.Aci"), c.getAci() });
        rows.add(new String[] { text("Contact.Pni"), c.getPni() });
        rows.add(new String[] { text("Contact.About"), c.getAbout() });
        rows.add(new String[] { text("Contact.Note"), c.getNote() });
        // RegisteredState: 1 registered, 2 not registered, 0 unknown
        if (c.getRegistered() == 1 || c.getRegistered() == 2)
            rows.add(new String[] { text("Contact.Registered"), yesNo(c.getRegistered() == 1) });
        rows.add(new String[] { text("Contact.Blocked"), yesNo(c.isBlocked()) });
        rows.add(new String[] { text("Contact.Hidden"), yesNo(c.isHidden()) });
        return page("Signal Contact - " + c.getFullId(), infoCard(c.getAvatar(), rows));
    }

    /** The page of the owner's account, with the settings of the key-value store. */
    public byte[] generateAccountHtml(SignalAccount account, SignalContact self, String name) {
        List<String[]> rows = new java.util.ArrayList<>();
        if (self != null) {
            rows.add(new String[] { text("Contact.Name"), self.getDisplayName() });
            rows.add(new String[] { text("Contact.About"), self.getAbout() });
        }
        for (String[] value : account.reportedValues())
            rows.add(new String[] { text(value[0]), value[1] });
        return page("Signal Account - " + name, infoCard(self != null ? self.getAvatar() : null, rows));
    }

    /** Details of a group, shown at the top of its conversation. */
    private static String renderGroupInfo(SignalChat chat) {
        List<String[]> rows = new java.util.ArrayList<>();
        rows.add(new String[] { text("Group.Info.Description"), chat.getGroupDescription() });
        if (chat.getGroupCreatedOnDevice() != null)
            rows.add(new String[] { text("Group.Info.CreatedOnDevice"), formatDateTime(chat.getGroupCreatedOnDevice()) });
        List<String> members = new java.util.ArrayList<>();
        for (SignalContact member : chat.getParticipants()) {
            boolean admin = chat.getAdmins().stream().anyMatch(a -> a.getId() == member.getId());
            members.add(member.getFullId() + (admin ? " (" + text("Group.Info.Admin") + ")" : ""));
        }
        rows.add(new String[] { text("Group.Info.Members"), String.join("\n", members) });
        rows.add(new String[] { text("Group.Info.Invited"), String.join("\n", chat.getInvited()) });
        rows.add(new String[] { text("Group.Info.Requesting"), String.join("\n", chat.getRequesting()) });
        return infoCard(chat.getContact() != null ? chat.getContact().getAvatar() : null, rows);
    }

    /** One piece of a conversation report, and where the next piece starts. */
    public static class Fragment {
        private final byte[] html;
        private final int nextMessage;

        Fragment(byte[] html, int nextMessage) {
            this.html = html;
            this.nextMessage = nextMessage;
        }

        public byte[] getHtml() { return html; }

        /** Index of the first message not included in this fragment. */
        public int getNextMessage() { return nextMessage; }
    }

    public byte[] generateChatHtml(SignalChat chat) {
        return generateChatFragment(chat, 0, Integer.MAX_VALUE).getHtml();
    }

    /**
     * Renders the conversation from {@code firstMessage} on, stopping once the messages
     * block reaches {@code minSplitSize}, so that a long conversation becomes several
     * items instead of a single huge one. Holds no state between calls: the caller walks
     * the conversation through {@link Fragment#getNextMessage()}.
     */
    public Fragment generateChatFragment(SignalChat chat, int firstMessage, int minSplitSize) {
        StringBuilder messages = new StringBuilder(1024);
        Date lastDate = null;

        List<SignalMessage> all = chat.getMessages();
        int current = firstMessage;
        // A fragment must not end on a tail of system messages, which are not indexed
        int lastIndexable = lastIndexableMessage(all);

        // Only for a conversation that actually holds messages: a thread that was created
        // and never used is inactive too, and saying it was removed would be wrong
        if (!chat.isListed() && !all.isEmpty())
            messages.append(renderChatNote(
                    "Signal does not list this conversation: the thread is marked inactive in the "
                    + "database, as happens when a conversation is removed on the device. Its "
                    + "messages are still there"));

        if (current > 0)
            messages.append(renderChatNote("Continuation of the previous conversation fragment"));
        else if (chat.isGroupChat())
            messages.append(renderGroupInfo(chat));

        while (current < all.size()) {
            SignalMessage m = all.get(current++);
            SignalMessage.MessageType type = m.getMessageType();

            // Events start a new day too: they are dated like any message
            Date msgDate = m.getDateSent() != null ? m.getDateSent() : m.getDateReceived();
            if (msgDate != null && !isSameDay(lastDate, msgDate)) {
                messages.append(renderDateSeparator(msgDate));
                lastDate = msgDate;
            }

            if (type == SignalMessage.MessageType.SYSTEM) {
                messages.append(renderSystemMessage(m));
                continue;
            }

            messages.append(renderMessage(m, chat));

            if (messages.length() >= minSplitSize && current <= lastIndexable) {
                messages.append(renderChatNote("Conversation continues on the next fragment"));
                break;
            }
        }

        final String escapedTitle  = escapeHtml(chat.getTitle());
        final String messagesBlock = messages.toString();

        String html = PLACEHOLDER.matcher(TEMPLATE).replaceAll(mr -> {
            switch (mr.group(1)) {
                case "css":        return Matcher.quoteReplacement(CSS);
                case "title":      return Matcher.quoteReplacement(escapedTitle);
                case "messages":   return Matcher.quoteReplacement(messagesBlock);
                case "javascript": return Matcher.quoteReplacement(JS);
                default:           return Matcher.quoteReplacement(mr.group(0));
            }
        });

        return new Fragment(html.getBytes(StandardCharsets.UTF_8), current);
    }

    /** Index of the last message that becomes an item of its own, or -1 when there is none. */
    private static int lastIndexableMessage(List<SignalMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getMessageType() != SignalMessage.MessageType.SYSTEM)
                return i;
        }
        return -1;
    }

    private String renderChatNote(String text) {
        return "<div class=\"systemmessage\"><span>" + escapeHtml(text) + "</span></div>\n";
    }

    private String renderMessage(SignalMessage m, SignalChat chat) {
        boolean incoming = !m.isFromMe();
        String bubbleClass = incoming ? "bbl" : "bbr";
        String dirClass    = incoming ? "incoming" : "outgoing";

        String bodyHtml = buildBodyHtml(m);
        Date timeDate = m.getDateSent() != null ? m.getDateSent() : m.getDateReceived();
        String timeHtml = "<div class=\"time\">" + formatTime(timeDate) + "</div>";

        StringBuilder sb = new StringBuilder(256);
        // The anchor a reply jumps to
        sb.append("<div class=\"linha ").append(dirClass).append("\" id=\"").append(anchor(m)).append("\">");
        sb.append("<div class=\"").append(bubbleClass).append("\">");

        if (incoming && chat.isGroupChat()) {
            String senderName = resolveSenderName(m, chat);
            if (senderName != null && !senderName.isEmpty()) {
                sb.append("<div class=\"from\">").append(escapeHtml(senderName)).append("</div>");
            }
        }

        if (m.isStory())
            sb.append("<div class=\"story-label\">").append(escapeHtml(text("Story.Label"))).append("</div>");
        else if (m.isStoryReply()) {
            sb.append("<div class=\"story-label\">").append(escapeHtml(text("Story.Reply")));
            SignalMessage story = m.getRepliedStory();
            if (story != null && story.getBody() != null && !story.getBody().isBlank())
                sb.append(": ").append(escapeHtml(story.getBody()));
            sb.append("</div>");
        }
        // The thumbnail of quoted media goes inside the quote
        boolean reply = m.isReply();
        if (reply)
            sb.append(renderQuote(m));
        sb.append(bodyHtml);
        for (String contact : m.getSharedContacts())
            sb.append("<div class=\"attachment\"><span class=\"attachment-label\">&#128100; ")
                    .append(escapeHtml(contact)).append("</span></div>");
        for (SignalAttachment a : m.getAttachments())
            if (!reply || !a.isQuote())
                sb.append(renderAttachment(a));
        if (!m.getReactions().isEmpty())
            sb.append(renderReactions(m.getReactions()));
        if (m.getCallDeletedAt() != null)
            sb.append("<div class=\"attachment-meta\">")
                    .append(escapeHtml(text("Call.DeletedFromHistory", formatDateTime(m.getCallDeletedAt()))))
                    .append("</div>");
        sb.append(timeHtml);
        String status = statusText(m);
        if (status != null)
            sb.append("<div class=\"status\">").append(escapeHtml(status)).append("</div>");
        sb.append("</div></div>\n");
        return sb.toString();
    }

    /** Delivery and reading state, and the disappearing messages timer of a message. */
    private static String statusText(SignalMessage m) {
        List<String> parts = new java.util.ArrayList<>();
        if (m.getStatus() != null)
            parts.add(text("Status." + m.getStatus().name().charAt(0) + m.getStatus().name().substring(1).toLowerCase(Locale.ROOT)));
        else if (m.getRead() != null)
            parts.add(text(m.getRead() ? "Status.IncomingRead" : "Status.IncomingUnread"));
        if (m.getExpiresIn() > 0)
            parts.add(text("Status.Timer", SignalEvents.duration((int) (m.getExpiresIn() / 1000))));
        return parts.isEmpty() ? null : String.join(" \u00b7 ", parts);
    }

    private static String displayName(SignalContact contact) {
        return contact != null ? contact.getDisplayName() : "Unknown";
    }

    /** The message replied to: its author and Signal's copy of its text, linked when still in the conversation. */
    private String renderQuote(SignalMessage m) {
        StringBuilder sb = new StringBuilder(256);
        SignalMessage original = m.getQuotedMessage();
        sb.append("<div class=\"quote\"");
        // signal.js unlinks it when the original is in another fragment of the conversation
        if (original != null)
            sb.append(" data-target=\"m").append(original.getId()).append("\" onclick=\"goToMessage('m")
                    .append(original.getId()).append("')\"");
        sb.append(">");
        sb.append("<div class=\"quote-author\">").append(escapeHtml(displayName(m.getQuoteAuthor()))).append("</div>");
        if (m.getQuoteBody() != null && !m.getQuoteBody().isEmpty())
            sb.append("<div class=\"body\">").append(escapeHtml(m.getQuoteBody())).append("</div>");
        for (SignalAttachment a : m.getAttachments())
            if (a.isQuote())
                sb.append(renderAttachment(a));
        // Signal's quote_missing tells only what it knew when the reply arrived
        if (original == null)
            sb.append("<div class=\"attachment-meta\">original message not found in the database</div>");
        sb.append("</div>");
        return sb.toString();
    }

    private String renderReactions(List<SignalReaction> reactions) {
        StringBuilder sb = new StringBuilder(128);
        sb.append("<div class=\"reactions\">");
        for (SignalReaction r : reactions) {
            String author = displayName(r.getAuthor());
            sb.append("<span class=\"reaction\" title=\"").append(escapeHtml(author));
            if (r.getDateSent() != null)
                sb.append(" ").append(formatTime(r.getDateSent()));
            sb.append("\">").append(escapeHtml(r.getEmoji())).append(" ").append(escapeHtml(author)).append("</span>");
        }
        sb.append("</div>");
        return sb.toString();
    }

    private String buildBodyHtml(SignalMessage m) {
        SignalMessage.MessageType type = m.getMessageType();
        if (m.isRemoteDeleted()) {
            String by = m.getDeletedBy() != null
                    ? "[Message deleted by " + escapeHtml(m.getDeletedBy().getFullId()) + "]"
                    : "[Message deleted]";
            return "<div class=\"body attachment-label\">" + by + "</div>";
        }
        if (m.isViewOnce() && m.getBody() == null) {
            return "<div class=\"body attachment-label\">[View-once media]</div>";
        }
        if (m.getCallDetail() != null) {
            return "<div class=\"body call-label\">&#128222; " + escapeHtml(m.getCallDetail()) + "</div>";
        }
        if (type == SignalMessage.MessageType.CALL_OUTGOING) {
            return "<div class=\"body call-label\">&#128222; Outgoing call</div>";
        }
        if (type == SignalMessage.MessageType.CALL_INCOMING) {
            return "<div class=\"body call-label\">&#128222; Incoming call</div>";
        }
        if (type == SignalMessage.MessageType.CALL_MISSED) {
            return "<div class=\"body call-label\">&#128222; Missed call</div>";
        }
        if (type == SignalMessage.MessageType.CALL_GROUP) {
            return "<div class=\"body call-label\">&#128222; Group call</div>";
        }
        String prefix = "";
        if (m.isEarlierRevision())
            prefix = "<span class=\"revision-label\">[Edited, earlier version]</span> ";
        else if (m.isScheduled())
            prefix = "<span class=\"revision-label\">[Scheduled, never sent]</span> ";
        if (m.getBody() == null) {
            // The attachments or contact cards below are the content
            if (!m.getAttachments().isEmpty() || !m.getSharedContacts().isEmpty())
                return prefix.isEmpty() ? "" : "<div class=\"body\">" + prefix + "</div>";
            return "<div class=\"body attachment-label\">" + prefix + "[Empty message]</div>";
        }
        return "<div class=\"body\">" + prefix + escapeHtml(m.getBody()) + "</div>";
    }

    private String renderAttachment(SignalAttachment a) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("<div class=\"attachment\">");
        String label = escapeHtml((a.isQuote() ? "Quoted: " : "") + a.getLabel());
        IItemReader item = a.getItem();
        String hash = item != null ? item.getHash() : null;
        if (hash != null) {
            // Hashes are hex, so they need no escaping inside the quotes
            String query = "'hash:" + hash + "'";
            sb.append("<input class=\"check\" type=\"checkbox\" onclick=\"app.check(").append(query)
                    .append(",this.checked)\" name=\"").append(hash).append("\"/>");
            sb.append("<a onclick=\"app.open(").append(query).append(")\"");
            if (item.getMediaType() != null)
                sb.append(" href=\"").append(escapeHtml(Util.getReportHref(item))).append("\"");
            sb.append(">");
            byte[] thumb = a.getState() == SignalAttachment.State.DECRYPTED ? item.getThumb() : null;
            if (thumb != null && thumb.length > 0)
                sb.append("<img class=\"thumb\" src=\"data:image/jpg;base64,")
                        .append(Base64.getEncoder().encodeToString(thumb)).append("\" title=\"").append(label)
                        .append("\"/>");
            else
                sb.append("&#128206; ").append(label);
            sb.append("</a>");
        } else {
            sb.append("<span class=\"attachment-label\">&#128206; ").append(label).append("</span>");
        }

        StringBuilder meta = new StringBuilder();
        if (a.getContentType() != null)
            meta.append(a.getContentType());
        if (a.getDataSize() > 0)
            meta.append(meta.length() > 0 ? ", " : "").append(formatSize(a.getDataSize()));
        String note = stateNote(a.getState());
        if (note != null)
            meta.append(meta.length() > 0 ? " - " : "").append(note);
        if (meta.length() > 0)
            sb.append("<div class=\"attachment-meta\">").append(escapeHtml(meta.toString())).append("</div>");
        if (a.getCaption() != null && !a.getCaption().isBlank())
            sb.append("<div class=\"body\">").append(escapeHtml(a.getCaption())).append("</div>");
        sb.append("</div>");
        return sb.toString();
    }

    private static String stateNote(SignalAttachment.State state) {
        switch (state) {
            case ENCRYPTED: return "encrypted file, the Signal attachment key was not found in the case";
            case NOT_DECRYPTED: return "encrypted file, could not be decrypted with the Signal keys found in the case";
            case MISSING:   return "file not found in the case";
            case NO_FILE:   return "no file on the device (not downloaded, or removed)";
            default:        return null;
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        if (bytes < 1024 * 1024)
            return (bytes / 1024) + " KB";
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }

    private String renderSystemMessage(SignalMessage m) {
        // The description comes first: Signal stores a serialized protobuf in the body of
        // group updates, profile changes and merges, which would be shown as a blob
        String text = m.getSystemDetail() != null ? escapeHtml(m.getSystemDetail())
                : m.getBody() != null ? escapeHtml(m.getBody()) : "System message";
        // A group change can describe several updates, one per line
        text = text.replace("\n", "<br/>");
        Date date = m.getDateSent() != null ? m.getDateSent() : m.getDateReceived();
        if (date != null)
            text += " &middot; " + formatTime(date);
        // Also an anchor: a reply can quote an event row
        return "<div class=\"systemmessage\" id=\"" + anchor(m) + "\"><span>" + text + "</span></div>\n";
    }

    private String renderDateSeparator(Date date) {
        return "<div class=\"date\"><span>" + DATE_FMT.get().format(date) + "</span></div>\n";
    }

    private String resolveSenderName(SignalMessage m, SignalChat chat) {
        // Taken from the message itself (resolved against the whole recipient table),
        // so senders who left the group still show a name
        return m.getSender() != null ? m.getSender().getDisplayName() : null;
    }

    private String formatTime(Date date) {
        return date != null ? TIME_FMT.get().format(date) : "";
    }

    private static boolean isSameDay(Date a, Date b) {
        if (a == null) return false;
        Calendar ca = Calendar.getInstance();
        Calendar cb = Calendar.getInstance();
        ca.setTime(a);
        cb.setTime(b);
        return ca.get(Calendar.YEAR)         == cb.get(Calendar.YEAR)
            && ca.get(Calendar.DAY_OF_YEAR)  == cb.get(Calendar.DAY_OF_YEAR);
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String readResource(String path) {
        try (InputStream is = ReportGenerator.class.getResourceAsStream(path)) {
            if (is == null) {
                LOGGER.warn("Signal report resource not found on classpath: {}", path);
                return "";
            }
            return new String(IOUtil.loadInputStream(is), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Failed to read Signal report resource {}: {}", path, e.getMessage());
            return "";
        }
    }
}
