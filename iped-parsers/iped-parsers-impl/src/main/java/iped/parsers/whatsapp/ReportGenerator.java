package iped.parsers.whatsapp;

import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringSubstitutor;
import org.apache.commons.text.lookup.StringLookup;

import iped.data.IItemReader;
import iped.parsers.util.ChatUtil;
import iped.parsers.util.Messages;
import iped.parsers.vcard.VCardParser;
import iped.parsers.whatsapp.Message.MessageType;
import iped.properties.ExtraProperties;
import iped.utils.EmojiUtil;
import iped.utils.LocalizedFormat;
import iped.utils.SimpleHTMLEncoder;

/**
 *
 * @author Fabio Melo Pfeifer <pfeifer.fmp@pf.gov.br>
 */
public class ReportGenerator {

    private int minChatSplitSize = 6000000;

    private final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd"); //$NON-NLS-1$
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss XXX"); //$NON-NLS-1$
    private static final String template = ChatUtil.readResourceAsString("chat-html-template.txt");
    private static final String css = ChatUtil.readResourceAsString("css/chat.css");
    private static final String js = ChatUtil.readResourceAsString("js/chat.js");
    private boolean firstFragment = true;
    private int currentMsg = 0;
    private static final String delIcon = "<i class=\"em del\"></i>";
    private static final String lockIcon = "<i class=\"em lock\"></i>";
    private static final String locationIcon = "<i class=\"em location\"></i>";
    private static final String forwardedIcon = "<i class=\"em fwd\"></i>";
    private static final String viewOnceIcon = "<i class=\"em vo\"></i>";

    public ReportGenerator() {
    }

    public int getNextMsgNum() {
        return currentMsg;
    }

    public void setMinChatSplitSize(int minChatSplitSize) {
        this.minChatSplitSize = minChatSplitSize;
    }

    public byte[] generateContactHtml(WAContact contact) throws UnsupportedEncodingException {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, "UTF-8")); //$NON-NLS-1$

        out.println("<!DOCTYPE html>\n" //$NON-NLS-1$
                + "<html>\n" //$NON-NLS-1$
                + "<head>\n" //$NON-NLS-1$
                + " <title>" + format(contact.getId()) + "</title>\n" //$NON-NLS-1$ //$NON-NLS-2$
                + " <meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\">\n" //$NON-NLS-1$
                + "<style>\n" //$NON-NLS-1$
                + "</style>\n" //$NON-NLS-1$
                + "</head>\n" //$NON-NLS-1$
                + "<body>\n"); //$NON-NLS-1$

        if (contact.getAvatar() != null) {
            out.println("<img src=\"data:image/jpg;base64," + ChatUtil.encodeBase64(contact.getAvatar())
                    + "\" width=\"112\"><br>");
        }
        out.println(Messages.getString("WhatsAppReport.ContactID") + " " + format(contact.getId()));
        out.println("<br>" + Messages.getString("WhatsAppReport.DisplayName") + " " + format(contact.getDisplayName()));
        out.println("<br>" + Messages.getString("WhatsAppReport.WAName") + " " + format(contact.getWaName()));
        out.println("<br>" + Messages.getString("WhatsAppReport.GivenName") + " " + format(contact.getGivenName()));
        out.println("<br>" + Messages.getString("WhatsAppReport.NickName") + " " + format(contact.getNickName()));
        out.println("<br>" + Messages.getString("WhatsAppReport.SortName") + " " + format(contact.getSortName()));
        out.println("<br>" + Messages.getString("WhatsAppReport.Status") + " " + format(contact.getStatus()));
        if (contact.getUsername() != null) {
            out.println("<br>" + Messages.getString("WhatsAppReport.Username") + " " + format("@" + contact.getUsername()));
        }
        if (contact.isDeleted()) {
            out.println("<br><i>" + Messages.getString("WhatsAppReport.ContactDeleted") + "</i>");
        }

        out.println("</body>\n</html>");

        out.flush();
        out.close();

        return EmojiUtil.replaceByImages(bout.toByteArray());
    }

    public byte[] generateAccountHtml(WAAccount account) throws UnsupportedEncodingException {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, "UTF-8")); //$NON-NLS-1$

        out.println("<!DOCTYPE html>\n" //$NON-NLS-1$
                + "<html>\n" //$NON-NLS-1$
                + "<head>\n" //$NON-NLS-1$
                + " <title>" + format(account.getId()) + "</title>\n" //$NON-NLS-1$ //$NON-NLS-2$
                + " <meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\">\n" //$NON-NLS-1$
                + "<style>\n" //$NON-NLS-1$
                + "</style>\n" //$NON-NLS-1$
                + "</head>\n" //$NON-NLS-1$
                + "<body>\n"); //$NON-NLS-1$

        if (account.getAvatar() != null)
            out.println("<img src=\"data:image/jpg;base64," + ChatUtil.encodeBase64(account.getAvatar()) //$NON-NLS-1$
                    + "\" width=\"112\"><br>"); //$NON-NLS-1$
        out.println(Messages.getString("WhatsAppReport.AccountID") + " " + format(account.getId()));
        out.println("<br>" + Messages.getString("WhatsAppReport.WAName") + " " + format(account.getWaName()));
        out.println("<br>" + Messages.getString("WhatsAppReport.Status") + " " + format(account.getStatus()));
        if (account.getUsername() != null) {
            out.println("<br>" + Messages.getString("WhatsAppReport.Username") + " " + format("@" + account.getUsername()));
        }

        out.println("</body>\n</html>"); //$NON-NLS-1$

        out.flush();
        out.close();

        return EmojiUtil.replaceByImages(bout.toByteArray());
    }

    private static final String format(String s) {
        if (s == null || s.trim().isEmpty())
            return "-";

        String ret = SimpleHTMLEncoder.htmlEncode(s.trim());

        // Limit the number of consecutive line breaks to 2
        ret = ret.replaceAll("(\\r?\\n){3,}", "\n\n");

        // Keep line breaks present in the content, converting to an HTML <br>
        ret = ret.replaceAll("\n", "<br>\n");

        // Apply Bold, Italic, Strikethrough and Monospaced styles
        ret = convertWhatsAppTagsToHTML(ret);

        return ret;
    }

    private static final String[] tagsWA = { "```", "*", "_", "~" };
    private static final String[] tagsHTML = { "tt", "b", "i", "s" };

    public static final String convertWhatsAppTagsToHTML(String s) {
        int start = 0;
        while (start < s.length()) {
            int min = s.length();
            int idx = -1;
            for (int i = 0; i < tagsWA.length; i++) {
                int p0 = s.indexOf(tagsWA[i], start);
                if (p0 >= 0 && p0 < min) {
                    min = p0;
                    idx = i;
                }
            }
            if (idx == -1) {
                break;
            }
            start = min;
            String ta = tagsWA[idx];
            int p1 = s.indexOf(ta, start + ta.length());
            if (p1 >= 0) {
                String sub = s.substring(start + ta.length(), p1);
                if (!sub.isBlank()) {
                    String th = tagsHTML[idx];
                    StringBuilder sb = new StringBuilder();
                    sb.append(s, 0, start);
                    sb.append('<');
                    sb.append(th);
                    sb.append('>');
                    if (idx == 0) {
                        // Monospaced -> no internal formatting
                        sb.append(sub);
                    } else {
                        sb.append(convertWhatsAppTagsToHTML(sub));
                    }
                    sb.append("</");
                    sb.append(th);
                    sb.append('>');
                    sb.append(convertWhatsAppTagsToHTML(s.substring(p1 + ta.length())));
                    return sb.toString();
                }
            }
            start += ta.length();
        }
        return s;
    }

    public byte[] generateNextChatHtml(Chat c, WAContactsDirectory contactsDirectory, WAAccount account, int frag,
            Map<String, Integer> fragFromId) {

        if ((!firstFragment && currentMsg == 0) || (currentMsg > 0 && currentMsg == c.getMessages().size()))
            return null;

        firstFragment = false;

        ByteArrayOutputStream chatBytes = new ByteArrayOutputStream();
        PrintWriter printWriter = new PrintWriter(new OutputStreamWriter(chatBytes, StandardCharsets.UTF_8)); // $NON-NLS-1$

        printMessageFile(printWriter, c.getTitle(), c.getPrintId(), c.getRemote().getAvatar(), c.isDeleted(),
                c.isBroadcast(), () -> {
                    ByteArrayOutputStream bout = new ByteArrayOutputStream();
            PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, StandardCharsets.UTF_8)); // $NON-NLS-1$
            if (c.getRecoveredFrom() != null) {
                out.println("<div class=\"line\"><div class=\"date\">" //$NON-NLS-1$
                        + Messages.getString("WhatsAppReport.RecoveredFrom") + " " + format(c.getRecoveredFrom())
                        + "</div></div>");
            }
            if (currentMsg == 0)
                printGroupInfo(out, c, contactsDirectory, account);
            else
                out.println("<div class=\"line\"><div class=\"date\">" //$NON-NLS-1$
                        + Messages.getString("ChatReport.ChatContinuation") + "</div></div>"); //$NON-NLS-1$ //$NON-NLS-2$

            String lastDate = null;
            while (currentMsg < c.getMessages().size()) {
                Message m = c.getMessages().get(currentMsg++);
                if (m.getMessageType() == MessageType.MESSAGE_ASSOCIATION || m.getMessageType() == MessageType.IGNORE_MESSAGE) {
                    // These messages are not visible on the app and don't contain any useful data
                    continue;
                }
                String thisDate = dateFormat.format(m.getTimeStamp());
                if (lastDate == null || !lastDate.equals(thisDate)) {
                    out.println("<div class=\"line\"><div class=\"date\">" //$NON-NLS-1$
                            + thisDate + "</div></div>"); //$NON-NLS-1$
                    lastDate = thisDate;
                }
                // the unique id, as calls and recovered deleted messages may reuse the id of a message
                fragFromId.put(m.getUniqueId(), frag);
                printMessage(out, m, c.isGroupOrChannelChat(), contactsDirectory, account, fragFromId);
                if (currentMsg != c.getMessages().size() && bout.size() >= minChatSplitSize) {
                    out.println("<div class=\"line\"><div class=\"date\">" //$NON-NLS-1$
                            + Messages.getString("ChatReport.ChatContinues") + "</div></div>"); //$NON-NLS-1$ //$NON-NLS-2$
                    break;
                }
            }
            out.println("<input type=\"hidden\" id=\"fragMessageChat\" value=\""
                    + Messages.getString("WhatsAppReport.ChatFragment") + "\">");
            out.println("<input type=\"hidden\" id=\"fragMessageId\" value=\""
                    + Messages.getString("WhatsAppReport.ReferenceId") + "\">");
            out.println("<input type=\"hidden\" id=\"fragMessageClose\" value=\""
                    + Messages.getString("WhatsAppReport.Close") + "\">");
            out.flush();
            return new String(bout.toByteArray(), StandardCharsets.UTF_8);
        });

        printWriter.flush();
        // Just return chatBytes.toByteArray() to disable image emojis (see #1655)
        return EmojiUtil.replaceByImages(chatBytes.toByteArray());
    }

    /**
     * Prints the admins and members listed in the database. Contacts found in the
     * messages but not in that list are shown apart, as they may have left the group.
     */
    private void printGroupInfo(PrintWriter out, Chat c, WAContactsDirectory contactsDirectory, WAAccount account) {
        Set<WAContact> listed = c.getListedGroupMembers();
        if (!c.isGroupChat() || listed.isEmpty()) {
            return;
        }
        Set<WAContact> others = new HashSet<>(c.getGroupMembers());
        others.removeAll(listed);

        out.println("<div class=\"line\"><div class=\"groupinfo\">");
        printGroupList(out, "WhatsAppReport.GroupAdmins", c.getGroupAdmins(), c, true, contactsDirectory, account);
        printGroupList(out, "WhatsAppReport.GroupMembers", listed, c, false, contactsDirectory, account);
        if (!others.isEmpty()) {
            printGroupList(out, "WhatsAppReport.GroupNotListed", others, c, false, contactsDirectory, account);
        }
        out.println("</div></div>");
    }

    private void printGroupList(PrintWriter out, String titleKey, Set<WAContact> people, Chat c, boolean open,
            WAContactsDirectory contactsDirectory, WAAccount account) {
        List<String> names = new ArrayList<>();
        for (WAContact contact : people) {
            boolean isOwner = isOwner(contact, account);
            String name = getBestContactName(isOwner, contact.getFullId(), contactsDirectory, account);
            if (isOwner && account != null && !account.isUnknown()) {
                name += " <b>[" + Messages.getString("WhatsAppReport.Owner") + "]</b>";
            }
            if (!open && (c.getGroupAdmins().contains(contact) || isOwner && c.isOwnerAdmin())) {
                name += " <b>[" + Messages.getString("WhatsAppReport.GroupAdmin") + "]</b>";
            }
            names.add(name);
        }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);

        out.println("<details" + (open ? " open" : "") + "><summary>" + Messages.getString(titleKey) + ": "
                + names.size() + "</summary>");
        for (String name : names) {
            out.println("<div>" + name + "</div>");
        }
        out.println("</details>");
    }

    private static boolean isOwner(WAContact contact, WAAccount account) {
        return contact instanceof WAAccount
                || account != null && !account.isUnknown() && contact.getFullId().equals(account.getFullId());
    }

    private synchronized void printMessage(PrintWriter out, Message message, boolean isGroupOrChannel,
            WAContactsDirectory contactsDirectory, WAAccount account, Map<String, Integer> fragFromId) {

        boolean isFrom = false;
        boolean isTo = false;
        boolean isFromSpecial = false;
        boolean isToSpecial = false;
        String bubbleFrom = "<div class=\"bbl\"><div class=\"incoming from\">";
        String bubbleTo = "<div class=\"bbr\"><div class=\"outgoing to\">";
        String bubbleFromSpecial = "<div class=\"bbls\"><div class=\"specialmessage from\">";
        String bubbleToSpecial = "<div class=\"bbrs\"><div class=\"specialmessage to\">";

        out.println("<div class=\"line\" id=\"" + message.getUniqueId() + "\">"); //$NON-NLS-1$
        String name = getBestContactName(message, contactsDirectory, account);

        switch (message.getMessageType()) {
            case UNKNOWN_MESSAGE:
                out.println("<div class=\"systemmessage\">");
                out.println("<i>" + Messages.getString("WhatsAppReport.UnknownMessage") + " [ID: " + message.getId()
                        + "]</i>");
                break;
            case AI_RECEIVE_MESSAGES:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.AIReceiveMessages"));
                break;
            case AI_THIRD_PARTY:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.AIThirdParty"));
                break;
            case OFFERS_ANNOUNCEMENTS:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.OffersAnnouncements"));
                break;
            case CHAT_STARTED_FROM_AD:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.ChatStartedFromAd"));
                break;
            case ENCRYPTION_KEY_CHANGED:
                out.println("<div class=\"systemmessage\">");
                out.print(lockIcon);
                out.println(Messages.getString("WhatsAppReport.SecurityChanged"));
                break;
            case SENDER_IN_CONTACTS:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.SenderInContacts"));
                break;
            case SENDER_ADDED_TO_CONTACTS:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.SenderAddedToContacts"));
                break;
            case EPHEMERAL_CHANGED:
            case EPHEMERAL_DEFAULT:
            case EPHEMERAL_DURATION_CHANGED:
                out.println("<div class=\"systemmessage\">");
                out.print(name + " ");
                int seconds = message.getDuration();
                if (seconds == 0) {
                    out.print(Messages.getString("WhatsAppReport.EphemeralOff"));
                } else {
                    int days = seconds / 86400;
                    String duration = days > 1 ? days + " " + Messages.getString("WhatsAppReport.Days")
                            : seconds / 3600 + " " + Messages.getString("WhatsAppReport.Hours");
                    if (message.getMessageType() == MessageType.EPHEMERAL_CHANGED) {
                        out.print(Messages.getString("WhatsAppReport.EphemeralOn"));
                    } else if (message.getMessageType() == MessageType.EPHEMERAL_DEFAULT) {
                        out.print(Messages.getString("WhatsAppReport.EphemeralDefault"));
                    } else {
                        out.print(Messages.getString("WhatsAppReport.EphemeralDurationChanged"));
                    }
                    out.println(" " + duration + ".");
                }
                break;
            case EPHEMERAL_SAVE:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.EphemeralSave") + "<br>");
                break;
            case BLOCKED_CONTACT:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.BlockedContact") + "<br>"); //$NON-NLS-1$
                break;
            case UNBLOCKED_CONTACT:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.UnblockedContact") + "<br>"); //$NON-NLS-1$
                break;
            case BUSINESS_CHAT:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.ChatBusiness") + "<br>"); //$NON-NLS-1$
                break;
            case BUSINESS_OFFICIAL:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.ChatBusinessOfficial") + "<br>");
                break;
            case BUSINESS_CHANGED_NAME:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.BusinessChangedName") + "<br>");
                break;
            case STANDARD_CHAT:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.ChatStandard") + "<br>");
                break;
            case BUSINESS_META_SECURE_SERVICE:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.BusinessSecureService") + "<br>"); //$NON-NLS-1$
                break;
            case BUSINESS_TO_STANDARD:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.BusinessToStandard") + "<br>"); //$NON-NLS-1$
                break;
            case MESSAGES_ENCRYPTED:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.print(lockIcon);
                out.println(Messages.getString("WhatsAppReport.ChatEncrypted") + "<br>"); //$NON-NLS-1$
                break;
            case MESSAGES_NOW_ENCRYPTED:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.print(lockIcon);
                if (isGroupOrChannel) {
                    out.println(Messages.getString("WhatsAppReport.GroupNowEncrypted") + "<br>"); //$NON-NLS-1$
                } else {
                    out.println(Messages.getString("WhatsAppReport.ChatNowEncrypted") + "<br>"); //$NON-NLS-1$
                }
                break;
            case CALL_MESSAGE:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.CallMessage"));
                break;
            case MISSED_VIDEO_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.MissedVideoCall")); //$NON-NLS-1$
                break;
            case MISSED_VOICE_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.MissedVoiceCall")); //$NON-NLS-1$
                break;
            case REFUSED_VOICE_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.RefusedVoiceCall")); //$NON-NLS-1$
                break;
            case REFUSED_VIDEO_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.RefusedVideoCall")); //$NON-NLS-1$
                break;
            case UNAVAILABLE_VOICE_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.UnavailableVoiceCall")); //$NON-NLS-1$
                break;
            case UNAVAILABLE_VIDEO_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.UnavailableVideoCall")); //$NON-NLS-1$
                break;
            case UNKNOWN_VOICE_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.UnknownVoiceCall")); //$NON-NLS-1$
                break;
            case UNKNOWN_VIDEO_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.UnknownVideoCall")); //$NON-NLS-1$
                break;
            case VIDEO_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.VideoCall")); //$NON-NLS-1$
                if (message.getDuration() > 0) {
                    out.println("<br>" + Messages.getString("WhatsAppReport.Duration") + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            + formatMMSS(message.getDuration()));
                }
                break;
            case VOICE_CALL:
                if (message.isFromMe()) {
                    isToSpecial = true;
                    out.println(bubbleToSpecial);
                } else {
                    isFromSpecial = true;
                    out.println(bubbleFromSpecial);
                    if (!name.isEmpty() && isGroupOrChannel) {
                        out.println("<span class=\"name_call\">" + name + "</span><br>");
                    }
                }
                out.println(Messages.getString("WhatsAppReport.VoiceCall") + "<br>"); //$NON-NLS-1$ //$NON-NLS-2$
                out.println(Messages.getString("WhatsAppReport.Duration") + ": " + formatMMSS(message.getDuration())); //$NON-NLS-1$ //$NON-NLS-2$
                break;
            case GROUP_CREATED:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.GroupCreated") + " " + name + "<br>");
                if (notNullNorBlank(message.getData())) {
                    out.print("\"" + format(message.getData()) + "\"<br>");
                }
                break;
            case GROUP_ADDED_TO_COMMUNITY:
            case GROUP_REMOVED_FROM_COMMUNITY:
                out.println("<div class=\"systemmessage\">");
                if (message.getMessageType() == MessageType.GROUP_ADDED_TO_COMMUNITY) {
                    out.print(Messages.getString("WhatsAppReport.GroupAddedToCommunity"));
                } else {
                    out.print(Messages.getString("WhatsAppReport.GroupRemovedFromCommunity"));
                }
                if (notNullNorBlank(message.getData())) {
                    out.print(":<br>" + format(message.getData()));
                } else {
                    out.print(".");
                }
                out.println("<br>");
                break;
            case COMMUNITY_NOT_AVAILABLE:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.CommunityNotAvailable") + ".<br>");
                break;
            case GROUP_NOT_PART_OF_COMMUNITY:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupNotPartOfCommunity") + ".<br>");
                break;
            case COMMUNITY_RENAMED:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.CommunityRenamed") + ".<br>");
                break;
            case ANY_COMMUNITY_MEMBER_CAN_JOIN_GROUP:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.AnyCommunityMemberCanJoinThisGroup") + "<br>");
                break;
            case COMMUNITY_MANAGEMENT_ACTION:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.CommunityManagementAction") + "<br>");
                break;
            case COMMUNITY_WELCOME:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.CommunityWelcome") + "<br>");
                break;
            case COMMUNITY_CHANGED_ONLY_ADMINS_CAN_ADD:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.CommunityChangedOnlyAdminsCanAdd") + "<br>");
                break;
            case COMMUNITY_CHANGED_ALL_MEMBERS_CAN_ADD:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.CommunityChangedAllMembersCanAdd") + "<br>");
                break;
            case NEW_PARTICIPANTS_NEED_ADMIN_APPROVAL:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.NewParticipantsNeedAdminApproval") + "<br>");
                break;
            case USER_ADDED_TO_GROUP:
            case USER_ADDED_TO_COMMUNITY:
            case USER_COMMUNITY_ADMIN:
            case USER_JOINED_GROUP_FROM_COMMUNITY:
            case USER_JOINED_GROUP_FROM_INVITATION:
            case USER_JOINED_GROUP_FROM_LINK:
            case USER_REQUEST_TO_ADD_TO_GROUP:
            case USER_REMOVED_FROM_GROUP:
                List<String> users = message.getUsersAction();
                out.println("<div class=\"systemmessage\">");
                out.print(name + " ");
                boolean selfAction = false;
                if (users.size() == 0) {
                    if (message.getMessageType() == MessageType.USER_ADDED_TO_GROUP || message.getMessageType() == MessageType.USER_ADDED_TO_COMMUNITY) {
                        out.print(Messages.getString("WhatsAppReport.WasAdded"));
                        selfAction = true;
                    }
                } else if (users.size() == 1) {
                    String user = users.get(0);
                    user = getBestContactName(user == null || user.isBlank(), user, contactsDirectory, account);
                    if (user != null && user.equals(name)) {
                        if (message.getMessageType() == MessageType.USER_REMOVED_FROM_GROUP) {
                            out.print(Messages.getString("WhatsAppReport.RemovedGroup"));
                            selfAction = true;
                        } else if (message.getMessageType() == MessageType.USER_ADDED_TO_GROUP || message.getMessageType() == MessageType.USER_ADDED_TO_COMMUNITY) {
                            out.print(Messages.getString("WhatsAppReport.WasAdded"));
                            selfAction = true;
                        } else if (message.getMessageType() == MessageType.USER_COMMUNITY_ADMIN) {
                            out.print(Messages.getString("WhatsAppReport.CommunityAdmin"));
                            selfAction = true;
                        }
                    }
                }
                if (!selfAction) {
                    if (message.getMessageType() == MessageType.USER_REMOVED_FROM_GROUP) {
                        out.print(Messages.getString("WhatsAppReport.UserRemovedGroup"));
                    } else if (message.getMessageType() == MessageType.USER_JOINED_GROUP_FROM_COMMUNITY) {
                        out.print(Messages.getString("WhatsAppReport.UserJoinedGroupCommunity"));
                    } else if (message.getMessageType() == MessageType.USER_JOINED_GROUP_FROM_INVITATION) {
                        out.print(Messages.getString("WhatsAppReport.UserJoinedGroupInvitation"));
                    } else if (message.getMessageType() == MessageType.USER_JOINED_GROUP_FROM_LINK) {
                        out.print(Messages.getString("WhatsAppReport.UserJoinedGroupLink"));
                    } else if (message.getMessageType() == MessageType.USER_ADDED_TO_COMMUNITY) {
                        out.print(Messages.getString("WhatsAppReport.UserAddedToCommunity"));
                    } else if (message.getMessageType() == MessageType.USER_ADDED_TO_GROUP) {
                        out.print(Messages.getString("WhatsAppReport.UserAddedToGroup"));
                    } else if (message.getMessageType() == MessageType.USER_COMMUNITY_ADMIN) {
                        out.print(Messages.getString("WhatsAppReport.UserCommunityAdmin"));
                    } else if (message.getMessageType() == MessageType.USER_REQUEST_TO_ADD_TO_GROUP) {
                        out.print(Messages.getString("WhatsAppReport.UserRequestToAddToGroup"));
                    }
                    boolean first = true;
                    for (int i = 0; i < users.size(); i++) {
                        String user = users.get(i);
                        String contactName = getBestContactName(user == null || user.isBlank(), user, contactsDirectory,
                                account);
                        if (!name.equals(contactName)) {
                            out.print(first ? ": " : ", ");
                            out.print(contactName);
                            first = false;
                        }
                    }
                }
                out.print(".<br>");
                if (notNullNorBlank(message.getData())) {
                    out.print(format(message.getData()) + "<br>");
                }
                out.println();
                break;
            case USER_LEFT_GROUP:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.UserLeftGroup") + ": " + name + "<br>");
                break;
            case GROUP_ICON_CHANGED:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.GroupIconChanged") + "<br>"); //$NON-NLS-1$
                break;
            case GROUP_ICON_DELETED:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.GroupIconDeleted") + "<br>"); //$NON-NLS-1$
                break;
            case COMMUNITY_DESCRIPTION_CHANGED:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.CommunityDescriptionChanged") + "<br>");
                break;
            case GROUP_DESCRIPTION_CHANGED:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.GroupDescriptionChanged") + "<br>"); //$NON-NLS-1$
                break;
            case GROUP_DESCRIPTION_DELETED:
                out.println("<div class=\"systemmessage\">");
                out.print(name + " ");
                out.println(Messages.getString("WhatsAppReport.GroupDescriptionDeleted") + "<br>");
                break;
            case GROUP_NAME_CHANGED:
                out.println("<div class=\"systemmessage\">");
                out.print(name + " ");
                out.print(Messages.getString("WhatsAppReport.GroupNameChanged"));
                out.println(" \"" + format(message.getData()) + "\"<br>");
                break;
            case SUBJECT_CHANGED:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.SubjectChanged") + "<br>"); //$NON-NLS-1$
                break;
            case YOU_ADMIN:
                out.println("<div class=\"systemmessage\">"); //$NON-NLS-1$
                out.println(Messages.getString("WhatsAppReport.YouAdmin") + "<br>"); //$NON-NLS-1$
                break;
            case YOU_NOT_ADMIN:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.YouNotAdmin") + "<br>");
                break;
            case OVER_256_MEMBERS_ONLY_ADMINS_CAN_EDIT:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.Over256MembersOnlyAdminsCanEdit") + "<br>");
                break;
            case SECURITY_NOTIFICATIONS_NO_LONGER_AVAILABLE:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.SecurityNotificationsNoLongerAvailable") + "<br>");
                break;
            case CONTACTED_FIND_BUSINESSES:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.ContactedFindBusinesses", name) + "<br>");
                break;
            case GROUP_ADMIN_APPROVAL_DISABLED:
                out.println("<div class=\"systemmessage\">");
                out.print(name + " ");
                out.println(Messages.getString("WhatsAppReport.GroupAdminApprovalDisabled") + "<br>");
                break;
            case GROUP_ADMIN_APPROVAL_ENABLED:
                out.println("<div class=\"systemmessage\">");
                out.print(name + " ");
                out.println(Messages.getString("WhatsAppReport.GroupAdminApprovalEnabled") + "<br>");
                break;
            case USER_ADMIN:
                out.println("<div class=\"systemmessage\">");
                out.print(name + " ");
                out.println(Messages.getString("WhatsAppReport.UserAdmin") + "<br>");
                break;
            case GROUP_CHANGED_ALL_MEMBERS_CAN_ADD:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedAllMembersCanAdd") + "<br>");
                break;
            case GROUP_CHANGED_ONLY_ADMINS_CAN_ADD:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedOnlyAdminsCanAdd") + "<br>");
                break;
            case GROUP_CHANGED_ALL_MEMBERS_CAN_SEND:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedAllMembersCanSend") + "<br>");
                break;
            case GROUP_CHANGED_ONLY_ADMINS_CAN_SEND:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedOnlyAdminsCanSend") + "<br>");
                break;
            case GROUP_CHANGED_ONLY_ADMINS_CAN_SEND_HISTORY:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedOnlyAdminsCanSendHistory") + "<br>");
                break;
            case GROUP_CHANGED_ALL_MEMBERS_CAN_EDIT:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedAllMembersCanEdit") + "<br>");
                break;
            case GROUP_CHANGED_ONLY_ADMINS_CAN_EDIT:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedOnlyAdminsCanEdit") + "<br>");
                break;
            case GROUP_CHANGED_ALL_MEMBERS_CAN_INVITE:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedAllMembersCanInvite") + "<br>");
                break;
            case GROUP_CHANGED_ONLY_ADMINS_CAN_INVITE:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.GroupChangedOnlyAdminsCanInvite") + "<br>");
                break;
            case GROUP_ONLY_ADMINS_CAN_SEND:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.GroupOnlyAdminsCanSend") + "<br>");
                break;
            case RESET_GROUP_LINK:
                out.println("<div class=\"systemmessage\">");
                out.print(name + " ");
                out.println(Messages.getString("WhatsAppReport.ResetGroupLink") + ".<br>");
                break;
            case CHANGED_DEVICE:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.ChangedDevice") + "<br>");
                break;
            case CHANGED_NUMBER_TO:
                out.println("<div class=\"systemmessage\">");
                users = message.getUsersAction();
                if (users.size() >= 2) {
                    out.println(getBestContactName(false, users.get(0), contactsDirectory, account) + " "
                            + Messages.getString("WhatsAppReport.ChangedNumberTo") + " "
                            + getBestContactName(false, users.get(1), contactsDirectory, account) + ".<br>");
                }
                break;
            case CHANGED_NUMBER_CHATTING_WITH_NEW:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.ChangedNumberChattingWithNew") + "<br>");
                break;
            case CHANGED_NUMBER_CHATTING_WITH_OLD:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.ChangedNumberChattingWithOld") + "<br>");
                break;
            case CHAT_ADDED_PRIVACY:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.ChatAddedPrivacy") + "<br>");
                break;
            case ADVANCED_PRIVACY_ON:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.AdvancedPrivacyOn") + "<br>");
                break;
            case ADVANCED_PRIVACY_OFF:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.AdvancedPrivacyOff") + "<br>");
                break;
            case GROUP_MEMBERS_CHANGED:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.GroupMembersChanged") + "<br>");
                break;
            case COMMUNITY_DEACTIVATED:
                out.println("<div class=\"systemmessage\">");
                if (notNullNorBlank(message.getData())) {
                    out.println(Messages.getString("WhatsAppReport.CommunityDeactivatedName", name,
                            format(message.getData())) + "<br>");
                } else {
                    out.println(Messages.getString("WhatsAppReport.CommunityDeactivated", name) + "<br>");
                }
                break;
            case COMMUNITY_AUTO_ADD_DISABLED:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.CommunityAutoAddDisabled") + "<br>");
                break;
            case COMMUNITY_AUTO_ADD_DISABLED_GROUP_FULL:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.CommunityAutoAddDisabledGroupFull") + "<br>");
                break;
            case VERIFIED_SECURITY_CODE_CHANGED:
                out.println("<div class=\"systemmessage\">");
                out.print(lockIcon);
                out.println(Messages.getString("WhatsAppReport.VerifiedSecurityCodeChanged") + "<br>");
                break;
            case META_AI_DISCLAIMER:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.MetaAIDisclaimer") + "<br>");
                break;
            case USERNAME_CREATED:
                out.println("<div class=\"systemmessage\">");
                String username = message.getData() == null ? "" : message.getData();
                if (!username.isEmpty() && !username.startsWith("@")) {
                    username = "@" + username;
                }
                out.println(Messages.getString("WhatsAppReport.UsernameCreated", name, format(username)) + "<br>");
                break;
            case CHANNEL_ADDED_PRIVACY:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.ChannelAddedPrivacy") + "<br>");
                break;
            case CHANNEL_CREATED:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.ChannelCreated") + "<br>");
                break;
            case CHANNEL_DELETED:
                out.println("<div class=\"systemmessage\">");
                out.println(Messages.getString("WhatsAppReport.ChannelDeleted") + "<br>");
                break;
            case USER_JOINED_WHATSAPP:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.UserJoinedWhatsApp") + ".<br>");
                break;
            case PINNED_MESSAGE:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.PinnedMessage") + ".<br>");
                break;
            case SENT_HISTORY:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.SentHistory") + ".<br>");
                break;
            case MENTIONED_YOU_IN_STATUS:
                out.println("<div class=\"systemmessage\">");
                out.println(name + " " + Messages.getString("WhatsAppReport.MentionedYouInStatus") + ".<br>");
                break;

            default:
                IItemReader mediaItem = null;
                byte[] thumb = null;
                String query = null;
                String exportPath = null;

                if (message.isFromMe()) {
                    out.println(bubbleTo);
                    isTo = true;
                } else {
                    out.println(bubbleFrom);
                    isFrom = true;
                }

                if (!name.isEmpty()) {
                    out.println("<span class=\"name\">" + name + "</span><br>");
                }

                if (message.isForwarded()) {
                    out.println(forwardedIcon + "<span class=\"fwd\">" + Messages.getString("WhatsAppReport.Forwarded")
                            + "</span><br>");
                }

                if (message.isQuoted()) {
                    printQuote(out, message, contactsDirectory, account, fragFromId);
                }
 
                switch (message.getMessageType()) {
                    case TEXT_MESSAGE:
                    case SCHEDULED_EVENT:
                    case TEMPLATE_QUOTE:
                    case UI_ELEMENTS_QUOTE:
                    case UI_ELEMENTS:
                        // Some textual messages may have thumbs, URL and UIElements
                        printThumb(out, message);
                        printTitleDesc(out, message);
                        if (message.getEventData() != null) {
                            EventData evt = message.getEventData();
                            out.print("\uD83D\uDCC5<br>"); // Calendar emoji
                            if (notNullNorBlank(evt.getTitle())) {
                                out.print("<b>[" + format(evt.getTitle()) + "]</b><br>");
                            }
                            if (notNullNorBlank(evt.getDescription())) {
                                out.print(format(evt.getDescription()) + "<br>");
                            }
                            if (evt.getDate() != null) {
                                out.print(timeFormat.format(evt.getDate()));
                                if (evt.getEndDate() != null) {
                                    out.print(" - " + timeFormat.format(evt.getEndDate()));
                                }
                                out.print("<br>");
                            } else if (evt.getEndDate() != null) {
                                out.print("- " + timeFormat.format(evt.getEndDate()) + "<br>");
                            }
                            if (notNullNorBlank(evt.getLocation())) {
                                out.print(format(evt.getLocation()) + "<br>");
                            }
                        }
                        if (notNullNorBlank(message.getUrl())) {
                            out.print(format(message.getUrl()) + "<br>");
                        }
                        if (notNullNorBlank(message.getData())) {
                            out.print(format(message.getData()) + "<br>");
                        }
                        String uiElements = "";
                        if (notNullNorBlank(message.getUiElements())) {
                            uiElements = formatUiElements(message.getUiElements());
                        }
                        if (!uiElements.isEmpty()) {
                            out.print(uiElements);
                        } else if (message.getMessageType() == MessageType.UI_ELEMENTS
                                && message.getThumbData() == null && message.getMediaItem() == null
                                && !notNullNorBlank(message.getTitle()) && !notNullNorBlank(message.getDescription())
                                && !notNullNorBlank(message.getUrl()) && !notNullNorBlank(message.getData())) {
                            // No supported content was found (e.g. payment requests), so do not
                            // render an empty bubble
                            out.print("<i>" + Messages.getString("WhatsAppReport.UnknownMessage") + " [ID: "
                                    + message.getId() + "]</i><br>");
                        }
                        break;
                    case PRODUCT_MESSAGE:
                    case ORDER_MESSAGE:
                        printThumb(out, message);
                        if (notNullNorBlank(message.getData())) {
                            out.print(format(message.getData()) + "<br>");
                        }
                        MessageProduct product = message.getProduct();
                        if (product != null) {
                            String seller = getBestContactName(false, product.getSeller(), contactsDirectory, account);
                            out.println(formatProduct(product, seller));
                        }
                        break;
                    case UNKNOWN_MEDIA_MESSAGE:
                        if (message.getMediaCaption() != null) {
                            out.print("<i>" + Messages.getString("WhatsAppReport.UnknownMediaMessage") + "</i><br>");
                            out.println(format(message.getMediaCaption()) + "<br>"); //$NON-NLS-1$
                        }
                        break;
                    case URL_MESSAGE:
                        printThumb(out, message);
                        out.println(formatURL(message) + "<br>");
                        break;
                    case LOCATION_MESSAGE:
                    case SHARE_LOCATION_MESSAGE:
                        printThumb(out, message);
                        out.println(formatLocation(message) + "<br>");
                        break;
                    case CONTACT_MESSAGE:
                        out.println("<b>" + Messages.getString("WhatsAppReport.Contact") + "</b><br>");
                        for (String c : message.getVcards()) {
                            if (notNullNorBlank(c)) {
                                VCardParser.printHtmlFromString(out, c);
                                out.println("<br>");
                            }
                        }
                        break;
                    case GROUP_INVITE:
                        printThumb(out, message);
                        out.println("<b>" + Messages.getString("WhatsAppReport.GroupInvite") + "</b><br>");
                        if (message.getGroupInviteName() != null) {
                            out.println("<b>" + format(message.getGroupInviteName()) + "</b><br>");
                        }
                        if (notNullNorBlank(message.getData())) {
                            out.println(format(message.getData()) + "<br>");
                        }
                        break;
                    case TEMPLATE_MESSAGE:
                        printThumb(out, message);
                        out.println(formatTemplate(message) + "<br>");
                        break;
                    case POLL_MESSAGE:
                        printThumb(out, message);
                        out.println("<b>" + Messages.getString("WhatsAppReport.Poll") + "</b><br>");
                        if (notNullNorBlank(message.getData())) {
                            out.println(format(message.getData()) + "<br>");
                        }
                        out.println("<ul>");
                        List<PollOption> pollOptions = message.getPollOptions();
                        for (PollOption opt : pollOptions) {
                            if (opt.getName() != null) {
                                out.print("<li>" + format(opt.getName()));
                                int total = opt.getTotal();
                                if (total == 1) {
                                    out.print(" [1 " + Messages.getString("WhatsAppReport.Vote") + "]");
                                } else if (total > 1) {
                                    out.print(" [" + total + " " + Messages.getString("WhatsAppReport.Votes") + "]");
                                }
                                out.print("</li>");
                            }
                        }
                        out.println("</ul>");
                        break;
                    case DELETED_MESSAGE:
                        out.println(
                                "<i>" + delIcon + Messages.getString("WhatsAppReport.MessageDeleted") + "</i><br>");
                        break;
                    case DELETED_BY_ADMIN:
                        out.print("<i>" + delIcon + Messages.getString("WhatsAppReport.MessageDeletedByAdmin"));
                        if (!message.getUsersAction().isEmpty()) {
                            out.print(" (" + getBestContactName(false, message.getUsersAction().get(0),
                                    contactsDirectory, account) + ")");
                        }
                        out.println("</i><br>");
                        break;
                    case DELETED_BY_SENDER:
                        out.println("<i>" + delIcon + Messages.getString("WhatsAppReport.MessageDeletedBySender")
                                + "</i><br>");
                        break;
                    case WAITING_MESSAGE:
                        out.println("<i>" + Messages.getString("WhatsAppReport.WaitingMessage") + "</i><br>"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        break;
                    case AUDIO_MESSAGE:
                    case VIEW_ONCE_AUDIO_MESSAGE:
                    case VIDEO_MESSAGE:
                    case VIEW_ONCE_VIDEO_MESSAGE:
                    case GIF_MESSAGE:
                    case IMAGE_MESSAGE:
                    case VIEW_ONCE_IMAGE_MESSAGE:
                    case DOC_MESSAGE:
                    case STICKER_MESSAGE:
                        mediaItem = message.getMediaItem();
                        // query is already html escaped
                        query = message.getMediaQuery();

                        if (mediaItem != null) {
                            exportPath = iped.parsers.util.Util.getExportPath(mediaItem);
                        }

                        if (query != null) {
                            if (mediaItem != null) {
                                out.println("<input class=\"check\" type=\"checkbox\" onclick=\"app.check(" + query
                                        + ",this.checked)\"" + " name=\"" + mediaItem.getHash() + "\">");
                            }
                            out.println("<a onclick=\"app.open(" + query + ")\" "); //$NON-NLS-1$ //$NON-NLS-2$

                            if (mediaItem != null) {
                                String href = iped.parsers.util.Util.getReportHref(mediaItem);
                                out.println("href=\"" + format(href) + "\""); //$NON-NLS-1$ //$NON-NLS-2$
                            }
                            out.println(">"); //$NON-NLS-1$
                        }

                        thumb = message.getThumbData();

                        if (mediaItem != null) { // media file found
                            byte[] generatedThumb = mediaItem.getThumb();
                            if (generatedThumb != null)
                                thumb = generatedThumb;

                            if (message.getMessageType() == MessageType.AUDIO_MESSAGE
                                    || message.getMessageType() == MessageType.VIEW_ONCE_AUDIO_MESSAGE
                                    || message.getMessageType() == MessageType.VIDEO_MESSAGE
                                    || message.getMessageType() == MessageType.VIEW_ONCE_VIDEO_MESSAGE
                                    || message.getMessageType() == MessageType.GIF_MESSAGE) {
                                String source = iped.parsers.util.Util.getSourceFileIfExists(mediaItem).orElse("");
                                if (message.getMessageType() == MessageType.AUDIO_MESSAGE
                                        || message.getMessageType() == MessageType.VIEW_ONCE_AUDIO_MESSAGE) {
                                    out.println("<span>" + Messages.getString("WhatsAppReport.AudioMessageTitle") + "</span><br>");
                                    out.println("<div class=\"audioImg iped-audio\" "
                                            + " title=\"Audio\" " + "data-src1=\"" + format(exportPath) + "\" "
                                            + "data-src2=\""
                                            + format(source) + "\" >");
                                    out.print("<span class=\"duration\"> " + formatDuration(message.getDuration())
                                            + "</span>");
                                    out.print("</div>");
                                    out.println("</a>");
                                } else {
                                    out.println("<span>" + Messages.getString("WhatsAppReport.VideoMessageTitle") + "</span><br>");
                                    if (thumb != null) {
                                        out.print("<img class=\"thumb iped-video\" src=\""); //$NON-NLS-1$
                                        out.print("data:image/jpg;base64," + ChatUtil.encodeBase64(thumb) + "\""); //$NON-NLS-1$ //$NON-NLS-2$
                                        out.print(" data-src1=\"" + format(exportPath) + "\"");
                                        out.print(" data-src2=\"" + format(source) + "\"");
                                        out.println(" title=\"" + getTitle(message) + "\">"); //$NON-NLS-1$ //$NON-NLS-2$

                                    } else {
                                        out.println("<div class=\"videoImg iped-video\" title=\"Video\""); //$NON-NLS-1$
                                        out.println(" data-src1=\"" + format(exportPath) + "\"");
                                        out.println(" data-src2=\"" + format(source) + "\" ></div>");
                                    }
                                    out.println("</a>");
                                }
                                if (mediaItem.getMetadata().get(ExtraProperties.DOWNLOADED_DATA) != null) {
                                    out.println(
                                            "<br><b>" + Messages.getString("ReportGenerator.DownloadedFile") + "</b>");
                                }
                                String transcription = mediaItem.getMetadata().get(ExtraProperties.TRANSCRIPT_ATTR);
                                if (transcription != null) {
                                    out.print("<span class=\"transcriptTitle\">");
                                    out.print(Messages.getString("ReportGenerator.TranscriptionTitle"));
                                    String confidence = mediaItem.getMetadata().get(ExtraProperties.CONFIDENCE_ATTR);
                                    if (confidence != null) {
                                        float score = Float.valueOf(confidence) * 100;
                                        out.print(" [" + (int) score + "%]");
                                    }
                                    out.print(": </span><i>");
                                    out.print(format(transcription));
                                    out.println("</i><br>");
                                }
                            } else {
                                if (thumb != null) {
                                    if (getTitle(message).equals("video")) //$NON-NLS-1$
                                        out.println(Messages.getString("WhatsAppReport.Video") + ":<br>"); //$NON-NLS-1$ //$NON-NLS-2$
                                    out.print("<img class=\"thumb\" src=\""); //$NON-NLS-1$
                                    out.print("data:image/jpg;base64," + ChatUtil.encodeBase64(thumb) + "\""); //$NON-NLS-1$ //$NON-NLS-2$
                                    out.println(" title=\"" + getTitle(message) + "\">"); //$NON-NLS-1$ //$NON-NLS-2$

                                } else {
                                    if (message.getMessageType() == MessageType.IMAGE_MESSAGE
                                            || message.getMessageType() == MessageType.VIEW_ONCE_IMAGE_MESSAGE) {
                                        out.println("<div class=\"imageImg\" title=\"Image\"></div>"); //$NON-NLS-1$
                                    } else {
                                        out.print(Messages.getString("WhatsAppReport.Attachment"));
                                        out.println("<br><div class=\"attachImg\" title=\"Doc\"></div>"); //$NON-NLS-1$
                                    }
                                }
                                out.println("</a>");
                                if (mediaItem.getMetadata().get(ExtraProperties.DOWNLOADED_DATA) != null) {
                                    out.println(
                                            "<br><b>" + Messages.getString("ReportGenerator.DownloadedFile") + "</b>");
                                }
                            }
                        } else { // mediaItem is null (media file not found)
                            switch (message.getMessageType()) {
                                case AUDIO_MESSAGE:
                                case VIEW_ONCE_AUDIO_MESSAGE:
                                    out.println("<div class=\"audioImg\" title=\"Audio\">");
                                    out.print("<span class=\"duration\"> " + formatDuration(message.getDuration())
                                            + "</span>");
                                    out.println("</div>");
                                    break;
                                case VIDEO_MESSAGE:
                                case VIEW_ONCE_VIDEO_MESSAGE:
                                case GIF_MESSAGE:
                                    if (thumb != null) {
                                        out.println(Messages.getString("WhatsAppReport.Video") + ":<br>");
                                        out.print("<img class=\"thumb\" src=\""); //$NON-NLS-1$
                                        out.print("data:image/jpg;base64," + ChatUtil.encodeBase64(thumb) + "\""); //$NON-NLS-1$ //$NON-NLS-2$
                                        out.print(" title=\"" + getTitle(message) + "\">"); //$NON-NLS-1$ //$NON-NLS-2$
                                    } else {
                                        out.println("<div class=\"videoImg\" title=\"Video\">");
                                        out.print("<span class=\"duration\"> " + formatDuration(message.getDuration())
                                                + "</span>");
                                        out.println("</div>");
                                    }
                                    break;
                                case STICKER_MESSAGE:
                                case IMAGE_MESSAGE:
                                case VIEW_ONCE_IMAGE_MESSAGE:
                                case DOC_MESSAGE:
                                    if (thumb != null) {
                                        if (getTitle(message).equals("video")) //$NON-NLS-1$
                                            out.println(Messages.getString("WhatsAppReport.Video") + ":<br>"); //$NON-NLS-1$ //$NON-NLS-2$
                                        out.print("<img class=\"thumb\" src=\""); //$NON-NLS-1$
                                        out.print("data:image/jpg;base64," + ChatUtil.encodeBase64(thumb) + "\""); //$NON-NLS-1$ //$NON-NLS-2$
                                        out.println(" title=\"" + getTitle(message) + "\">"); //$NON-NLS-1$ //$NON-NLS-2$

                                    } else if (message.getMessageType() == MessageType.DOC_MESSAGE) {
                                        out.print(Messages.getString("WhatsAppReport.Attachment"));
                                        out.println("<br><div class=\"attachImg\" title=\"Doc\"></div>"); //$NON-NLS-1$
                                    } else {
                                        out.println("<div class=\"imageImg\" title=\"Image\"></div>"); //$NON-NLS-1$
                                    }
                                    break;
                                default:
                            }

                            if (query != null) {
                                out.println("</a><br>"); //$NON-NLS-1$
                            }
                        }
                        if (thumb != null) {
                            out.print("<br>");
                        }
                        printTitleDesc(out, message);
                        if (notNullNorBlank(message.getMediaCaption())) {
                            out.print(format(message.getMediaCaption()) + "<br>");
                        }
                        out.println();
                        break;

                    default:
                        break;
                }
                if (mediaItem != null) {
                    message.lookupAndAddChildPornSets(mediaItem.getHash());
                }
                break;
        }

        Set<String> reactions = new TreeSet<String>();
        int reactionsCount = 0;
        // sorts a copy, as the message must not be changed here
        List<MessageAddOn> mao = new ArrayList<>(message.getAddOns());
        StringBuilder aoDetails = new StringBuilder();
        if (!mao.isEmpty()) {
            Collections.sort(mao);
            for (MessageAddOn a : mao) {
                if (a.getReaction() != null) {
                    if (aoDetails.length() > 0) {
                        aoDetails.append("<br>");
                    }
                    aoDetails.append(a.getReaction());

                    String reactionName = getBestContactName(a.isFromMe(), a.getRemoteResource(), contactsDirectory,
                            account);
                    aoDetails.append(' ');
                    aoDetails.append(reactionName);

                    if (a.getTimeStamp() != null) {
                        aoDetails.append(" [");
                        aoDetails.append(timeFormat.format(a.getTimeStamp()));
                        aoDetails.append("]");
                    }

                    reactions.add(a.getReaction());
                    reactionsCount++;
                }
            }
        }

        if (!message.getChildPornSets().isEmpty()) {
            out.print("<p><i>" + Messages.getString("ChatReport.FoundInPedoHashDB") + " "
                    + format(message.getChildPornSets().toString()) + "</i></p>");
        }

        out.print("<span class=\"time\">"); //$NON-NLS-1$

        if (message.getMessageType() == MessageType.VIEW_ONCE_IMAGE_MESSAGE
                || message.getMessageType() == MessageType.VIEW_ONCE_VIDEO_MESSAGE
                || message.getMessageType() == MessageType.VIEW_ONCE_AUDIO_MESSAGE) {
            out.print(viewOnceIcon);
        }

        out.print(timeFormat.format(message.getTimeStamp()));
        boolean hasStatus = false;
        if (message.isFromMe() && message.getMessageStatus() != null && !message.isSystemMessage()) {
            switch (message.getMessageStatus()) {
                case MESSAGE_UNSENT:
                    out.print("<i class=\"unsent\"></i>");
                    hasStatus = true;
                    break;
                case MESSAGE_SENT:
                    out.print("<i class=\"sent\"></i>");
                    hasStatus = true;
                    break;
                case MESSAGE_DELIVERED:
                    out.print("<i class=\"delivered\"></i>");
                    hasStatus = true;
                    break;
                case MESSAGE_VIEWED:
                    out.print("<i class=\"viewed\"></i>");
                    hasStatus = true;
                    break;
            }
        }
        Date edit = message.getEditTimeStamp();
        if (edit != null) {
            out.print("<br>" + Messages.getString("WhatsAppReport.EditedOn") + " " + timeFormat.format(edit));
            if (hasStatus) {
                out.print("<div class=\"edit\"></div>");
            }
        }
        out.println("</span>");
        if (!message.getPreviousVersions().isEmpty()) {
            // one box per version, numbered from the oldest one found
            out.println("<div class=\"previousVersions\">");
            out.println("<span class=\"previousVersionsTitle\">" + Messages.getString("WhatsAppReport.PreviousVersionsRecovered") + "</span>");
            int number = 1;
            for (String previous : message.getPreviousVersions()) {
                out.println("<div class=\"previousVersion\"><span class=\"previousVersionNumber\">" + number++ + "</span><span>"
                        + format(previous) + "</span></div>");
            }
            out.println("</div>");
        }
        if (message.isDeleted()) {
            out.println("<br><span class=\"recovered\">");
            out.println("<i>" + Messages.getString("WhatsAppReport.MessageDeletedRecovered") + "</i>"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            out.println("<i class=\"deletedIcon\"></i>");
            out.println("</span>"); //$NON-NLS-1$
        }

        if (message.getRecoveredFrom() != null) {
            out.println("<br><span class=\"recovered\">"); //$NON-NLS-1$
            out.print(Messages.getString("WhatsAppReport.RecoveredFrom") + " " + format(message.getRecoveredFrom()));
            out.println("</span>"); //$NON-NLS-1$

        }

        if (isTo || isFrom || isToSpecial || isFromSpecial) {
            out.println("</div>");
        }
        out.println("</div></div>");

        if (reactionsCount > 0) {
            out.print("<div class=\"reaction ");
            out.print(message.isFromMe() ? "to" : "from");
            out.print("\">");
            for (String r : reactions) {
                out.print(r);
            }
            if (reactionsCount > reactions.size()) {
                out.print(reactionsCount);
            }
            if (aoDetails.length() > 0) {
                out.print("<span class=\"tt\">");
                out.print(aoDetails);
                out.print("</span>");
            }
            out.println("</div><br>");
        }
    }

    private void printTitleDesc(PrintWriter out, Message message) {
        if (notNullNorBlank(message.getTitle())) {
            out.print("<span class=\"textTitle\">");
            out.print(format(message.getTitle()));
            out.print("</span><br><br>");
        }
        if (notNullNorBlank(message.getDescription())) {
            out.print("<span class=\"textDesc\">");
            out.print(format(message.getDescription()));
            out.print("</span><br><br>");
        }
    }

    private void printThumb(PrintWriter out, Message message) {
        byte[] thumb = message.getThumbData();
        IItemReader mediaItem = message.getMediaItem();
        if (mediaItem != null) {
            byte[] generatedThumb = mediaItem.getThumb();
            if (generatedThumb != null) {
                thumb = generatedThumb;
            }
        }
        if (thumb != null) {
            out.print("<img class=\"thumb\" src=\"");
            out.print("data:image/jpg;base64," + ChatUtil.encodeBase64(thumb) + "\"><br>");
        }
    }

    private String formatURL(Message message) {
        StringBuilder sb = new StringBuilder();
        if (notNullNorBlank(message.getUrl())) {
            sb.append("<b>").append(format(message.getUrl())).append("</b>");
        }
        if (notNullNorBlank(message.getMediaCaption()) && !message.getMediaCaption().equals(message.getData())
                && !message.getMediaCaption().equals(message.getUrl())) {
            if (sb.length() > 0) {
                sb.append("<br>");
            }
            sb.append("[").append(format(message.getMediaCaption())).append("]");
        }
        if (notNullNorBlank(message.getData()) && !message.getData().equals(message.getUrl())) {
            if (sb.length() > 0) {
                sb.append("<br>");
            }
            sb.append(format(message.getData()));
        }
        return sb.toString();
    }

    private String formatLocation(Message message) {
        StringBuilder sb = new StringBuilder();

        String key = message.getMessageType() == MessageType.LOCATION_MESSAGE ? "LocationMessage"
                : "SharedLocationMessage";
        sb.append("<b>").append(locationIcon).append(Messages.getString("WhatsAppReport." + key)).append("</b><br>");

        sb.append(Messages.getString("WhatsAppReport.Latitude")).append(": ");
        sb.append(message.getLatitude()).append("<br>");

        sb.append(Messages.getString("WhatsAppReport.Longitude")).append(": ");
        sb.append(message.getLongitude());

        if (notNullNorBlank(message.getAddress())) {
            sb.append("<br>").append(format(message.getAddress()));
        }
        if (notNullNorBlank(message.getData())) {
            sb.append("<br>").append(format(message.getData()));
        }
        return sb.toString();
    }

    private void printQuote(PrintWriter out, Message message, WAContactsDirectory contactsDirectory,
            WAAccount account, Map<String, Integer> fragFromId) {
        String quoteClass = "quoteBlock " + (message.isFromMe() ? "quoteTo" : "quoteFrom");
        Message messageQuote = message.getMessageQuote();

        if (messageQuote != null) {
            // the quoted message is the one printed in the chat, when found: use its anchor
            String quoteId = messageQuote.getUniqueId();
            Integer frag = fragFromId.get(quoteId);
            if (frag == null) {
                frag = -1;
            }
            String quoteData = messageQuote.getData();
            String quoteClick = "onclick=\"goToAnchorId('" + quoteId + "'," + frag + ");\"";
            String quoteIcon = "";
            String quoteDuration = formatDuration(messageQuote.getDuration());
            String quoteUser = getBestContactName(messageQuote, contactsDirectory, account);
            byte[] quoteThumb = messageQuote.getThumbData();

            IItemReader quoteMediaItem = messageQuote.getMediaItem();
            if (quoteMediaItem != null) {
                byte[] quoteGeneratedThumb = quoteMediaItem.getThumb();
                if (quoteGeneratedThumb != null) {
                    quoteThumb = quoteGeneratedThumb;
                }
            }

            String quoteMsg = "";
            if (notNullNorBlank(messageQuote.getMediaCaption())) {
                quoteMsg += format(messageQuote.getMediaCaption());
            }
            if (notNullNorBlank(quoteData)) {
                if (!quoteData.equals(messageQuote.getMediaCaption())) {
                    if (!quoteMsg.isEmpty()) {
                        quoteMsg += "<br>";
                    }
                    quoteMsg += format(quoteData);
                }
            }

            String privateGroupName = messageQuote.getQuotePrivateGroupName();
            String quoteObs = "";
            switch (messageQuote.getMessageQuotedType()) {
                case QUOTE_NOT_FOUND:
                    quoteObs = "<span style=\"float:none\" class=\"recovered\"><i class=\"deletedIcon\"></i><i> "
                            + Messages.getString("WhatsAppReport.QuoteNotFound") + "</i></span>";
                    break;

                case QUOTE_STATUS:
                    quoteObs = "<span style=\"float:none\" class=\"outside\"><i class=\"statusIcon\"></i><i> "
                            + Messages.getString("WhatsAppReport.QuoteStaus") + "</i></span>";
                    break;

                case QUOTE_CATALOG:
                    quoteObs = "<span style=\"float:none\" class=\"outside\"><i class=\"catalogIcon\"></i><i> "
                            + Messages.getString("WhatsAppReport.QuoteCatalog") + "</i></span>";
                    break;

                case QUOTE_PRIVACY_GROUP:
                    quoteObs = "<span style=\"float:none\" class=\"outside\"><i class=\"privacyIcon\"></i><i> "
                            + Messages.getString("WhatsAppReport.QuotePrivacy") + "</i></span>";
                    if (privateGroupName != null && !privateGroupName.isEmpty()) {
                        String ms = Messages.getString("WhatsAppReport.QuotePrivacyMessage") + ": " + privateGroupName
                                + "</br> " + Messages.getString("WhatsAppReport.ReferenceId") + " "
                                + messageQuote.getId();
                        quoteClick = "onclick=\"showMessage('" + ms + "');\"";
                    }
                    break;

                case QUOTE_PRIVACY_GROUP_NOT_FOUND:
                    quoteObs = "<span style=\"float:none\" class=\"recovered\"><i class=\"privacyDeleteIcon\"></i><i> "
                            + Messages.getString("WhatsAppReport.QuotePrivacyNotFound") + "</i></span>";
                    String ms = "";
                    if (privateGroupName != null && !privateGroupName.isEmpty()) {
                        ms = Messages.getString("WhatsAppReport.QuotePrivacyMessage") + ": " + privateGroupName
                                + "</br> ";
                    }
                    ms += Messages.getString("WhatsAppReport.QuoteNotFound");
                    quoteClick = "onclick=\"showMessage('" + ms + "');\"";
                    break;

                default:
                    break;
            }

            String quoteThumbReplace = "";
            switch (messageQuote.getMessageType()) {
                case VIEW_ONCE_AUDIO_MESSAGE:
                case AUDIO_MESSAGE:
                    if (quoteMsg.isEmpty()) {
                        quoteMsg = Messages.getString("WhatsAppReport.Audio");
                    }
                    quoteIcon = "\uD83C\uDFA7";
                    break;

                case VIEW_ONCE_VIDEO_MESSAGE:
                case VIDEO_MESSAGE:
                case GIF_MESSAGE:
                    quoteIcon = "\uD83D\uDCF9";
                    if (quoteMsg.isEmpty()) {
                        quoteMsg = Messages.getString("WhatsAppReport.Video");
                    }
                    if (quoteThumb == null) {
                        quoteThumbReplace = "<div class=\"videoImg quoteImg\" title=\"Video\"></div>";
                    }
                    break;

                case VIEW_ONCE_IMAGE_MESSAGE:
                case STICKER_MESSAGE:
                case IMAGE_MESSAGE:
                    quoteIcon = "\uD83D\uDDBC";
                    if (quoteMsg.isEmpty()) {
                        quoteMsg = Messages.getString("WhatsAppReport.Photo");
                    }
                    if (quoteThumb == null) {
                        quoteThumbReplace = "<div class=\"imageImg quoteImg\" title=\"Image\"></div>";
                    }
                    break;

                case DOC_MESSAGE:
                    quoteIcon = "\uD83D\uDCC4";
                    if (quoteMsg.isEmpty()) {
                        quoteMsg = Messages.getString("WhatsAppReport.Document");
                    }
                    if (quoteThumb == null) {
                        quoteThumbReplace = "<div class=\"attachImg quoteImg\" title=\"Doc\"></div>";
                    }
                    break;

                case TEMPLATE_MESSAGE:
                    if (!quoteMsg.isEmpty()) {
                        quoteMsg += "<br>";
                    }
                    quoteMsg += formatTemplate(messageQuote);
                    break;

                case URL_MESSAGE:
                    if (!quoteMsg.isEmpty()) {
                        quoteMsg += "<br>";
                    }
                    quoteMsg += formatURL(messageQuote);
                    break;

                case LOCATION_MESSAGE:
                    if (!quoteMsg.isEmpty()) {
                        quoteMsg += "<br>";
                    }
                    quoteMsg += formatLocation(messageQuote);
                    break;

                case CONTACT_MESSAGE:
                    StringWriter stringWriter = new StringWriter();
                    stringWriter.append("<b>" + Messages.getString("WhatsAppReport.Contact") + "</b><br>");
                    PrintWriter printWriter = new PrintWriter(stringWriter);
                    for (String c : messageQuote.getVcards()) {
                        if (notNullNorBlank(c)) {
                            VCardParser.printHtmlFromString(printWriter, c);
                            printWriter.println("<br>");
                        }
                    }
                    printWriter.flush();
                    if (!quoteMsg.isEmpty()) {
                        quoteMsg += "<br>";
                    }
                    quoteMsg += stringWriter.toString();
                    break;

                case PRODUCT_MESSAGE:
                    MessageProduct product = messageQuote.getProduct();
                    String seller = null;
                    if (product != null) {
                        seller = getBestContactName(false, product.getSeller(), contactsDirectory, account);
                    }
                    if (product != null) {
                        if (!quoteMsg.isEmpty()) {
                            quoteMsg += "<br>";
                        }
                        quoteMsg += formatProduct(product, seller);
                    }
                    break;

                default:
                    break;
            }

            if (notNullNorBlank(messageQuote.getUiElements())) {
                if (!quoteMsg.isEmpty()) {
                    quoteMsg += "<br>";
                }
                quoteMsg += formatUiElements(messageQuote.getUiElements());
            }

            out.print("<div class=\"" + quoteClass + "\" " + quoteClick + ">");
            out.print("<div class=\"quoteContent\">");
            out.print("<div class=\"quoteMsg\">");
            out.print("<span class=\"quoteUser\">" + quoteUser + "</span><br>");
            if (!quoteIcon.isEmpty()) {
                out.print(quoteIcon + " ");
            }
            out.print(quoteMsg);
            if (!quoteDuration.isEmpty()) {
                out.print(" " + quoteDuration);
            }
            if (!quoteObs.isEmpty()) {
                out.print("<br>" + quoteObs);
            }
            out.print("</div>");
            if (quoteThumb != null) {
                out.print("<img class=\"quoteImg\" src=\"data:image/jpg;base64,");
                out.print(ChatUtil.encodeBase64(quoteThumb));
                out.print("\">");
            } else if (!quoteThumbReplace.isEmpty()) {
                out.print(quoteThumbReplace);
            }
            out.println("</div></div>");

        } else {
            // Reference not found
            out.println("<div class=\"" + quoteClass + "\"><span class=\"quoteUser\">"
                    + Messages.getString("WhatsAppReport.QuoteNotFound") + "</span><br><span class=\"quoteMsg\">"
                    + "</span></div>");
        }
    }

    private String formatProduct(MessageProduct product, String seller) {
        StringBuilder sb = new StringBuilder();
        if (notNullNorBlank(product.getTitle())) {
            sb.append("<b>").append(Messages.getString("WhatsAppReport.ProductTitle")).append(": </b>");
            sb.append(format(product.getTitle())).append("<br>");
        }
        if (notNullNorBlank(product.getDescription())) {
            sb.append(format(product.getDescription())).append("<br>");
        }
        if (notNullNorBlank(seller)) {
            sb.append("<b>").append(Messages.getString("WhatsAppReport.ProductSeller")).append(": </b>");
            sb.append(format(seller)).append("<br>");
        }
        if (product instanceof MessageOrder) {
            MessageOrder order = (MessageOrder) product;
            if (order.getCount() != 0) {
                sb.append("<b>").append(Messages.getString("WhatsAppReport.OrderCount")).append(": </b>");
                sb.append(order.getCount()).append("<br>");
            }
        }
        if (product.getAmount() > 0) {
            sb.append("<b>").append(Messages.getString("WhatsAppReport.ProductAmount")).append(": </b>");
            if (notNullNorBlank(product.getCurrency())) {
                sb.append(format(product.getCurrency())).append(' ');
            }
            DecimalFormat nf = LocalizedFormat.getDecimalInstance("#,##0.00");
            sb.append(nf.format(product.getAmount() / 1000.0)).append("<br>");
        }
        return sb.toString();
    }

    private static String formatUiElements(String s) {
        StringBuilder sb = new StringBuilder();
        String[] keys = { "title", "content", "description", "footerText", "footer" };
        for (String key : keys) {
            key = '"' + key + '"';
            int p1 = s.indexOf(key);
            if (p1 >= 0) {
                p1 += key.length();
                p1 = s.indexOf("\"", p1);
                if (p1 >= 0) {
                    p1++;
                    int p2 = s.indexOf("\"", p1);
                    if (p2 > 0 && p2 > p1 + 1) {
                        if (sb.length() > 0) {
                            sb.append("<br>\n");
                        }
                        sb.append(format(s.substring(p1, p2).replaceAll("\\\\n", "\n")));
                    }
                }
            }
        }
        keys = new String[] { "displayText", "title", "description" };
        int p0 = s.indexOf("\"id\"");
        while (p0 > 0 && p0 < s.length()) {
            StringBuilder opt = new StringBuilder();
            int p3 = p0;
            for (String key : keys) {
                key = '"' + key + '"';
                int p1 = s.indexOf(key, p0);
                if (p1 >= 0) {
                    p1 += key.length();
                    p1 = s.indexOf("\"", p1);
                    if (p1 >= 0) {
                        p1++;
                        int p2 = s.indexOf("\"", p1);
                        if (p2 > 0 && p2 > p1 + 1) {
                            if (opt.length() > 0) {
                                opt.append(" - ");
                            }
                            opt.append(format(s.substring(p1, p2).replaceAll("\\\\n", "\n")));
                            p3 = Math.max(p3, p2 + 1);
                        }
                    }
                }
            }
            if (opt.length() == 0) {
                break;
            }
            if (sb.length() > 0) {
                sb.append("<br>\n");
            }
            sb.append("[<b>").append(opt).append("</b>]");
            p0 = p3 + 1;
        }
        return sb.toString();
    }

    private String formatTemplate(Message message) {
        StringBuilder sb = new StringBuilder();
        if (notNullNorBlank(message.getData())) {
            sb.append(format(message.getData()));
        }
        MessageTemplate t = message.getMessageTemplate();
        if (t != null) {
            String content = t.getContent();
            if (notNullNorBlank(content)) {
                if (sb.length() > 0) {
                    sb.append("<br>");
                }
                sb.append(format(content));
            }
            for (MessageTemplate.Button button : t.getButtons()) {
                String text = button.getText();
                if (notNullNorBlank(text)) {
                    if (sb.length() > 0) {
                        sb.append("<br>");
                    }
                    sb.append("<b>[").append(format(text)).append("]</b>");
                }
                String extra = button.getExtra();
                if (notNullNorBlank(extra) && !extra.equals(text) && !extra.startsWith("{\"")) {
                    if (sb.length() > 0) {
                        sb.append("<br>");
                    }
                    sb.append(format(extra));
                }
            }
        }
        return sb.toString();
    }

    private String getBestContactName(Message message, WAContactsDirectory contactsDirectory, WAAccount account) {
        return getBestContactName(message.isFromMe(), message.getRemoteResource(), contactsDirectory, account);
    }

    private String getBestContactName(boolean isFromMe, String remoteResource, WAContactsDirectory contactsDirectory,
            WAAccount account) {
        String name = null;
        String number = null;
        if (isFromMe) {
            if (account != null && !account.isUnknown()) {
                name = account.getName();
            } else {
                name = "[" + Messages.getString("WhatsAppReport.Owner") + "]";
            }
        } else {
            number = remoteResource;
            if (number != null) {
                WAContact contact = contactsDirectory.getContact(number);
                if (contact != null) {
                    name = contact.getName();
                    if (number.endsWith(WAContact.lidSuffix)) {
                        number = contact.getFullId();
                    }
                }
                if (number.endsWith(WAContact.waSuffix)) {
                    // displayed phone number has the "+" prefix
                    number = "+" + number.substring(0, number.length() - WAContact.waSuffix.length());
                } else if (number.contains("@")) {
                    number = number.substring(0, number.indexOf('@'));
                }
            }
        }
        name = name == null ? "" : name.trim();
        number = number == null || number.equals("0") ? "" : number.trim();
        if (!number.isEmpty()) {
            if (name.isEmpty() || StringUtils.removeStart(number, "+").equals(StringUtils.removeStart(name, "+"))) {
                name = number;
            } else {
                name += " (" + number + ")";
            }
        }
        return format(name);
    }

    public static String formatMMSS(int duration) {
        return String.format("%02d:%02d", duration / 60, duration % 60);
    }

    private static String formatDuration(int duration) {
        if (duration == 0) {
            return "";
        }
        return "(" + formatMMSS(duration) + ")";
    }

    private static String getTitle(Message message) {
        String mime = message.getMediaMime();
        if (mime != null && !mime.isEmpty()) {
            int pos = message.getMediaMime().indexOf('/');
            if (pos > 0) {
                return format(mime.substring(0, pos));
            }
        }
        return "File";
    }

    private void printMessageFile(PrintWriter out, String title, String id, byte[] avatar, boolean isDeleted,
            boolean isBroadcast, Supplier<String> messages) {
        String strAvatar;
        if (avatar == null || avatar.length == 0) {
            strAvatar = ChatUtil.getImageResourceAsEmbedded("img/avatar.png");
        } else {
            strAvatar = "data:image/jpg;base64," + ChatUtil.encodeBase64(avatar);
        }
        String deletedDiv;
        if (isDeleted) {
            deletedDiv = "<div class=\"line\"><div class=\"recoveredChat\">"
                    + Messages.getString("WhatsAppReport.RecoveredChat") + "</div></div>";
        } else {
            deletedDiv = "";
        }
        String favicon = ChatUtil.getImageResourceAsEmbedded("img/whatsapp.png");
        StringSubstitutor interpolator = new StringSubstitutor(new StringLookup() {

            @Override
            public String lookup(String key) {
                switch (key) {
                    case "title":
                        return title;
                    case "id":
                        return id;
                    case "avatar":
                        return strAvatar;
                    case "topbarclass":
                        return isBroadcast ? " class=\"status\"" : "";
                    case "messages":
                        return messages.get();
                    case "javascript":
                        return js;
                    case "css":
                        return css;
                    case "deleted":
                        return deletedDiv;
                    case "favicon":
                        return favicon;
                    case "navcontrols":
                        return ChatUtil.getNavControls();
                }
                return null;
            }
        });
        // the values have data of the evidence (messages, title...): never replace variables in them
        interpolator.setDisableSubstitutionInValues(true);
        out.println(interpolator.replace(template));
    }

    private static boolean notNullNorBlank(String s) {
        return s != null && !s.isBlank();
    }
}
