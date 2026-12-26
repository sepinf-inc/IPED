package iped.parsers.signal;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import iped.data.IItemReader;

/**
 * The view of a message item: the message as read from the database, in JSON, as the
 * UFED message items show theirs. Built field by field, since the model links to other
 * messages and to case items that must not be serialized whole.
 */
final class SignalMessageJson {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private SignalMessageJson() {
    }

    /** An HTML page holding the JSON of the message. */
    static byte[] html(SignalChat chat, SignalMessage m) {
        String json = GSON.toJson(toJson(chat, m));
        String html = "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"></head><body><pre>"
                + json.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</pre></body></html>";
        return html.getBytes(StandardCharsets.UTF_8);
    }

    /** An HTML page holding the JSON of one attachment of a message. */
    static byte[] html(SignalChat chat, SignalMessage m, SignalAttachment a) {
        JsonObject o = toJson(a);
        o.addProperty("conversation", chat.getTitle());
        o.addProperty(m.getId() >= 0 ? "messageId" : "callId", Math.abs(m.getId()));
        add(o, "dateSent", m.getDateSent());
        add(o, "sender", m.getSender());
        String json = GSON.toJson(o);
        String html = "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"></head><body><pre>"
                + json.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</pre></body></html>";
        return html.getBytes(StandardCharsets.UTF_8);
    }

    static JsonObject toJson(SignalChat chat, SignalMessage m) {
        JsonObject o = new JsonObject();
        // Negative ids are rows of the call table
        if (m.getId() >= 0)
            o.addProperty("messageId", m.getId());
        else
            o.addProperty("callId", -m.getId());
        o.addProperty("conversation", chat.getTitle());
        o.addProperty("type", m.getMessageType().name());
        o.addProperty("fromMe", m.isFromMe());
        add(o, "sender", m.getSender());
        add(o, "dateSent", m.getDateSent());
        add(o, "dateReceived", m.getDateReceived());
        add(o, "body", m.getBody());
        add(o, "callDetail", m.getCallDetail());
        add(o, "callDeletedFromHistory", m.getCallDeletedAt());
        add(o, "event", m.getSystemDetail());
        if (m.getStatus() != null)
            o.addProperty("status", m.getStatus().name());
        if (m.getRead() != null)
            o.addProperty("readByOwner", m.getRead());
        if (m.getExpiresIn() > 0)
            o.addProperty("disappearingTimerSeconds", m.getExpiresIn() / 1000);
        if (m.isStory())
            o.addProperty("storyType", m.getStoryType());
        if (m.isStoryReply()) {
            o.addProperty("repliesToStoryId", m.getStoryReplyTo());
            if (m.getRepliedStory() != null)
                add(o, "repliedStoryBody", m.getRepliedStory().getBody());
        }
        if (m.isRemoteDeleted()) {
            o.addProperty("deleted", true);
            add(o, "deletedBy", m.getDeletedBy());
        }
        if (m.isViewOnce())
            o.addProperty("viewOnce", true);
        if (m.isEarlierRevision())
            o.addProperty("earlierRevisionOfEditedMessage", true);
        if (m.isEdited()) {
            o.addProperty("edited", true);
            add(o, "editDate", m.getEditDate());
            JsonArray versions = new JsonArray();
            for (SignalMessage previous : m.getPreviousVersions()) {
                JsonObject version = new JsonObject();
                version.addProperty("messageId", previous.getId());
                add(version, "dateSent", previous.getDateSent());
                add(version, "body", previous.getBody());
                versions.add(version);
            }
            if (versions.size() > 0)
                o.add("previousVersions", versions);
        }
        if (m.isScheduled())
            o.addProperty("scheduledNeverSent", true);
        if (m.isReply()) {
            JsonObject quote = new JsonObject();
            quote.addProperty("dateSent", ReportGenerator.formatDateTime(new Date(m.getQuoteId())));
            add(quote, "author", m.getQuoteAuthor());
            add(quote, "body", m.getQuoteBody());
            if (m.getQuotedMessage() != null)
                quote.addProperty("messageId", m.getQuotedMessage().getId());
            else
                quote.addProperty("originalNotFound", true);
            o.add("quote", quote);
        }
        if (!m.getAttachments().isEmpty()) {
            JsonArray list = new JsonArray();
            for (SignalAttachment a : m.getAttachments())
                list.add(toJson(a));
            o.add("attachments", list);
        }
        if (!m.getReactions().isEmpty()) {
            JsonArray list = new JsonArray();
            for (SignalReaction r : m.getReactions()) {
                JsonObject reaction = new JsonObject();
                add(reaction, "emoji", r.getEmoji());
                add(reaction, "author", r.getAuthor());
                add(reaction, "date", r.getDateSent());
                list.add(reaction);
            }
            o.add("reactions", list);
        }
        if (!m.getSharedContacts().isEmpty()) {
            JsonArray list = new JsonArray();
            m.getSharedContacts().forEach(list::add);
            o.add("sharedContacts", list);
        }
        return o;
    }

    private static JsonObject toJson(SignalAttachment a) {
        JsonObject o = new JsonObject();
        o.addProperty("attachmentId", a.getId());
        add(o, "contentType", a.getContentType());
        add(o, "fileName", a.getFileName());
        if (a.getDataSize() > 0)
            o.addProperty("size", a.getDataSize());
        add(o, "storedFile", a.getStoredFileName());
        add(o, "thumbnailFile", a.getStoredThumbnailName());
        o.addProperty("state", a.getState().name());
        add(o, "sha256", a.getDataHashEnd() != null ? a.getDataHashEnd() : a.getDataHashStart());
        add(o, "caption", a.getCaption());
        if (a.isVoiceNote())
            o.addProperty("voiceNote", true);
        if (a.isSticker())
            o.addProperty("sticker", true);
        if (a.isQuote())
            o.addProperty("quotedMedia", true);
        IItemReader item = a.getItem();
        if (item != null) {
            add(o, "caseItem", item.getPath());
            add(o, "caseItemHash", item.getHash());
        }
        return o;
    }

    private static void add(JsonObject o, String name, String value) {
        if (value != null && !value.isEmpty())
            o.addProperty(name, value);
    }

    private static void add(JsonObject o, String name, Date value) {
        if (value != null)
            o.addProperty(name, ReportGenerator.formatDateTime(value));
    }

    private static void add(JsonObject o, String name, SignalContact c) {
        if (c == null)
            return;
        JsonObject contact = new JsonObject();
        contact.addProperty("recipientId", c.getId());
        add(contact, "name", c.getDisplayName());
        add(contact, "phone", c.getPhone());
        add(contact, "aci", c.getAci());
        add(contact, "username", c.getUsername());
        add(contact, "groupId", c.getGroupId());
        o.add(name, contact);
    }
}
