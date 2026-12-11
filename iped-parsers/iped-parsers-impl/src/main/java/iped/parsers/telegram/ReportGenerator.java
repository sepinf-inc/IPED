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

import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;

import iped.data.IItemReader;
import iped.parsers.util.ChatUtil;
import iped.parsers.util.LRUCache;
import iped.parsers.util.Messages;
import iped.parsers.vcard.VCardParser;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;
import iped.utils.EmojiUtil;
import iped.utils.SimpleHTMLEncoder;

public class ReportGenerator {

    private int minChatSplitSize = 6000000;

    private final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd"); //$NON-NLS-1$
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss XXX"); //$NON-NLS-1$
    private IItemSearcher searcher;
    private boolean firstFragment = true;
    private int currentMsg = 0;
    private LRUCache<String, byte[]> thumbTagCache = new LRUCache<String, byte[]>(1024);

    // ids of the messages already printed in the current chat fragment
    private final Set<Long> fragmentIds = new HashSet<>();

    private static final String emptyMD5 = "d41d8cd98f00b204e9800998ecf8427e";

    private String creatSpanTag(String text) {
        return "<span class=\"tooltiptext\">" + SimpleHTMLEncoder.htmlEncode(text) + "</span>";
    }

    ReportGenerator(IItemSearcher s) {
        this.searcher = s;
    }

    public int getNextMsgNum() {
        return currentMsg;
    }

    public void setMinChatSplitSize(int minChatSplitSize) {
        this.minChatSplitSize = minChatSplitSize;
    }

    private String format(String s) {
        if (s == null || s.isEmpty()) {
            return "-";
        }
        String ret = SimpleHTMLEncoder.htmlEncode(s.trim());

        // Keep line breaks present in the content, converting to an HTML <br>
        ret = ret.replaceAll("\n", "<br>\n");

        return ret;
    }

    public byte[] genarateContactHtml(Contact contact) {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, StandardCharsets.UTF_8)); // $NON-NLS-1$

        out.println("<!DOCTYPE html>\n" //$NON-NLS-1$
                + "<html>\n" //$NON-NLS-1$
                + "<head>\n" //$NON-NLS-1$
                + "	<title>" + contact.getUserId() + "</title>\n" //$NON-NLS-1$ //$NON-NLS-2$
                + "	<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />\n" //$NON-NLS-1$
                + "</head>\n" //$NON-NLS-1$
                + "<body>\n"); //$NON-NLS-1$

        if (contact.getAvatar() != null)
            out.println("<img src=\"data:image/jpg;base64," //$NON-NLS-1$
                    + ChatUtil.encodeBase64(contact.getAvatar())
                    + "\" width=\"112\"/><br>"); //$NON-NLS-1$
        out.println(Messages.getString("TelegramContact.ContactID") + " " + contact.getUserId());
        out.println("<br>" + Messages.getString("TelegramContact.FirstName") + " " + format(contact.getName()));
        out.println("<br>" + Messages.getString("TelegramContact.LastName") + " " + format(contact.getLastName()));
        out.println("<br>" + Messages.getString("TelegramContact.Username") + " " + format(contact.getUsername()));
        out.println("<br>" + Messages.getString("TelegramContact.Phone") + " " + format(contact.getPhone()));
        if (contact.isGroup()) {
            out.println("<br>[" + Messages.getString("TelegramContact.Group") + "]");
        } else if (contact.isChannel()) {
            out.println("<br>[" + Messages.getString("TelegramContact.Channel") + "]");
        }
        out.println("</body>\n</html>"); //$NON-NLS-1$

        out.flush();
        out.close();

        return bout.toByteArray();
    }

    public byte[] generateNextChatHtml(Chat c) {

        if ((!firstFragment && currentMsg == 0) || (currentMsg > 0 && currentMsg == c.getMessages().size()))
            return null;

        firstFragment = false;

        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, StandardCharsets.UTF_8));
        String title = c.getName();
        if (c.isGroup()) {
            title = Messages.getString("TelegramContact.Group") + ": " + title;
        } else if (c.isChannel()) {
            title = Messages.getString("TelegramContact.Channel") + ": " + title;
        } else {
            if (c.getC().getPhone() != null) {
                title += " (" + Messages.getString("TelegramContact.Phone") + " " + c.getC().getPhone() + ")";
            } else if (c.getC().getUsername() != null) {
                title += " (" + Messages.getString("TelegramContact.Username") + " " + c.getC().getUsername() + ")";
            }
        }

        printMessageFileHeader(out, title, c.getC().getAvatar(), c.isGroup(), c.isChannel(), c.isDeleted());

        if (currentMsg > 0)
            out.println("<div class=\"line\"><div class=\"date\">" //$NON-NLS-1$
                    + Messages.getString("ChatReport.ChatContinuation") + "</div></div>"); //$NON-NLS-1$ //$NON-NLS-2$

        fragmentIds.clear();
        String lastDate = null;
        while (currentMsg < c.getMessages().size()) {
            MessageMultiMedia mmm = c.getMessages().get(currentMsg++);

            Message m = mmm.getMessage();
            if (m != null) {
                String thisDate = null;
                if (m.getTimeStamp() != null) {
                    thisDate = dateFormat.format(m.getTimeStamp());
                }
                if (thisDate != null && (lastDate == null || !lastDate.equals(thisDate))) {
                    out.println("<div class=\"line\"><div class=\"date\">" //$NON-NLS-1$
                            + thisDate + "</div></div>"); //$NON-NLS-1$
                    lastDate = thisDate;
                }
                printMessage(out, m);
                fragmentIds.add(m.getId());

            }
            if (currentMsg != c.getMessages().size() && bout.size() >= minChatSplitSize) {
                out.println("<div class=\"line\"><div class=\"date\">" //$NON-NLS-1$
                        + Messages.getString("ChatReport.ChatContinues") + "</div></div>"); //$NON-NLS-1$ //$NON-NLS-2$
                break;
            }
        }

        printMessageFileFooter(out);
        out.flush();

        return EmojiUtil.replaceByImages(bout.toByteArray());
    }

    private TagHtml getThumbTag(Message m, String classnotfound) {
        byte[] thumb = m.getThumb();
        if (searcher != null && thumb == null) {
            String md5 = m.getMediaHash();
            if (md5 != null && !md5.isBlank() && !md5.equalsIgnoreCase(emptyMD5)) {
                if (thumbTagCache.containsKey(md5)) {
                    thumb = thumbTagCache.get(md5);
                } else {
                    IItemReader item = iped.parsers.util.Util.getFirstItem("md5:" + m.getMediaHash(), searcher);
                    if (item != null) {
                        thumb = item.getThumb();
                    }
                    thumbTagCache.put(md5, thumb);
                }
            }
        }

        TagHtml img;
        if (thumb != null) {
            img = new TagHtml("img");
            img.setAtribute("class", "thumb");
            img.setAtribute("src",
                    "data:image/jpg;base64," + ChatUtil.encodeBase64(thumb));
        } else {
            img = new TagHtml("div");
            img.setAtribute("class", classnotfound);
        }
        return img;
    }

    private void printVideo(PrintWriter out, Message message) {

        if (message.getMediaHash() != null) {

            printCheckbox(out, message.getMediaHash());

            TagHtml div = new TagHtml("div");
            if (message.getMediaComment() != null) {
                div.setAtribute("class", "tooltip");
                div.getInner().add(creatSpanTag(message.getMediaComment()));
            }

            TagHtml link = new TagHtml("a");
            link.setAtribute("onclick", "app.open('hash:" + message.getMediaHash() + "')");

            TagHtml img = getThumbTag(message, "videoImg");

            String reportSource = iped.parsers.util.Util.getExportPath(message.getMediaHash(),
                    message.getMediaExtension());
            String originalSource = iped.parsers.util.Util
                    .getSourceFileIfExists(message.getMediaItem()).orElse("");

            img.setAtribute("title", "Video");
            img.setAtribute("data-src1", format(reportSource));
            img.setAtribute("data-src2", format(originalSource));
            img.setAtribute("class", img.getAtribute("class") + " iped-video");

            link.getInner().add(img);

            div.getInner().add(link);


            out.println(div.toString());
            out.println("<br>");

        } else {
            out.println(getThumbTag(message, "videoImg").toString()); //$NON-NLS-1$
        }

    }

    private void printAudio(PrintWriter out, Message message) {

        TagHtml img = new TagHtml("div");
        img.setAtribute("title", "Audio");

        if (message.getMediaHash() != null) {

            printCheckbox(out, message.getMediaHash());

            TagHtml div = new TagHtml("div");
            if (message.getMediaComment() != null) {
                div.setAtribute("class", "tooltip");
                div.getInner().add(creatSpanTag(message.getMediaComment()));
            }

            TagHtml link = new TagHtml("a");
            link.setAtribute("onclick", "app.open('hash:" + message.getMediaHash() + "')");

            String reportSource = iped.parsers.util.Util.getExportPath(message.getMediaHash(),
                    message.getMediaExtension());
            String originalSource = iped.parsers.util.Util
                    .getSourceFileIfExists(message.getMediaItem()).orElse(null);

            if (reportSource != null) {
                img.setAtribute("data-src1", format(reportSource));
            }
            if (originalSource != null) {
                img.setAtribute("data-src2", format(originalSource));
            }
            img.setAtribute("class", "audioImg iped-audio");

            link.getInner().add(img);
            div.getInner().add(link);

            if (message.getMediaItem()!= null && message.getMediaItem().getMetadata().get(ExtraProperties.TRANSCRIPT_ATTR) != null) {
                TagHtml transcription = new TagHtml("span");
                StringBuilder transcriptionText = new StringBuilder();
                transcriptionText.append(Messages.getString("ReportGenerator.TranscriptionTitle"));

                String confidence = message.getMediaItem().getMetadata().get(ExtraProperties.CONFIDENCE_ATTR);
                if (confidence != null) {
                    float score = Float.valueOf(confidence) * 100;
                    transcriptionText.append(" [" + (int) score + "%]");
                }
                transcriptionText.append(": <i>");
                transcriptionText
                        .append(format(message.getMediaItem().getMetadata().get(ExtraProperties.TRANSCRIPT_ATTR)));
                transcriptionText.append("</i><br>");
                transcription.getInner().add(transcriptionText.toString());
                div.getInner().add(transcription);
            }

            out.println(div.toString());

        } else {
            img.setAtribute("class", "audioImg");
            out.println(img.toString());
        }

        out.println("<br>");

    }

    private void printImage(PrintWriter out, Message message) {
        printImage(out, message, false);
    }

    private void printImage(PrintWriter out, Message message, boolean isLink) {
        if (isLink) {
            out.print("<b>" + Messages.getString("TelegramReport.Link") + "</b><br>");
            if (message.getUrl() != null) {
                out.print(Messages.getString("TelegramReport.LinkURL") + ": " + format(message.getUrl()) + "<br>");
            }
            if (message.getLinkTitle() != null) {
                out.print(Messages.getString("TelegramReport.LinkTitle") + ": " + format(message.getLinkTitle())
                        + "<br>");
            }
        }
        if (message.getMediaHash() != null) {

            printCheckbox(out, message.getMediaHash());

            TagHtml div = new TagHtml("div");
            if (message.getMediaComment() != null) {
                div.setAtribute("class", "tooltip");
                div.getInner().add(creatSpanTag(message.getMediaComment()));
            }

            TagHtml link = new TagHtml("a");
            link.setAtribute("onclick", "app.open('hash:" + message.getMediaHash() + "')");
            String ref = iped.parsers.util.Util.getReportHref(message.getMediaItem());
            link.setAtribute("href", format(ref));

            TagHtml img = getThumbTag(message, "imageImg");

            String title = isLink ? "Link" : "Image";
            img.setAtribute("title", title);
            link.getInner().add(img);
            div.getInner().add(link);

            out.println(div.toString());

        } else if (!isLink) {
            out.println(getThumbTag(message, "imageImg").toString()); //$NON-NLS-1$
        }
        out.println("<br>");

    }

    private void printAttachment(PrintWriter out, Message message) {
        if (message.getMediaHash() != null) {

            printCheckbox(out, message.getMediaHash());

            TagHtml div = new TagHtml("div");
            if (message.getMediaComment() != null) {
                div.setAtribute("class", "tooltip");
                div.getInner().add(creatSpanTag(message.getMediaComment()));
            }

            TagHtml link = new TagHtml("a");
            link.setAtribute("onclick", "app.open('hash:" + message.getMediaHash() + "')");
            String ref = iped.parsers.util.Util.getReportHref(message.getMediaItem());
            link.setAtribute("href", format(ref));

            TagHtml img = getThumbTag(message, "attachImg");

            img.setAtribute("title", "Attachment");
            link.getInner().add(img);
            div.getInner().add(link);

            out.println(div.toString());

        } else {
            out.println(getThumbTag(message, "attachImg").toString()); //$NON-NLS-1$
        }
        out.println("<br>");

    }

    private void printGeoLocation(PrintWriter out, Message message) {
        // toDo better handling Geo locations
        out.println("Latitude: " + message.getLatitude() + "<br>");
        out.println("Longitude: " + message.getLongitude());
    }

    private void printCheckbox(PrintWriter out, String hash) {
        out.println("<input class=\"check\" type=\"checkbox\" onclick=\"app.check('hash:" + hash
                + "', this.checked)\" name=\"" + hash + "\" />");
    }

    private void printLink(PrintWriter out, Message message) {
        printImage(out, message, true);
    }

    private void printMessage(PrintWriter out, Message message) {

        out.println("<div class=\"line\" id=\"" + message.getId() + "\">");

        if (message.isFromMe()) {
            out.println("<div class=\"bbr\"><div class=\"outgoing to\">");
        } else {
            out.println("<div class=\"bbl\"><div class=\"aw\"><div class=\"awl\"></div></div><div class=\"incoming from\">");
        }
        if (message.isDeleted()) {
            out.println("<span class=\"recovered\">"); //$NON-NLS-1$
            out.print(format(message.getRecoveryString()));
            out.println("</span><br>"); //$NON-NLS-1$
        }

        Contact contact = message.getFrom();
        if (contact != null) {
            out.println("<span style=\"font-family: Arial; color: #b4c74b;\">" //$NON-NLS-1$
                    + format(contact.toString()) + "</span><br>");
        }
        if (message.isForwarded()) {
            printForwarded(out, message);
        }
        if (message.isReply()) {
            printQuote(out, message);
        }
        if (message.getType() != null && !message.getType().isEmpty()) {
            out.print(format(message.getType()) + "<br>");
        }
        if (message.getMediaMime() != null) {
            if (message.getMediaMime().equals("geo")) {
                printGeoLocation(out, message);
            } else if (message.getMediaMime().toLowerCase().startsWith("video")) {
                printVideo(out, message);
            } else if (message.getMediaMime().toLowerCase().startsWith("image")) {
                printImage(out, message);

            } else if (message.getMediaMime().toLowerCase().startsWith("audio")) {
                printAudio(out, message);
            } else if (message.getMediaMime().toLowerCase().startsWith("link")) {
                printLink(out, message);
            } else {
                printAttachment(out, message);
            }

        }

        PoolData poolData = message.getPoolData();
        if (poolData != null) {
            out.println("<b>" + Messages.getString("TelegramReport.Pool") + "</b><br>" + format(poolData.getTitle()));
            out.println("<ul>");
            for (String opt : poolData.getOptions()) {
                out.println("<li>" + format(opt) + "</li>");
            }
            out.println("</ul>");
        }

        boolean info = false;

        int expired = message.getExpiredMedia();
        if (expired >= 0) {
            out.print("<span class=\"info\">[ ");
            if (expired == 0) {
                out.print(Messages.getString("TelegramReport.ExpiredPhoto"));
            } else if (expired == 1) {
                out.print(Messages.getString("TelegramReport.ExpiredVideo"));
            } else {
                out.print(Messages.getString("TelegramReport.ExpiredMedia"));
            }
            out.println(" ]</span><br>");
            info = true;
        }

        int selfDestructTimer = message.getSelfDestructTimer();
        if (selfDestructTimer > 0) {
            out.print("<span class=\"info\">[ ");
            out.print(Messages.getString("TelegramReport.SelfDestructTimer", selfDestructTimer));
            out.println(" ]</span><br>");
            info = true;
        }
        
        if (message.getData() != null) {
            out.print(format(message.getData()));
            out.println("<br>");
        } else if (!info) {
            out.println("<br>");
        }

        if (!message.getChildPornSets().isEmpty()) {
            out.print("<p><i>" + Messages.getString("TelegramReport.FoundInPedoHashDB") + " "
                    + message.getChildPornSets().toString() + "</i></p>");
        }

        out.println("<span class=\"time\">");
        if (message.getEditDate() != null) {
            out.println(Messages.getString("WhatsAppReport.EditedOn") + " " + timeFormat.format(message.getEditDate()) + "<br>");
        }
        if (message.getTimeStamp() != null) {
            out.println(timeFormat.format(message.getTimeStamp()) + " &nbsp;");
        }
        if (message.getStatus() != null) {
            switch (message.getStatus()) {
                case UNSENT:
                    out.print("<div class=\"unsent\"></div>");
                    break;
                case SENT:
                    out.print("<div class=\"sent\"></div>");
                    break;
                case VIEWED:
                    out.print("<div class=\"viewed\"></div>");
                    break;
            }
        }
        out.println("</span>");

        if (message.isFromMe()) {
            out.println("</div><div class=\"aw\"><div class=\"awr\"></div></div>");
        } else {
            out.println("</div>");
        }

        out.println("</div></div>");

        printReactions(out, message);
    }

    private void printForwarded(PrintWriter out, Message message) {
        String from = message.getForwardedFromName();
        Contact contact = message.getForwardedFrom();
        if (contact != null && (from == null || StringUtils.isNotBlank(contact.getFullname()))) {
            from = contact.toString();
        }
        out.print("<img class=\"fwd\"><span class=\"fwd\">" + Messages.getString("UfedChatParser.Forwarded"));
        if (from != null) {
            out.print(" " + Messages.getString("UfedChatParser.Forwarded.From") + " " + format(from));
        }
        if (message.getForwardedDate() != null) {
            out.print(" [" + timeFormat.format(message.getForwardedDate()) + "]");
        }
        out.println("</span><br>");
    }

    private void printQuote(PrintWriter out, Message message) {
        String quoteClass = "quoteBlock " + (message.isFromMe() ? "quoteTo" : "quoteFrom");
        Message quoted = message.getQuotedMessage();
        String quoteMsg = StringUtils.isNotBlank(message.getQuoteText()) ? format(message.getQuoteText()) : "";

        if (quoted == null) {
            // replied message not in the database, or of another chat: only the quoted part may be known
            out.println("<div class=\"" + quoteClass + "\"><span class=\"quoteUser\">"
                    + Messages.getString("WhatsAppReport.QuoteNotFound") + "</span><br><span class=\"quoteMsg\">"
                    + quoteMsg + "</span></div>");
            return;
        }

        byte[] quoteThumb = null;
        String mime = quoted.getMediaMime() == null ? "" : quoted.getMediaMime().toLowerCase();
        if (quoteMsg.isEmpty()) {
            if (mime.startsWith("image")) {
                quoteMsg = "\uD83D\uDDBC " + Messages.getString("WhatsAppReport.Photo");
            } else if (mime.startsWith("video")) {
                quoteMsg = "\uD83D\uDCF9 " + Messages.getString("WhatsAppReport.Video");
            } else if (mime.startsWith("audio")) {
                quoteMsg = "\uD83C\uDFA7 " + Messages.getString("WhatsAppReport.Audio");
            } else if (mime.startsWith("link")) {
                quoteMsg = Messages.getString("TelegramReport.Link");
            } else if (mime.equals("geo")) {
                quoteMsg = "\uD83D\uDCCD " + quoted.getLatitude() + ", " + quoted.getLongitude();
            } else if (!mime.isEmpty()) {
                quoteMsg = "\uD83D\uDCC4 " + Messages.getString("WhatsAppReport.Document");
            }
            String text = StringUtils.firstNonBlank(quoted.getData(), quoted.getType());
            if (text != null) {
                quoteMsg += (quoteMsg.isEmpty() ? "" : "<br>") + format(text);
            }
        }
        if (mime.startsWith("image") || mime.startsWith("video")) {
            quoteThumb = quoted.getThumb();
        }

        // messages of previous fragments are not in this page
        String quoteClick = fragmentIds.contains(quoted.getId()) ? " onclick=\"goToAnchorId(" + quoted.getId() + ");\"" : "";
        String quoteUser = quoted.getFrom() != null ? format(quoted.getFrom().toString()) : "";

        out.print("<div class=\"" + quoteClass + "\"" + quoteClick + ">");
        out.print("<div class=\"quoteContent\">");
        out.print("<div class=\"quoteMsg\">");
        out.print("<span class=\"quoteUser\">" + quoteUser + "</span><br>");
        out.print(quoteMsg);
        out.print("</div>");
        if (quoteThumb != null) {
            out.print("<img class=\"quoteImg\" src=\"data:image/jpg;base64," + ChatUtil.encodeBase64(quoteThumb) + "\">");
        }
        out.println("</div></div>");
    }

    private void printReactions(PrintWriter out, Message message) {
        List<Reaction> reactions = message.getReactions();
        if (reactions.isEmpty()) {
            return;
        }
        Set<String> labels = new LinkedHashSet<>();
        StringBuilder details = new StringBuilder();
        int count = 0;
        for (Reaction r : reactions) {
            String label;
            String detail;
            if (r.getEmoji() != null) {
                label = detail = format(r.getEmoji());
            } else if (r.isPaid()) {
                label = detail = "\u2B50";
            } else if (r.getImage() != null) {
                label = detail = "<img class=\"customEmoji\" src=\"data:image/jpg;base64," + ChatUtil.encodeBase64(r.getImage()) + "\">";
            } else {
                label = "[" + Messages.getString("TelegramReport.CustomEmoji") + "]";
                detail = "[" + Messages.getString("TelegramReport.CustomEmoji") + " " + r.getCustomEmojiId() + "]";
            }
            labels.add(label);
            count += r.getCount();

            if (details.length() > 0) {
                details.append("<br>");
            }
            details.append(detail);
            if (r.getCount() > 1 || r.getFrom() == null) {
                // stars of a paid reaction, or reactions whose authors are unknown
                details.append(' ').append(r.getCount());
            }
            if (r.getFrom() != null) {
                details.append(' ').append(format(r.getFrom().toString()));
            }
            if (r.getDate() != null) {
                details.append(" [").append(timeFormat.format(r.getDate())).append("]");
            }
        }

        out.print("<div class=\"reaction " + (message.isFromMe() ? "to" : "from") + "\">");
        for (String label : labels) {
            out.print(label);
        }
        if (count > labels.size()) {
            out.print(count);
        }
        out.print("<span class=\"tt\">" + details + "</span>");
        out.println("</div><br>");
    }

    private static void printMessageFileHeader(PrintWriter out, String title, byte[] avatar,
            boolean isGroup, boolean isChannel, boolean isDeleted) {
        out.println("<!DOCTYPE html>\n"
                + "<html>\n"
                + "<head>\n"
                + "	<title>" + title + "</title>\n"
                + "	<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />\n"
                + "	<meta name=\"viewport\" content=\"width=device-width\" />\n"
                + "     <meta charset=\"UTF-8\" />\n"
                + "<link rel=\"icon\" href=\""
                + ChatUtil.getImageResourceAsEmbedded("img/telegram.png") + "\">\n"
                + "<style>\n" + ChatUtil.readResourceAsString("css/chat.css")
                + ChatUtil.readResourceAsString("css/tooltip.css") + "\n</style>\n" + "<script>"
                + ChatUtil.readResourceAsString("js/chat.js") + "</script>"
                + VCardParser.HTML_STYLE + "</head>\n"
                + "<style>.check {vertical-align: top;}</style>" + "<body style='background-image:url("
                + ChatUtil.getImageResourceAsEmbedded("img/telegramwallpaper.jpg")
                + ")'>\n" + "<div id=\"topbar\" class='telegram'>\n"
                + "	<span class=\"left\">"
                + " &nbsp; ");

        if (avatar != null) {
            out.println("<img src=\"data:image/jpg;base64," + ChatUtil.encodeBase64(avatar)
                    + "\" width=\"60\" height=\"60\" style=\"vertical-align:middle; margin-right:8px;\"/>");

        }
        out.println(title + "</span>");
        out.print(ChatUtil.getNavControls());
        out.println("</div>\n<div id=\"conversation\">\n");

        if (isDeleted && (isGroup || isChannel)) {
            out.print("<div class=\"line\"><div class=\"recoveredChat\">");
            if (isGroup) {
                out.print(Messages.getString("TelegramReport.RecoveredGroup"));
            } else {
                out.print(Messages.getString("TelegramReport.RecoveredChannel"));
            }
            out.println("</div></div>");
        }
    }

    private static void printMessageFileFooter(PrintWriter out) {
        out.println("	<br /><br /><br />\n" //$NON-NLS-1$
                + "</div>\n" //$NON-NLS-1$
                + "<div id=\"lastmsg\">&nbsp;</div>\n" //$NON-NLS-1$
                + "</body>\n" //$NON-NLS-1$
                + "</html>"); //$NON-NLS-1$
    }

}
