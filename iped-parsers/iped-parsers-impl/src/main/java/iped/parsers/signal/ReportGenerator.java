package iped.parsers.signal;

import static j2html.TagCreator.a;
import static j2html.TagCreator.b;
import static j2html.TagCreator.br;
import static j2html.TagCreator.div;
import static j2html.TagCreator.each;
import static j2html.TagCreator.i;
import static j2html.TagCreator.img;
import static j2html.TagCreator.input;
import static j2html.TagCreator.rawHtml;
import static j2html.TagCreator.span;
import static j2html.TagCreator.table;
import static j2html.TagCreator.td;
import static j2html.TagCreator.th;
import static j2html.TagCreator.tr;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
import j2html.tags.DomContent;
import j2html.tags.Tag;
import j2html.tags.Text;
import j2html.tags.specialized.ATag;
import j2html.tags.specialized.DivTag;
import j2html.tags.specialized.SpanTag;
import j2html.tags.specialized.TableTag;

/**
 * The HTML of Signal's conversations, contacts and account. The blocks built from what the
 * device recorded (attachments, quotes, reactions, cards) are made with j2html, which
 * escapes text and attribute values; only text already escaped by {@link #format} is added
 * as raw HTML.
 */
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

    /** Id of the element of a message in the report, its row id (negative for calls). */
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
        DivTag card = div().withClass("info-card");
        if (avatar != null && avatar.length > 0)
            card.with(img().withClass("avatar").withSrc("data:image/jpg;base64," + Base64.getEncoder().encodeToString(avatar)));
        TableTag table = table().withClass("info-table");
        for (String[] row : rows) {
            if (row[1] != null && !row[1].isBlank())
                table.with(tr(th(row[0]), td(lines(row[1]))));
        }
        return card.with(table).render() + "\n";
    }

    /** Text on several lines, escaped. */
    private static DomContent lines(String s) {
        return rawHtml(escapeHtml(s).replace("\n", "<br/>"));
    }

    /** A text node: escaped when rendered. */
    private static DomContent plain(String s) {
        return new Text(s != null ? s : "");
    }

    /** Appends a block, on a line of its own as the rest of the report. */
    private static void append(StringBuilder out, DomContent... content) {
        for (DomContent c : content)
            if (c != null)
                out.append(c.render());
        out.append('\n');
    }

    private static String yesNo(boolean value) {
        return text(value ? "Yes" : "No");
    }

    /** The page of a contact: names, identifiers and what Signal records about it. */
    public byte[] generateContactHtml(SignalContact c) {
        List<String[]> rows = new ArrayList<>();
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
        List<String[]> rows = new ArrayList<>();
        if (self != null) {
            rows.add(new String[] { text("Contact.Name"), self.getDisplayName() });
            rows.add(new String[] { text("Contact.About"), self.getAbout() });
        }
        for (String[] value : account.reportedValues())
            rows.add(new String[] { text(value[0]), value[1] });
        return page("Signal Account - " + name, infoCard(self != null ? self.getAvatar() : null, rows));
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
        return generateChatFragment(chat, 0, Integer.MAX_VALUE, 0, new HashMap<>()).getHtml();
    }

    /**
     * Renders the conversation from {@code firstMessage} on, stopping once the report
     * reaches {@code minSplitSize}, so that a long conversation becomes several items
     * instead of a single huge one. Holds no state between calls: the caller walks the
     * conversation through {@link Fragment#getNextMessage()}, and keeps in
     * {@code fragmentOfMessage} the number of the fragment each message was written to, by
     * its anchor, so that a reply tells where the message it quotes is.
     */
    public Fragment generateChatFragment(SignalChat chat, int firstMessage, int minSplitSize, int fragmentNum,
            Map<String, Integer> fragmentOfMessage) {
        StringBuilder out = new StringBuilder(4096);
        printMessageFileHeader(out, chat);

        List<SignalMessage> all = chat.getMessages();
        int current = firstMessage;
        // A fragment must not end on a tail of system messages, which are not indexed
        int lastIndexable = lastIndexableMessage(all);

        // Only for a conversation that actually holds messages: a thread that was created
        // and never used is inactive too, and saying it was removed would be wrong
        if (!chat.isListed() && !all.isEmpty())
            append(out, div(div(text("ChatNotListed")).withClass("recoveredChat")).withClass("line"));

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
            fragmentOfMessage.put(anchor(m), fragmentNum);
            printMessage(out, m, chat, fragmentOfMessage);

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

    /**
     * The notice chat.js opens, as when a quoted message is in another fragment: the
     * same block the template of the other chat reports has.
     */
    private static final String MODAL_ALERT = "<div class=\"modal\" id=\"modal-alert\">\n"
            + "<div class=\"modal-overlay\" tabindex=\"-1\">\n"
            + "<div class=\"modal-container\">\n"
            + "<div class=\"modal-header\">\n"
            + "<h2 class=\"modal-title\" id=\"modal-alert-title\"></h2>\n"
            + "</div><div class=\"modal-text\">\n"
            + "<p id=\"modal-alert-content\"></p>\n"
            + "</div><div class=\"modal-buttons\">\n"
            + "<button class=\"modal-button\" id=\"modal-button-primary\""
            + " onclick=\"document.getElementById('modal-alert').style.display = 'none';\"></button>\n"
            + "<button class=\"modal-button\" id=\"modal-button-secondary\" onclick=\"\"></button>"
            + "</div></div></div></div>\n";

    private static void printMessageFileFooter(StringBuilder out) {
        // Shown by chat.js when a quoted message is in another fragment
        out.append("<input type=\"hidden\" id=\"fragMessageChat\" value=\"")
                .append(escapeHtml(Messages.getString("WhatsAppReport.ChatFragment"))).append("\">")
                .append("<input type=\"hidden\" id=\"fragMessageId\" value=\"")
                .append(escapeHtml(Messages.getString("WhatsAppReport.ReferenceId"))).append("\">")
                .append("<input type=\"hidden\" id=\"fragMessageClose\" value=\"")
                .append(escapeHtml(Messages.getString("WhatsAppReport.Close"))).append("\">\n")
                .append("\t<br /><br /><br />\n").append(MODAL_ALERT)
                .append("</div>\n<div id=\"lastmsg\">&nbsp;</div>\n")
                .append("<script type=\"text/javascript\">\n").append(CHAT_JS).append("\n</script>\n")
                .append("</body>\n</html>");
    }

    private static void printDateLine(StringBuilder out, String text) {
        append(out, div(div(text).withClass("date")).withClass("line"));
    }

    /** Details of a group, shown at the top of its conversation. */
    private static void printGroupInfo(StringBuilder out, SignalChat chat) {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[] { text("Group.Info.Description"), chat.getGroupDescription() });
        if (chat.getGroupCreatedOnDevice() != null)
            rows.add(new String[] { text("Group.Info.CreatedOnDevice"), formatDateTime(chat.getGroupCreatedOnDevice()) });
        List<String> members = new ArrayList<>();
        for (SignalContact member : chat.getParticipants()) {
            boolean admin = chat.getAdmins().stream().anyMatch(a -> a.getId() == member.getId());
            members.add(member.getFullId() + (admin ? " (" + text("Group.Info.Admin") + ")" : ""));
        }
        rows.add(new String[] { text("Group.Info.Members"), String.join("\n", members) });
        rows.add(new String[] { text("Group.Info.Invited"), String.join("\n", chat.getInvited()) });
        rows.add(new String[] { text("Group.Info.Requesting"), String.join("\n", chat.getRequesting()) });
        TableTag table = table().withClass("contact-table");
        for (String[] row : rows)
            if (row[1] != null && !row[1].isBlank())
                table.with(tr(td(row[0]), td(rawHtml(format(row[1])))));
        append(out, div(div(table).withClass("groupinfo")).withClass("line"));
    }

    /** One message: its frame, as the UFED, WhatsApp and Telegram reports draw it. */
    private static void printMessage(StringBuilder out, SignalMessage m, SignalChat chat,
            Map<String, Integer> fragmentOfMessage) {
        boolean outgoing = m.isFromMe();
        boolean system = m.getMessageType() == SignalMessage.MessageType.SYSTEM;
        boolean call = SignalParser.isCall(m);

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
                    : "<div class=\"bbls\"><div class=\"specialmessage from\">\n");
            // The character, not an HTML entity: EmojiUtil replaces it by an image, as the
            // fonts of the viewer may have no glyph for it
            append(out, span(senderName(m, chat)).withClass("name_call"), br(),
                    plain("\uD83D\uDCDE " + (m.getCallDetail() != null ? m.getCallDetail() : "")), br());
            if (m.getCallDeletedAt() != null)
                append(out, info(text("Call.DeletedFromHistory", formatDateTime(m.getCallDeletedAt()))), br());
            printTime(out, m);
            out.append("</div></div></div>\n");
            return;
        }

        out.append(outgoing ? "<div class=\"bbr\"><div class=\"outgoing to\">\n"
                : "<div class=\"bbl\"><div class=\"incoming from\">\n");
        // The sender of every message, as the UFED, WhatsApp and Telegram reports show it
        append(out, span(senderName(m, chat)).withClass("name"), br());
        if (m.isStory())
            append(out, label(text("Story.Label")), br());
        else if (m.isStoryReply()) {
            SignalMessage story = m.getRepliedStory();
            boolean body = story != null && story.getBody() != null && !story.getBody().isBlank();
            append(out, label(text("Story.Reply") + (body ? ": " + story.getBody() : "")), br());
        }
        if (m.isEarlierRevision())
            append(out, label(text("Message.EarlierRevision")), br());
        else if (m.isScheduled())
            append(out, label(text("Message.Scheduled")), br());
        if (m.isReply())
            printQuote(out, m, fragmentOfMessage);

        printMessageContent(out, m);

        printTime(out, m);
        out.append("</div></div></div>\n");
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

    /** What is said about a message above it, as a forward is in the other chats. */
    private static SpanTag label(String text) {
        return span(text).withClass("fwd");
    }

    /** Details in a smaller type, as the state of an attachment. */
    private static SpanTag info(String text) {
        return span(text).withClass("info");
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
            append(out, i(i().withClass("deletedIcon"), plain(" " + deleted)), br());
        }
        if (m.isViewOnce() && m.getBody() == null && m.getAttachments().isEmpty())
            append(out, i(text("Message.ViewOnce")), br());

        for (SignalAttachment a : m.getAttachments())
            if (!a.isQuote())
                append(out, attachment(a));

        if (!m.getSharedContacts().isEmpty())
            append(out, div(b(Messages.getString("UfedChatParser.SharedContact.Title")), br(),
                    each(m.getSharedContacts(), contact -> table(tr(td(contact))).withClass("contact-table"))));

        if (m.getBody() != null && !m.getBody().isBlank())
            append(out, rawHtml(format(m.getBody())), br());
        else if (m.getAttachments().isEmpty() && m.getSharedContacts().isEmpty() && !m.isRemoteDeleted()
                && !m.isViewOnce())
            append(out, i(text("Message.Empty")), br());
    }

    /** An attachment: the decrypted file linked and playable, or what is known of it. */
    private static DomContent attachment(SignalAttachment att) {
        IItemReader item = att.getItem();
        boolean decrypted = att.getState() == SignalAttachment.State.DECRYPTED;
        String contentType = att.getContentType() != null ? att.getContentType().toLowerCase(Locale.ROOT) : "";
        byte[] thumb = item != null && decrypted ? item.getThumb() : null;
        // Without the media itself, the thumbnail Signal keeps apart from it
        IItemReader thumbnailItem = att.getThumbnailItem();
        if (thumb == null && thumbnailItem != null)
            thumb = thumbnailItem.getThumb();

        String hash = item != null ? item.getHash() : null;
        boolean link = hash != null;
        String exportPath = link && decrypted ? Util.getExportPath(item) : null;
        String source = link && decrypted ? Util.getSourceFileIfExists(item).orElse("") : null;

        DomContent media;
        boolean audio = att.isVoiceNote() || contentType.startsWith("audio");
        if (audio) {
            // As the WhatsApp report: the title, the player and its transcription below
            media = each(span(Messages.getString("UfedChatParser.AudioMessageTitle")), br(),
                    playable(div().withClasses("audioImg", exportPath != null ? "iped-audio" : null).withTitle("Audio"),
                            exportPath, source));
        } else if (contentType.startsWith("video")) {
            String player = exportPath != null ? "iped-video" : null;
            media = each(plain(Messages.getString("UfedChatParser.VideoMessageTitle")), br(), thumb != null
                    ? each(playable(img().withClasses("thumb", player).withSrc(jpg(thumb)).withTitle("Video"), exportPath,
                            source), br())
                    : playable(div().withClasses("videoImg", player).withTitle("Video"), exportPath, source));
        } else if (thumb != null) {
            media = each(img().withClass("thumb").withSrc(jpg(thumb)).withTitle(att.getLabel() != null ? att.getLabel() : ""),
                    br());
        } else if (contentType.startsWith("image") || att.isSticker()) {
            media = div().withClass("imageImg").withTitle("Image");
        } else {
            media = div().withClass("attachImg").withTitle("Doc");
        }
        if (link) {
            String query = BasicProps.HASH + ":" + hash;
            ATag open = a(media).attr("onclick", "app.open('" + query + "')");
            if (item.getMediaType() != null)
                open.withHref(Util.getReportHref(item));
            media = each(input().withClass("check").withType("checkbox").attr("onclick", "app.check('" + query + "',this.checked)")
                    .withName(hash), open);
        }

        // Name, type and size, and why the file is not shown when it is not. A voice note
        // that plays has nothing to add, as in the WhatsApp report
        StringBuilder info = new StringBuilder();
        boolean playsAlone = audio && exportPath != null && (att.getFileName() == null || att.getFileName().isBlank());
        if (att.getFileName() != null && !att.getFileName().isBlank())
            info.append(att.getFileName().strip());
        else if (att.isSticker())
            info.append("Sticker");
        if (att.getContentType() != null)
            info.append(info.length() > 0 ? " - " : "").append(att.getContentType());
        if (att.getDataSize() > 0)
            info.append(", ").append(formatSize(att.getDataSize()));
        String note = stateNote(att.getState());
        if (note != null)
            info.append(" - ").append(note);
        boolean caption = att.getCaption() != null && !att.getCaption().isBlank();
        return each(media,
                transcription(item),
                // On its own line: the media above already ends one
                info.length() > 0 && !playsAlone ? each(info(info.toString()), br()) : null,
                caption ? each(rawHtml(format(att.getCaption())), br()) : null);
    }

    /** Media the viewer plays from the exported file, when there is one. */
    private static <T extends Tag<T>> T playable(T tag, String exportPath, String source) {
        return tag.withCondData(exportPath != null, "src1", exportPath).withCondData(exportPath != null, "src2", source);
    }

    private static String jpg(byte[] image) {
        return "data:image/jpg;base64," + ChatUtil.encodeBase64(image);
    }

    /** The transcription the processing made of the audio, as the other chats show it. */
    private static DomContent transcription(IItemReader item) {
        Metadata metadata = item != null ? item.getMetadata() : null;
        String transcription = metadata != null ? metadata.get(ExtraProperties.TRANSCRIPT_ATTR) : null;
        if (transcription == null)
            return null;
        StringBuilder title = new StringBuilder(Messages.getString("ReportGenerator.TranscriptionTitle"));
        String confidence = metadata.get(ExtraProperties.CONFIDENCE_ATTR);
        if (confidence != null) {
            try {
                title.append(" [").append((int) (Float.parseFloat(confidence) * 100)).append("%]");
            } catch (NumberFormatException e) {
                // Shown without the score
            }
        }
        return each(span(title.append(": ").toString()).withClass("transcriptTitle"), i(rawHtml(format(transcription))),
                br());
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
    private static void printQuote(StringBuilder out, SignalMessage m, Map<String, Integer> fragmentOfMessage) {
        SignalMessage original = m.getQuotedMessage();
        DivTag text = div(span(partyName(m.getQuoteAuthor())).withClass("quoteUser"), br()).withClass("quoteMsg");
        List<DomContent> thumbs = new ArrayList<>();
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
                text.with(plain("\uD83C\uDFA7 "));
            } else if (video) {
                text.with(plain("\uD83D\uDCF9 "));
            } else if (thumb == null) {
                text.with(plain("\uD83D\uDCCE "));
            }
            if (thumb != null && !audio)
                thumbs.add(img().withClass("quoteImg").withSrc(jpg(thumb)));
        }
        text.with(rawHtml(format(m.getQuoteBody())));
        // Signal's quote_missing tells only what it knew when the reply arrived
        if (original == null)
            text.with(br(), span(i().withClass("deletedIcon"), i(" " + Messages.getString("WhatsAppReport.QuoteNotFound")))
                    .withStyle("float:none").withClass("recovered"));
        DivTag quote = div(div(text).with(thumbs).withClass("quoteContent")).withClass(m.isFromMe() ? "quoteTo" : "quoteFrom");
        if (original != null) {
            // The fragment of the original, for chat.js to name when it is not in this one
            String id = anchor(original);
            quote.attr("onclick", "goToAnchorId('" + id + "'," + fragmentOfMessage.getOrDefault(id, -1) + ");");
        }
        append(out, quote);
    }

    /** Time, delivery state, reading and timer of a message. */
    private static void printTime(StringBuilder out, SignalMessage m) {
        SpanTag time = span(formatDateTime(date(m))).withClass("time");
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
            time.with(i().withClass(icon)
                    .withTitle(text("Status." + name.charAt(0) + name.substring(1).toLowerCase(Locale.ROOT))));
        }
        if (m.getEditDate() != null) {
            // As the WhatsApp report tells an edit
            time.with(br(), plain(Messages.getString("WhatsAppReport.EditedOn") + " " + formatDateTime(m.getEditDate())));
            if (status != null)
                time.with(div().withClass("edit"));
        }
        append(out, time);
        if (status == SignalMessage.Status.FAILED)
            append(out, br(), span(text("Status.Failed")).withClass("recovered"));
        if (Boolean.FALSE.equals(m.getRead()))
            append(out, br(), info(text("Status.IncomingUnread")));
        if (m.getExpiresIn() > 0)
            append(out, br(), info("\u23F1 " + text("Status.Timer", SignalEvents.duration((int) (m.getExpiresIn() / 1000)))));
        printPreviousVersions(out, m);
    }

    /** What an edited message said before, one box per revision, as Signal's edit history lists them. */
    private static void printPreviousVersions(StringBuilder out, SignalMessage m) {
        if (m.getPreviousVersions().isEmpty())
            return;
        DivTag versions = div(span(text("Message.PreviousVersions")).withClass("previousVersionsTitle"))
                .withClass("previousVersions");
        int number = 1;
        for (SignalMessage previous : m.getPreviousVersions()) {
            String body = previous.getBody();
            SpanTag content;
            if (body != null && !body.isBlank()) {
                content = span(rawHtml(format(body)));
            } else {
                // A version with no text had what the message carries besides it, as a
                // photo that got its caption in an edit
                List<String> carried = new ArrayList<>();
                for (SignalAttachment a : previous.getAttachments())
                    if (!a.isQuote())
                        carried.add(a.getLabel());
                carried.addAll(previous.getSharedContacts());
                content = span(i(carried.isEmpty() ? text("Message.Empty") : String.join(", ", carried)));
            }
            if (date(previous) != null)
                content.with(span(formatDateTime(date(previous))).withClass("time"));
            versions.with(div(span(Integer.toString(number++)).withClass("previousVersionNumber"), content)
                    .withClass("previousVersion"));
        }
        append(out, versions);
    }

    /** Reactions, as the WhatsApp report shows them: the emojis, and who reacted on hover. */
    private static void printReactions(StringBuilder out, SignalMessage m) {
        if (m.getReactions().isEmpty())
            return;
        Set<String> emojis = new LinkedHashSet<>();
        SpanTag details = span().withClass("tt");
        boolean first = true;
        for (SignalReaction r : m.getReactions()) {
            if (r.getEmoji() != null)
                emojis.add(r.getEmoji());
            String who = (r.getEmoji() != null ? r.getEmoji() : "") + " " + partyName(r.getAuthor())
                    + (r.getDateSent() != null ? " [" + formatDateTime(r.getDateSent()) + "]" : "");
            if (!first)
                details.with(br());
            details.with(plain(who));
            first = false;
        }
        DivTag reaction = div().withClasses("reaction", m.isFromMe() ? "to" : "from");
        emojis.forEach(e -> reaction.with(plain(e)));
        if (m.getReactions().size() > emojis.size())
            reaction.with(plain(Integer.toString(m.getReactions().size())));
        append(out, reaction.with(details), br());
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
