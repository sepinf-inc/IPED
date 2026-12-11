package iped.parsers.skype;

import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.UnsupportedEncodingException;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;

import org.apache.tika.metadata.Metadata;
import org.xml.sax.ContentHandler;

import iped.data.IItemReader;
import iped.parsers.skype.v8.SkypeContactV8;
import iped.parsers.skype.v8.SkypeConversationV14;
import iped.parsers.skype.v8.SkypeMessageV12;
import iped.parsers.util.ChildPornHashLookup;
import iped.parsers.util.Messages;
import iped.parsers.util.Util;
import iped.properties.BasicProps;
import iped.search.IItemSearcher;
import iped.utils.SimpleHTMLEncoder;

/**
 * Classe responsável por gerar a representação HTML dos registros encontrados
 * pelo SkypeParser
 *
 * @author Patrick Dalla Bernardina patrick.pdb@pf.gov.br
 */
public class ReportGenerator {

    private static final String NEW_ROW = "<TR><TD>";
    private static final String CLOSE_ROW = "</TD></TR>";
    private static final String NEW_COL = "</TD><TD>";

    ContentHandler handler;
    Metadata metadata;
    String skypeName;

    public ReportGenerator(ContentHandler handler, Metadata metadata, String skypeName) {
        this.handler = handler;
        this.metadata = metadata;
        this.skypeName = skypeName;
    }

    public void startDocument(PrintWriter out) {
        out.println("<!DOCTYPE html>");
        out.println("<HTML>");
        out.println("<HEAD>");
        out.print("<meta charset=\"UTF-8\">");
        out.println("<style>" +
                "TABLE {  border-collapse: collapse; font-family: Arial, sans-serif; } "
                + "TH { border: solid; font-weight: bold; text-align: center; background-color:#AAAAAA; foreground-color:#FFFFFF; } "
                + "TR { vertical-align: middle; } "
                + ".rb { background-color:#E7E7E7; vertical-align: middle; } "
                + ".rr {  background-color:#FFFFFF; vertical-align: middle; } "
                + "TD { border: solid; border-width: thin; padding: 3px; text-align: left; vertical-align: middle; word-wrap: break-word; } "
                + ".e { display: table-cell; border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 150px; font-family: monospace; } "
                + ".a { display: table-cell; border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 110px; } "
                + ".b { display: table-cell; border: solid; border-width: thin; padding: 3px; text-align: left; vertical-align: middle; word-wrap: break-word; word-break: break-all; width: 450px; } "
                + ".z { display: table-cell; border: solid; border-width: thin; padding: 3px; text-align: left; vertical-align: middle; word-wrap: break-word; word-break: break-all; width: 160px; } "
                + ".c { display: table-cell; border: solid; border-width: thin; padding: 3px; text-align: right; vertical-align: middle; word-wrap: break-word;  width: 110px; } "
                + ".h { display: table-cell; border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 110px; }"
                + ".check {vertical-align: top; }"
                + " TD:hover[onclick]{background-color:#F0F0F0; cursor:pointer} "
                + "</style>");
        out.println("</HEAD>");
        out.println("<BODY>");
    }

    public void endDocument(PrintWriter out) {
        out.println("</BODY></HTML>");
    }

    public byte[] generateSkypeConversationHtml(SkypeConversation c) throws UnsupportedEncodingException {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, "UTF-8"));

        startDocument(out);
        out.println("<TABLE>");

        out.println("<TR><TH>" + Messages.getString("SkypeReport.Attribute") + "</TH><TH>"
                + Messages.getString("SkypeReport.Value") + "</TH></TR>");
        out.println(NEW_ROW + "ID" + NEW_COL + FormatUtil.format(c.getId()) + CLOSE_ROW);
        out.println(NEW_ROW + "Nome do chat" + NEW_COL + FormatUtil.format(c.getDisplayName()) + CLOSE_ROW);
        out.println(NEW_ROW + "Criado em:" + NEW_COL + FormatUtil.format(c.getCreationDate()) + CLOSE_ROW);
        out.println(
                NEW_ROW + "Data da última atividade:" + NEW_COL + FormatUtil.format(c.getLastActivity()) + CLOSE_ROW);
        out.println("</TABLE>");

        out.println("<P>" + Messages.getString("SkypeReport.Messages") + ":</P>");
        out.println("<TABLE>");
        out.println("<TR>"
                + "<TH>" + Messages.getString("SkypeReport.ID") + "</TH>"
                + "<TH>" + Messages.getString("SkypeReport.Date") + "</TH>"
                + "<TH>" + Messages.getString("SkypeReport.Author") + "</TH>"
                + "<TH>" + Messages.getString("SkypeReport.Recipient") + "</TH>"
                + "<TH>" + Messages.getString("SkypeReport.Content") + "</TH>"
                /*
                 * + "<TH>Enviada?</TH>" + "<TH>Entregue?</TH>"
                 */ + "<TH>" + Messages.getString("SkypeReport.EditedBy") + "</TH>"
                + "<TH>" + Messages.getString("SkypeReport.EditedDate") + "</TH>"
                + "<TH>" + Messages.getString("SkypeReport.RemoteID") + "</TH>");

        if (c instanceof SkypeConversationV14) {
            out.println("<TH>JSON</TH>");
        }

        out.println("</TR>");

        int i = 0;
        for (SkypeMessage sm : c.getMessages()) {
            i++;

            // boolean destaque=(i%2)==0;
            boolean destaque = sm.isFromMe();// skypeName.equals(sm.getAutor());

            out.println("<TR id=\"" + sm.getId() + "\" class='" + (destaque ? "rb" : "rr") + "'>"
                    + "<TD>" + FormatUtil.format(sm.getId()) + "</TD>"
                    + "<TD>" + FormatUtil.format(sm.getData()) + "</TD>"
                    + "<TD>" + FormatUtil.format(sm.getAutor()) + "</TD>");
            out.print("<TD>" + FormatUtil.format(sm.getDestino()) + "</TD>");
            if (sm.getAnexoUri() != null && sm.getAnexoUri().getCacheFile() != null) {
                out.print("<TD>");
                try {
                    IItemReader item = sm.getAnexoUri().getCacheFile();
                    byte[] thumb = item.getThumb();
                    String query = BasicProps.HASH + ":" + item.getHash();
                    String exportPath = iped.parsers.util.Util.getExportPath(item);
                    out.println("<input class=\"check\" type=\"checkbox\" onclick=app.check(\"" + query
                            + "\",this.checked) name=\"" + item.getHash() + "\" />");
                    out.println("<a onclick=app.open(\"" + query + "\") ");
                    out.println(" href=\"" + FormatUtil.format(exportPath) + "\">");
                    if (thumb != null) {
                        out.print("<img height=\"100\" width=\"100\" src=\"data:image/jpg;charset=utf-8;base64,"
                                + Base64.getEncoder().encodeToString(thumb) + "\"/>");
                    }
                    out.print("<div>" + Messages.getString("SkypeReport.ImageCacheMsg") + "</div>");
                    out.println("</a>");
                    List<String> hashSets = ChildPornHashLookup.lookupHash(item.getHash());
                    if (!hashSets.isEmpty()) {
                        out.print("<div><i>" + Messages.getString("ChatReport.FoundInPedoHashDB") + " " + hashSets.toString()
                                + "</i></div>");
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    out.print("</TD>");
                }
            } else {
                out.print("<TD>" + FormatUtil.format(sm.getConteudo()) + "</TD>");
            }
            if (sm instanceof SkypeMessageV12) {
                out.println("<td>");
                out.println(FormatUtil.format(((SkypeMessageV12) sm).getJSONdata()));
                out.println("</td>");
            }

            /*
             * out.print("<TD>"+sm.isEnviada()+"</TD>");
             * out.print("<TD>"+sm.isRecebidaNoDestino()+"</TD>");
             */ out.print("<TD>" + FormatUtil.format(sm.getEditor()) + "</TD>");
            if (sm.getDataEdicao() != null) {
                out.print("<TD>" + FormatUtil.format(sm.getDataEdicao()) + "</TD>");
            } else {
                out.print("<TD> - </TD>");
            }
            out.print("<TD>" + sm.getIdRemoto() + "</TD>");
            out.print("</TR>");
        }

        out.println("</TABLE>");

        if (c instanceof SkypeConversationV14) {
            out.println("<p>JSON:</p>");
            out.println("<p>");
            out.println(FormatUtil.format(((SkypeConversationV14) c).getJSONdata()));
            out.println("</p>");
        }

        endDocument(out);

        out.flush();
        return bout.toByteArray();
    }

    public byte[] generateSkypeContactHtml(SkypeContact c) throws UnsupportedEncodingException {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, "UTF-8"));

        startDocument(out);

        try {
            out.println("<P>" + "Dados do usuário:" + FormatUtil.format(c.getSkypeName()) + "</P>");
            byte b[] = c.getAvatar();
            if (b != null) {
                out.println("<P>" + Messages.getString("SkypeReport.Avatar")
                        + "<br><img src=\"data:image/jpg;charset=utf-8;base64," + Base64.getEncoder().encodeToString(b)
                        + "\" title=\"File\"/> </P>");
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        out.println("<TABLE>");
        out.println("<TR><TH>" + Messages.getString("SkypeReport.Attribute") + "</TH><TH>"
                + Messages.getString("SkypeReport.Value") + "</TH></TR>");
        out.println(
                NEW_ROW + Messages.getString("SkypeReport.ID") + NEW_COL + FormatUtil.format(c.getId()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.SkypeID") + NEW_COL + FormatUtil.format(c.getSkypeName())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.ProfileDate") + NEW_COL
                + FormatUtil.format(c.getProfileDate()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.FullName") + NEW_COL + FormatUtil.format(c.getFullName())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.DisplayName") + NEW_COL
                + FormatUtil.format(c.getDisplayName()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.BirthDate") + NEW_COL + FormatUtil.format(c.getBirthday())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.City") + NEW_COL + FormatUtil.format(c.getCity())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.About") + NEW_COL + FormatUtil.format(c.getAbout())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.PstnNum") + NEW_COL + FormatUtil.format(c.getPstnNumber())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Phone") + NEW_COL
                + FormatUtil.format(c.getAssignedPhone()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Email") + NEW_COL + FormatUtil.format(c.getEmail())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.AvatarDate") + NEW_COL
                + FormatUtil.format(c.getAvatarDate()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.LastOnlineDate") + NEW_COL
                + FormatUtil.format(c.getLastOnlineDate()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.LastContactedDate") + NEW_COL
                + FormatUtil.format(c.getLastUsed()) + CLOSE_ROW);

        out.println("</TABLE>");

        if (c instanceof SkypeContactV8) {
            out.println("<p>JSON:</p>");
            out.println("<p>");
            out.println(FormatUtil.format(((SkypeContactV8) c).getJSONdata()));
            out.println("</p>");
        }

        endDocument(out);

        out.flush();
        return bout.toByteArray();
    }

    public byte[] generateSkypeMessageHtml(SkypeMessage sm) throws UnsupportedEncodingException {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, "UTF-8"));

        startDocument(out);

        out.println("<TABLE>");
        out.println("<TR><TH>" + Messages.getString("SkypeReport.Attribute") + "</TH><TH>"
                + Messages.getString("SkypeReport.Value") + "</TH></TR>");
        out.println(
                NEW_ROW + Messages.getString("SkypeReport.ID") + NEW_COL + FormatUtil.format(sm.getId()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Date") + NEW_COL + FormatUtil.format(sm.getData())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Author") + NEW_COL + FormatUtil.format(sm.getAutor())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Recipient") + NEW_COL + FormatUtil.format(sm.getDestino())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Content") + NEW_COL + FormatUtil.format(sm.getConteudo())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.ChatName") + NEW_COL
                + FormatUtil.format(sm.getConversation().getChatName()) + CLOSE_ROW);
        /*
         * out.println("<TR><TD>Enviada?</TD><TD>"+sm.isEnviada()+CLOSE_ROW);
         * out.println("<TR><TD>Entregue?</TD><TD>"+sm.isRecebidaNoDestino()+CLOSE_ROW);
         */ if (sm.getDataEdicao() != null) {
            out.println(NEW_ROW + Messages.getString("SkypeReport.EditedBy") + NEW_COL
                    + FormatUtil.format(sm.getEditor()) + CLOSE_ROW);
            out.println(NEW_ROW + Messages.getString("SkypeReport.EditedDate") + NEW_COL
                    + FormatUtil.format(sm.getDataEdicao()) + CLOSE_ROW);
        }
        out.println(NEW_ROW + Messages.getString("SkypeReport.RemoteID") + NEW_COL + sm.getIdRemoto() + CLOSE_ROW);
        out.println("</TABLE>");

        if (sm.getAnexoUri() != null && sm.getAnexoUri().getCacheFile() != null) {
            try {
                byte[] b = sm.getAnexoUri().getCacheFile().getThumb();
                out.print(Messages.getString("SkypeReport.ImageCacheMsg")
                        + ":<br/><img src=\"data:image/jpg;charset=utf-8;base64,"
                        + Base64.getEncoder().encodeToString(b) + "\"/></TD>");
            } catch (Exception e) {
                // TODO Auto-generated catch block
                e.printStackTrace();
            }
        }

        endDocument(out);

        out.flush();
        return bout.toByteArray();

    }

    public byte[] generateSkypeTransferenciaHtml(SkypeFileTransfer c, IItemSearcher searcher)
            throws UnsupportedEncodingException {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, "UTF-8"));

        startDocument(out);
        out.println("<TABLE>");
        out.println("<TR><TH>" + Messages.getString("SkypeReport.Attribute") + "</TH><TH>"
                + Messages.getString("SkypeReport.Value") + "</TH></TR>");
        out.println(NEW_ROW + Messages.getString("SkypeReport.TypeDescr") + NEW_COL
                + FormatUtil.format(c.getTypeDescr()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.ID") + NEW_COL + c.getId() + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.FileName") + NEW_COL + FormatUtil.format(c.getFilename())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.FullPath") + NEW_COL + FormatUtil.format(c.getFilePath())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.From") + NEW_COL + FormatUtil.format(c.getFrom())
                + CLOSE_ROW);
        if (c.getType() == 3) {
            out.println(NEW_ROW + Messages.getString("SkypeReport.Recipient") + NEW_COL
                    + Messages.getString("SkypeReport.Chat") + ": "
                    + FormatUtil.format(c.getConversation().getId() + " -- "
                            + c.getConversation().getDisplayName())
                    + "<BR/>");

            out.println(Messages.getString("SkypeReport.Participants") + "<br/>");
            if (c.getConversation().getParticipantes() != null) {
                for (Iterator iterator = c.getConversation().getParticipantes().iterator(); iterator.hasNext();) {
                    String part = (String) iterator.next();
                    out.println(FormatUtil.format(part) + "<br/>");
                }
            }

            out.println(CLOSE_ROW);
        } else {
            out.println(NEW_ROW + Messages.getString("SkypeReport.Recipient") + NEW_COL + FormatUtil.format(c.getTo())
                    + CLOSE_ROW);
        }

        out.println(NEW_ROW + Messages.getString("SkypeReport.StartDate") + NEW_COL + FormatUtil.format(c.getStart())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.AcceptDate") + NEW_COL + FormatUtil.format(c.getAccept())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.FinishDate") + NEW_COL + FormatUtil.format(c.getFinish())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.FileSize") + NEW_COL + c.getFileSize() + CLOSE_ROW);
        out.println(
                NEW_ROW + Messages.getString("SkypeReport.SentBytes") + NEW_COL + c.getBytesTransferred() + CLOSE_ROW);
        if (c.getConversation() != null) {
            out.println(NEW_ROW + Messages.getString("SkypeReport.ChatID") + NEW_COL
                    + FormatUtil.format(c.getConversation().getId() + " -- " + c.getConversation().getDisplayName())
                    + CLOSE_ROW);
        } else {
            out.println(NEW_ROW + Messages.getString("SkypeReport.ChatID") + NEW_COL
                    + Messages.getString("SkypeReport.Empty") + CLOSE_ROW);
        }
        out.println("</TABLE>");

        insertLinkAndThumb(out, c, searcher);

        endDocument(out);

        out.flush();
        return bout.toByteArray();
    }

    private void insertLinkAndThumb(PrintWriter out, SkypeFileTransfer c, IItemSearcher searcher) {

        IItemReader item = c.getItem();
        if (item != null) {
            String query = c.getItemQuery();
            out.println("<p>" + Messages.getString("SkypeReport.LikelyFile") + "<br>");
            String quotedQuery = SimpleHTMLEncoder.htmlEncode("\"" + query.replace("\"", "\\\"") + "\"");
            out.println(
                    "<input class=\"check\" type=\"checkbox\" onclick=\"app.check(" + quotedQuery + ",this.checked)\"");
            List<IItemReader> result = Util.getItems(query, searcher);
            if (result != null && !result.isEmpty()) {
                out.println(" name=\"" + result.get(0).getHash() + "\"");
            }
            out.println(" />");
            out.println("<a onclick=\"app.open(" + quotedQuery + ")\" ");
            if (result != null && !result.isEmpty()) {
                String exportPath = Util.getExportPath(result.get(0));
                if (!exportPath.isEmpty())
                    out.println("href=\"" + FormatUtil.format(exportPath) + "\"");
            }
            out.println(">" + SimpleHTMLEncoder.htmlEncode(query));
            byte[] thumb = item.getThumb();
            if (thumb != null)
                out.println("<br><img style=\"max-width:300px;max-height:300px\" src=\"data:image/jpg;charset=utf-8;base64,"
                        + Base64.getEncoder().encodeToString(thumb) + "\"/>");
            out.println("</a></p>");

            List<String> hashSets = ChildPornHashLookup.lookupHash(item.getHash());
            if (!hashSets.isEmpty()) {
                out.print("<div><i>" + Messages.getString("ChatReport.FoundInPedoHashDB") + " " + hashSets.toString()
                        + "</i></div>");
            }
        }
    }

    public byte[] generateSkypeAccountHtml(SkypeAccount a, int contactCount, int transferCount, int msgCount)
            throws UnsupportedEncodingException {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        PrintWriter out = new PrintWriter(new OutputStreamWriter(bout, "UTF-8"));

        startDocument(out);

        try {
            out.println(
                    "<P>" + Messages.getString("SkypeReport.UserData") + FormatUtil.format(a.getSkypeName()) + "</P>");
            byte b[] = a.getAvatar();
            if (b != null) {
                out.println("<P>" + Messages.getString("SkypeReport.Avatar")
                        + "<br><img src=\"data:image/jpg;charset=utf-8;base64," + Base64.getEncoder().encodeToString(b)
                        + "\" title=\"File\"/> </P>");
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        out.println("<TABLE>");
        out.println("<TR><TH>" + Messages.getString("SkypeReport.Attribute") + "</TH><TH>"
                + Messages.getString("SkypeReport.Value") + "</TH></TR>");
        out.println(
                NEW_ROW + Messages.getString("SkypeReport.ID") + NEW_COL + FormatUtil.format(a.getId()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Mood") + NEW_COL + FormatUtil.format(a.getMood())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.MoodDate") + NEW_COL
                + FormatUtil.format(a.getMoodTimestamp()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.AvatarDate") + NEW_COL
                + FormatUtil.format(a.getAvatarTimestamp()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.SkypeID") + NEW_COL + FormatUtil.format(a.getSkypeName())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.ProfileDate") + NEW_COL
                + FormatUtil.format(a.getProfileTimestamp()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.FullName") + NEW_COL + FormatUtil.format(a.getFullname())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.BirthDate") + NEW_COL + FormatUtil.format(a.getBirthday())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.About") + NEW_COL + FormatUtil.format(a.getAbout())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Country") + NEW_COL + FormatUtil.format(a.getCountry())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Province") + NEW_COL + FormatUtil.format(a.getProvince())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.City") + NEW_COL + FormatUtil.format(a.getCity())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.Email") + NEW_COL + FormatUtil.format(a.getEmail())
                + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.HomePhone") + NEW_COL
                + FormatUtil.format(a.getPhoneHome()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.OfficePhone") + NEW_COL
                + FormatUtil.format(a.getPhoneOffice()) + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.MobilePhone") + NEW_COL
                + FormatUtil.format(a.getPhoneMobile()) + CLOSE_ROW);
        out.println("</TABLE>");
        out.println("<BR>");
        out.println("<TABLE>");
        out.println("<TR><TH>" + Messages.getString("SkypeReport.TotalCount") + "</TH></TR>");
        out.println(NEW_ROW + Messages.getString("SkypeReport.ContactCount") + " " + contactCount + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.MessageCount") + " " + msgCount + CLOSE_ROW);
        out.println(NEW_ROW + Messages.getString("SkypeReport.TransferCount") + " " + transferCount + CLOSE_ROW);
        out.println("</TABLE>");

        endDocument(out);

        out.flush();
        return bout.toByteArray();
    }

}
