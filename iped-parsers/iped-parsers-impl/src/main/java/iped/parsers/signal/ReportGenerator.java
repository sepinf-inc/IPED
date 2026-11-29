package iped.parsers.signal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.tika.metadata.Metadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItemReader;
import iped.parsers.util.ChatUtil;
import iped.parsers.util.Messages;
import iped.parsers.util.Util;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.utils.EmojiUtil;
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
        JS       = "";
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

    /**
     * Id of the element of a message in the report, its row id (negative for calls): a
     * number, as chat.js compares the ids of messages in other fragments.
     */
    static String anchor(SignalMessage m) {
        return Long.toString(m.getId());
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

    // The conversations share the look of the other chat reports (iped/parsers/util): its
    // stylesheet and script, with Signal's colors on top
    private static final String CHAT_CSS = ChatUtil.readResourceAsString("css/chat.css")
            + ChatUtil.readResourceAsString("css/tooltip.css") + readResource("/iped/parsers/signal/css/signal-chat.css");
    private static final String CHAT_JS = ChatUtil.readResourceAsString("js/chat.js");
    private static final String FAVICON = ChatUtil.getImageResourceAsEmbedded("img/signal.png");

    public byte[] generateChatHtml(SignalChat chat) {
        return generateChatFragment(chat, 0, Integer.MAX_VALUE).getHtml();
    }

    /**
     * Renders the conversation from {@code firstMessage} on, stopping once the report
     * reaches {@code minSplitSize}, so that a long conversation becomes several items
     * instead of a single huge one. Holds no state between calls: the caller walks the
     * conversation through {@link Fragment#getNextMessage()}.
     */
    public Fragment generateChatFragment(SignalChat chat, int firstMessage, int minSplitSize) {
        StringBuilder out = new StringBuilder(4096);
        printMessageFileHeader(out, chat);

        List<SignalMessage> all = chat.getMessages();
        int current = firstMessage;
        // A fragment must not end on a tail of system messages, which are not indexed
        int lastIndexable = lastIndexableMessage(all);

        // Only for a conversation that actually holds messages: a thread that was created
        // and never used is inactive too, and saying it was removed would be wrong
        if (!chat.isListed() && !all.isEmpty())
            out.append("<div class=\"line\"><div class=\"recoveredChat\">").append(escapeHtml(text("ChatNotListed")))
                    .append("</div></div>\n");

        if (current > 0)
            printDateLine(out, Messages.getString("ChatReport.ChatContinuation"));
        else if (chat.isGroupChat())
            printGroupInfo(out, chat);

        String lastDate = null;
        while (current < all.size()) {
            SignalMessage m = all.get(current++);
            Date date = date(m);
            String thisDate = date != null ? DATE_FMT.get().format(date) : Messages.getString("ReportGenerator.UnknownDate");
            if (!thisDate.equals(lastDate)) {
                printDateLine(out, thisDate);
                lastDate = thisDate;
            }
            printMessage(out, m, chat);

            if (out.length() >= minSplitSize && current <= lastIndexable) {
                printDateLine(out, Messages.getString("ChatReport.ChatContinues"));
                break;
            }
        }

        printMessageFileFooter(out);
        byte[] html = out.toString().getBytes(StandardCharsets.UTF_8);
        return new Fragment(EmojiUtil.replaceByImages(html), current);
    }

    /** Index of the last message that becomes an item of its own, or -1 when there is none. */
    private static int lastIndexableMessage(List<SignalMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getMessageType() != SignalMessage.MessageType.SYSTEM)
                return i;
        }
        return -1;
    }

    private static Date date(SignalMessage m) {
        return m.getDateSent() != null ? m.getDateSent() : m.getDateReceived();
    }

    private static void printMessageFileHeader(StringBuilder out, SignalChat chat) {
        String title = escapeHtml(chat.getTitle());
        byte[] avatar = chat.getContact() != null ? chat.getContact().getAvatar() : null;
        out.append("<!DOCTYPE html>\n<html>\n<head>\n<title>").append(title).append("</title>\n")
                .append("<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />\n")
                .append("<meta name=\"viewport\" content=\"width=device-width\" />\n<meta charset=\"UTF-8\" />\n")
                .append("<link rel=\"icon\" href=\"").append(FAVICON).append("\">\n")
                .append("<style>\n").append(CHAT_CSS).append("\n</style>\n")
                .append("<style>.check {vertical-align: top;}</style>\n</head>\n<body class=\"signal\">\n")
                .append("<div id=\"topbar\" class=\"signal\">\n");
        // Always a picture, the default one when the recipient has none, as WhatsApp does
        String picture = avatar != null && avatar.length > 0 ? "data:image/jpg;base64," + ChatUtil.encodeBase64(avatar)
                : ChatUtil.getImageResourceAsEmbedded("img/avatar.png");
        // The markup of the topbar of chat-html-template.txt, the WhatsApp one
        out.append("<div style=\"display: inline-block; padding: 6px 0px 2px 6px;\"><img src=\"").append(picture)
                .append("\" width=\"72\" height=\"72\"></div>\n")
                .append("<div style=\"display: inline-block; flex: 1; min-width: 0; overflow: hidden; vertical-align: bottom;\">")
                .append("<span class=\"left\">").append(title).append("</span></div>\n")
                .append(ChatUtil.getNavControls()).append("</div>\n")
                .append("<div id=\"conversation\">\n");
    }

    private static void printMessageFileFooter(StringBuilder out) {
        // Read by chat.js when a quoted message is in another fragment
        out.append("<input type=\"hidden\" id=\"fragMessageChat\" value=\"")
                .append(escapeHtml(Messages.getString("WhatsAppReport.ChatFragment"))).append("\">")
                .append("<input type=\"hidden\" id=\"fragMessageId\" value=\"")
                .append(escapeHtml(Messages.getString("WhatsAppReport.ReferenceId"))).append("\">")
                .append("<input type=\"hidden\" id=\"fragMessageClose\" value=\"")
                .append(escapeHtml(Messages.getString("WhatsAppReport.Close"))).append("\">\n")
                .append("\t<br /><br /><br />\n</div>\n<div id=\"lastmsg\">&nbsp;</div>\n")
                .append("<script type=\"text/javascript\">\n").append(CHAT_JS).append("\n</script>\n")
                .append("</body>\n</html>");
    }

    private static void printDateLine(StringBuilder out, String text) {
        out.append("<div class=\"line\"><div class=\"date\">").append(escapeHtml(text)).append("</div></div>\n");
    }

    /** Details of a group, shown at the top of its conversation. */
    private static void printGroupInfo(StringBuilder out, SignalChat chat) {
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
        out.append("<div class=\"line\"><div class=\"groupinfo\"><table class=\"contact-table\">");
        for (String[] row : rows)
            if (row[1] != null && !row[1].isBlank())
                out.append("<tr><td>").append(escapeHtml(row[0])).append("</td><td>")
                        .append(format(row[1])).append("</td></tr>");
        out.append("</table></div></div>\n");
    }

    /** One message: its frame, as the UFED, WhatsApp and Telegram reports draw it. */
    private static void printMessage(StringBuilder out, SignalMessage m, SignalChat chat) {
        boolean outgoing = m.isFromMe();
        boolean system = m.getMessageType() == SignalMessage.MessageType.SYSTEM;
        boolean call = m.getCallDetail() != null || m.getMessageType().name().startsWith("CALL_");

        // The anchor of the message: where "go to chat" and replies scroll to
        out.append("<div id=\"").append(anchor(m)).append("\" class=\"line\">\n");
        if (system) {
            // The description comes first: Signal stores a serialized protobuf in the body of
            // group updates, profile changes and merges, which would be shown as a blob
            String text = m.getSystemDetail() != null ? m.getSystemDetail()
                    : m.getBody() != null ? m.getBody() : Messages.getString("UfedChatParser.SystemMessage");
            out.append("<div class=\"systemmessage\"><div>").append(format(text)).append("</div>");
            printTime(out, m);
            out.append("</div></div>\n");
            return;
        }

        if (call) {
            out.append(outgoing ? "<div class=\"bbrs\"><div class=\"specialmessage to\">\n"
                    : "<div class=\"bbls\"><div class=\"aw\"><div class=\"awls\"></div></div><div class=\"specialmessage from\">\n");
            out.append("<span class=\"name_call\">").append(escapeHtml(senderName(m, chat))).append("</span><br/>");
            // The character, not an HTML entity: EmojiUtil replaces it by an image, as the
            // fonts of the viewer may have no glyph for it
            out.append("\uD83D\uDCDE ").append(escapeHtml(m.getCallDetail() != null ? m.getCallDetail() : "")).append("<br/>");
            if (m.getCallDeletedAt() != null)
                out.append("<span class=\"info\">")
                        .append(escapeHtml(text("Call.DeletedFromHistory", formatDateTime(m.getCallDeletedAt()))))
                        .append("</span><br/>");
            printTime(out, m);
            out.append(outgoing ? "</div><div class=\"aw\"><div class=\"awrs\"></div></div>" : "</div>");
            out.append("</div></div>\n");
            return;
        }

        out.append(outgoing ? "<div class=\"bbr\"><div class=\"outgoing to\">\n"
                : "<div class=\"bbl\"><div class=\"aw\"><div class=\"awl\"></div></div><div class=\"incoming from\">\n");
        // The sender of every message, as the UFED, WhatsApp and Telegram reports show it
        out.append("<span class=\"name\">").append(escapeHtml(senderName(m, chat))).append("</span><br/>\n");
        if (m.isStory())
            out.append("<span class=\"fwd\">").append(escapeHtml(text("Story.Label"))).append("</span><br/>\n");
        else if (m.isStoryReply()) {
            out.append("<span class=\"fwd\">").append(escapeHtml(text("Story.Reply")));
            SignalMessage story = m.getRepliedStory();
            if (story != null && story.getBody() != null && !story.getBody().isBlank())
                out.append(": ").append(escapeHtml(story.getBody()));
            out.append("</span><br/>\n");
        }
        if (m.isEarlierRevision())
            out.append("<span class=\"fwd\">").append(escapeHtml(text("Message.EarlierRevision"))).append("</span><br/>\n");
        else if (m.isScheduled())
            out.append("<span class=\"fwd\">").append(escapeHtml(text("Message.Scheduled"))).append("</span><br/>\n");
        if (m.isReply())
            printQuote(out, m);

        printMessageContent(out, m);

        printTime(out, m);
        out.append(outgoing ? "</div><div class=\"aw\"><div class=\"awr\"></div></div>" : "</div>");
        out.append("</div></div>\n");
        printReactions(out, m);
    }

    /**
     * Who sent a message, as {@link SignalContact#getFullId()} writes it. The contact of a
     * one-to-one conversation sends what the owner receives in it.
     */
    private static String senderName(SignalMessage m, SignalChat chat) {
        SignalContact sender = m.getSender();
        if (sender == null && !m.isFromMe() && !chat.isGroupChat())
            sender = chat.getContact();
        if (sender != null && !sender.isGroup()) {
            String name = sender.getFullId();
            if (!name.isEmpty())
                return name;
        }
        return Messages.getString(m.isFromMe() ? "WhatsAppReport.Owner" : "ReportGenerator.Unknown");
    }

    private static String partyName(SignalContact c) {
        String name = c != null ? c.getFullId() : null;
        return name != null && !name.isEmpty() ? name : Messages.getString("ReportGenerator.Unknown");
    }

    /** The content of a message: deletion, attachments, contact cards and text. */
    private static void printMessageContent(StringBuilder out, SignalMessage m) {
        if (m.isRemoteDeleted()) {
            String deleted = m.getDeletedBy() != null ? text("Message.DeletedBy", m.getDeletedBy().getFullId())
                    : text("Message.Deleted");
            out.append("<i><div class=\"deletedIcon\"></div> ").append(escapeHtml(deleted)).append("</i><br/>\n");
        }
        if (m.isViewOnce() && m.getBody() == null && m.getAttachments().isEmpty())
            out.append("<i>").append(escapeHtml(text("Message.ViewOnce"))).append("</i><br/>\n");

        for (SignalAttachment a : m.getAttachments())
            if (!a.isQuote())
                printAttachment(out, a);

        if (!m.getSharedContacts().isEmpty()) {
            out.append("<div><b>").append(escapeHtml(Messages.getString("UfedChatParser.SharedContact.Title")))
                    .append("</b><br/>");
            for (String contact : m.getSharedContacts())
                out.append("<table class=\"contact-table\"><tr><td>").append(escapeHtml(contact))
                        .append("</td></tr></table>");
            out.append("</div>\n");
        }

        if (m.getBody() != null && !m.getBody().isBlank())
            out.append(format(m.getBody())).append("<br/>\n");
        else if (m.getAttachments().isEmpty() && m.getSharedContacts().isEmpty() && !m.isRemoteDeleted()
                && !m.isViewOnce())
            out.append("<i>").append(escapeHtml(text("Message.Empty"))).append("</i><br/>\n");
    }

    /** An attachment: the decrypted file linked and playable, or what is known of it. */
    private static void printAttachment(StringBuilder out, SignalAttachment a) {
        IItemReader item = a.getItem();
        boolean decrypted = a.getState() == SignalAttachment.State.DECRYPTED;
        String contentType = a.getContentType() != null ? a.getContentType().toLowerCase(Locale.ROOT) : "";
        byte[] thumb = item != null && decrypted ? item.getThumb() : null;
        // Without the media itself, the thumbnail Signal keeps apart from it
        IItemReader thumbnailItem = a.getThumbnailItem();
        if (thumb == null && thumbnailItem != null)
            thumb = thumbnailItem.getThumb();

        String hash = item != null ? item.getHash() : null;
        boolean link = hash != null;
        if (link) {
            String query = BasicProps.HASH + ":" + hash;
            out.append("<input class=\"check\" type=\"checkbox\" onclick=\"app.check('").append(query)
                    .append("',this.checked)\" name=\"").append(hash).append("\" />\n");
            out.append("<a onclick=\"app.open('").append(query).append("')\"");
            if (item.getMediaType() != null)
                out.append(" href=\"").append(escapeHtml(Util.getReportHref(item))).append("\"");
            out.append(">\n");
        }
        String exportPath = link && decrypted ? Util.getExportPath(item) : null;
        String source = link && decrypted ? Util.getSourceFileIfExists(item).orElse("") : null;

        if (a.isVoiceNote() || contentType.startsWith("audio")) {
            out.append(escapeHtml(Messages.getString("UfedChatParser.AudioMessageTitle"))).append("<br/>");
            out.append("<div class=\"audioImg").append(exportPath != null ? " iped-audio" : "").append("\" title=\"Audio\"");
            if (exportPath != null)
                out.append(" data-src1=\"").append(escapeHtml(exportPath)).append("\" data-src2=\"")
                        .append(escapeHtml(source)).append("\"");
            out.append("></div>");
        } else if (contentType.startsWith("video")) {
            out.append(escapeHtml(Messages.getString("UfedChatParser.VideoMessageTitle"))).append("<br/>");
            String media = exportPath != null ? " iped-video\" data-src1=\"" + escapeHtml(exportPath)
                    + "\" data-src2=\"" + escapeHtml(source) : "";
            if (thumb != null)
                out.append("<img class=\"thumb").append(media).append("\" src=\"data:image/jpg;base64,")
                        .append(ChatUtil.encodeBase64(thumb)).append("\" title=\"Video\"/><br/>");
            else
                out.append("<div class=\"videoImg").append(media).append("\" title=\"Video\"></div>");
        } else if (thumb != null) {
            out.append("<img class=\"thumb\" src=\"data:image/jpg;base64,").append(ChatUtil.encodeBase64(thumb))
                    .append("\" title=\"").append(escapeHtml(a.getLabel())).append("\"/><br/>");
        } else if (contentType.startsWith("image") || a.isSticker()) {
            out.append("<div class=\"imageImg\" title=\"Image\"></div>");
        } else {
            out.append("<div class=\"attachImg\" title=\"Doc\"></div>");
        }
        if (link)
            out.append("</a>\n");

        // Name, type and size, and why the file is not shown when it is not
        StringBuilder info = new StringBuilder();
        if (a.getFileName() != null && !a.getFileName().isBlank())
            info.append(a.getFileName().strip());
        else if (a.isSticker())
            info.append("Sticker");
        if (a.getContentType() != null)
            info.append(info.length() > 0 ? " - " : "").append(a.getContentType());
        if (a.getDataSize() > 0)
            info.append(", ").append(formatSize(a.getDataSize()));
        String note = stateNote(a.getState());
        if (note != null)
            info.append(" - ").append(note);
        if (info.length() > 0)
            // On its own line: the media above already ends one
            out.append("<span class=\"info\">").append(escapeHtml(info.toString())).append("</span><br/>\n");
        printTranscription(out, item);
        if (a.getCaption() != null && !a.getCaption().isBlank())
            out.append(format(a.getCaption())).append("<br/>\n");
    }

    /** The transcription the processing made of the audio, as the other chats show it. */
    private static void printTranscription(StringBuilder out, IItemReader item) {
        Metadata metadata = item != null ? item.getMetadata() : null;
        String transcription = metadata != null ? metadata.get(ExtraProperties.TRANSCRIPT_ATTR) : null;
        if (transcription == null)
            return;
        out.append("<span class=\"transcriptTitle\">")
                .append(escapeHtml(Messages.getString("ReportGenerator.TranscriptionTitle")));
        String confidence = metadata.get(ExtraProperties.CONFIDENCE_ATTR);
        if (confidence != null) {
            try {
                out.append(" [").append((int) (Float.parseFloat(confidence) * 100)).append("%]");
            } catch (NumberFormatException e) {
                // Shown without the score
            }
        }
        out.append(": </span><i>").append(format(transcription)).append("</i><br/>\n");
    }

    private static String stateNote(SignalAttachment.State state) {
        switch (state) {
            case ENCRYPTED: return text("Attachment.Encrypted");
            case NOT_DECRYPTED: return text("Attachment.NotDecrypted");
            case MISSING:   return text("Attachment.Missing");
            case NO_FILE:   return text("Attachment.NoFile");
            default:        return null;
        }
    }

    /**
     * The message replied to, as the WhatsApp report draws it: its author and Signal's copy
     * of its text, the thumbnail of quoted media on the right, linked to the original when
     * it is still in the conversation.
     */
    private static void printQuote(StringBuilder out, SignalMessage m) {
        SignalMessage original = m.getQuotedMessage();
        out.append("<div class=\"").append(m.isFromMe() ? "quoteTo" : "quoteFrom").append("\"");
        if (original != null)
            out.append(" onclick=\"goToAnchorId('").append(anchor(original)).append("');\"");
        out.append("><div class=\"quoteContent\"><div class=\"quoteMsg\"><span class=\"quoteUser\">")
                .append(escapeHtml(partyName(m.getQuoteAuthor()))).append("</span><br>");

        StringBuilder thumbs = new StringBuilder();
        for (SignalAttachment a : m.getAttachments()) {
            if (!a.isQuote())
                continue;
            // Signal keeps no thumbnail nor type for some quoted media, a voice message for
            // one: the original message, when still there, tells what it was
            boolean audio = a.isVoiceNote() || startsWith(a.getContentType(), "audio");
            boolean video = startsWith(a.getContentType(), "video");
            if (a.getContentType() == null && original != null) {
                for (SignalAttachment o : original.getAttachments()) {
                    if (!o.isQuote()) {
                        audio = o.isVoiceNote() || startsWith(o.getContentType(), "audio");
                        video = startsWith(o.getContentType(), "video");
                        break;
                    }
                }
            }
            byte[] thumb = a.getItem() != null && a.getState() == SignalAttachment.State.DECRYPTED ? a.getItem().getThumb()
                    : null;
            if (audio) {
                out.append("\uD83C\uDFA7 ");
            } else if (video) {
                out.append("\uD83D\uDCF9 ");
            } else if (thumb == null) {
                out.append("\uD83D\uDCCE ");
            }
            if (thumb != null && !audio)
                thumbs.append("<img class=\"quoteImg\" src=\"data:image/jpg;base64,")
                        .append(ChatUtil.encodeBase64(thumb)).append("\">");
        }
        out.append(format(m.getQuoteBody()));
        // Signal's quote_missing tells only what it knew when the reply arrived
        if (original == null)
            out.append("<br><span style=\"float:none\" class=\"recovered\"><div class=\"deletedIcon\"></div><i> ")
                    .append(escapeHtml(Messages.getString("WhatsAppReport.QuoteNotFound"))).append("</i></span>");
        out.append("</div>").append(thumbs).append("</div></div>\n");
    }

    /** Time, delivery state, reading and timer of a message. */
    private static void printTime(StringBuilder out, SignalMessage m) {
        out.append("<span class=\"time\">").append(formatDateTime(date(m)));
        SignalMessage.Status status = m.getStatus();
        if (status != null) {
            String icon;
            switch (status) {
                case PENDING:
                case FAILED: icon = "unsent"; break;
                case DELIVERED: icon = "delivered"; break;
                case READ:
                case VIEWED: icon = "viewed"; break;
                default: icon = "sent";
            }
            String name = status.name();
            out.append("<div class=\"").append(icon).append("\" title=\"")
                    .append(escapeHtml(text("Status." + name.charAt(0) + name.substring(1).toLowerCase(Locale.ROOT))))
                    .append("\"></div>");
        }
        out.append("</span>\n");
        if (status == SignalMessage.Status.FAILED)
            out.append("<br/><span class=\"recovered\">").append(escapeHtml(text("Status.Failed"))).append("</span>\n");
        if (Boolean.FALSE.equals(m.getRead()))
            out.append("<br/><span class=\"info\">").append(escapeHtml(text("Status.IncomingUnread"))).append("</span>\n");
        if (m.getExpiresIn() > 0)
            out.append("<br/><span class=\"info\">\u23F1 ")
                    .append(escapeHtml(text("Status.Timer", SignalEvents.duration((int) (m.getExpiresIn() / 1000)))))
                    .append("</span>\n");
    }

    /** Reactions, as the WhatsApp report shows them: the emojis, and who reacted on hover. */
    private static void printReactions(StringBuilder out, SignalMessage m) {
        if (m.getReactions().isEmpty())
            return;
        java.util.Set<String> emojis = new java.util.LinkedHashSet<>();
        StringBuilder details = new StringBuilder();
        for (SignalReaction r : m.getReactions()) {
            if (r.getEmoji() != null)
                emojis.add(r.getEmoji());
            if (details.length() > 0)
                details.append("<br>");
            details.append(escapeHtml(r.getEmoji())).append(' ')
                    .append(escapeHtml(partyName(r.getAuthor())));
            if (r.getDateSent() != null)
                details.append(" [").append(formatDateTime(r.getDateSent())).append("]");
        }
        out.append("<div class=\"reaction ").append(m.isFromMe() ? "to" : "from").append("\">");
        emojis.forEach(e -> out.append(escapeHtml(e)));
        if (m.getReactions().size() > emojis.size())
            out.append(m.getReactions().size());
        out.append("<span class=\"tt\">").append(details).append("</span></div><br>\n");
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        if (bytes < 1024 * 1024)
            return (bytes / 1024) + " KB";
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }

    private static boolean startsWith(String contentType, String prefix) {
        return contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith(prefix);
    }

    /** Escaped text, its line breaks kept. */
    private static String format(String s) {
        return s == null ? "" : escapeHtml(s.strip()).replace("\n", "<br>\n");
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
