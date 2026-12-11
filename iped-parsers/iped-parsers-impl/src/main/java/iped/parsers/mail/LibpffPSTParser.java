package iped.parsers.mail;

import iped.utils.CharsetUtil;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.stream.Collectors;

import org.apache.tika.config.Field;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.microsoft.rtf.RTFParser;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.standard.StandardParser;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.Messages;
import iped.parsers.util.MetadataUtil;
import iped.parsers.util.Util;
import iped.properties.ExtraProperties;
import iped.utils.IOUtil;
import iped.utils.SimpleHTMLEncoder;

public class LibpffPSTParser extends AbstractParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;
    /**
     * 
     */
    private static Logger LOGGER = LoggerFactory.getLogger(LibpffPSTParser.class);
    private static Set<MediaType> SUPPORTED_TYPES = Collections.singleton(MediaType.application("vnd.ms-outlook-pst"));

    private static String TOOL_NAME = "pffexport";

    public static final String TOOL_PATH_PROP = TOOL_NAME + ".path";
    private String TOOL_PATH = System.getProperty(TOOL_PATH_PROP, "");

    private static String[] OUT_SUFFIX = { ".export", ".orphans", ".recovered" };
    private static String[] ROOT_NAME = { "[root]", "[orphans]", "[recovered]" };

    private static String[] types = { "Message", "Attachment", "Contact", "Meeting", "Task", "Appointment", "Activity",
            "Note", "Feed", "Document" };

    private static boolean tested = false;

    private ParseContext context;
    private EmbeddedDocumentExtractor extractor;
    private ContentHandler handler;
    private boolean extractOnlyDeleted = false;
    private boolean extractOnlyActive = false;
    private int virtualId = -1;

    private SimpleDateFormat df = new SimpleDateFormat("MMM dd, yyyy HH:mm:ss", Locale.US);
    private boolean deleted = false;

    @Field
    public void setExtractOnlyDeleted(boolean extractOnlyDeleted) {
        this.extractOnlyDeleted = extractOnlyDeleted;
    }

    @Field
    public void setExtractOnlyActive(boolean extractOnlyActive) {
        this.extractOnlyActive = extractOnlyActive;
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {

        synchronized (this.getClass()) {
            if (!tested)
                try {
                    String[] cmd = { TOOL_PATH + TOOL_NAME, "-V" };
                    Process p = Runtime.getRuntime().exec(cmd);
                    p.waitFor();
                    if (p.exitValue() != 0)
                        throw new Exception();

                    BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), CharsetUtil.NATIVE));
                    String version = reader.readLine().replace(TOOL_NAME + " ", "");
                    if (version.compareToIgnoreCase("20130722") < 0)
                        LOGGER.error(" Old version " + version
                                + " of pffexport (libpff) detected: OST 2013 files will NOT be parsed!");

                } catch (Exception e) {
                    LOGGER.error("Error testing pffexport (libpff): Outlook OST 2013 files will NOT be parsed!");
                    SUPPORTED_TYPES = Collections.EMPTY_SET;
                }
            tested = true;
        }

        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        if (SUPPORTED_TYPES.isEmpty())
            return;
        LibpffPSTParser pffParser = new LibpffPSTParser();
        pffParser.setExtractOnlyDeleted(extractOnlyDeleted);
        pffParser.setExtractOnlyActive(extractOnlyActive);
        pffParser.safeparse(stream, handler, metadata, context);
    }

    public void safeparse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        this.context = context;
        this.handler = handler;
        extractor = context.get(EmbeddedDocumentExtractor.class, new ParsingEmbeddedDocumentExtractor(context));

        String fileName = metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
        ItemInfo itemInfo = context.get(ItemInfo.class);
        if (itemInfo != null)
            fileName = itemInfo.getPath();

        df.setTimeZone(TimeZone.getTimeZone("UTC"));
        df.setLenient(true);

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();

        TemporaryResources tmp = new TemporaryResources();
        File tmpFile = File.createTempFile("iped", ".tmp");
        Process p = null;
        try {
            TikaInputStream tis = TikaInputStream.get(stream, tmp);
            File file = tis.getFile();

            String extractionMode = "all";
            if (extractOnlyDeleted)
                extractionMode = "recovered";
            else if (extractOnlyActive)
                extractionMode = "items";

            String[] cmd = { TOOL_PATH + TOOL_NAME, "-m", extractionMode, "-f", "html", "-t", tmpFile.getAbsolutePath(),
                    file.getAbsolutePath() };
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();

            // p.waitFor();
            Util.waitFor(p, xhtml);

            for (int i = 0; i < OUT_SUFFIX.length; i++) {
                File outDir = new File(tmpFile.getAbsolutePath() + OUT_SUFFIX[i]);
                if (outDir.exists()) {
                    deleted = (i == 0) ? false : true;
                    int folder = processFolder(ROOT_NAME[i], -1);
                    walkFolder(outDir, folder);
                }
            }

        } catch (InterruptedException e) {
            if (extractOnlyDeleted)
                LOGGER.error("Recovery of deleted emails was interrupted on " + fileName + " " + e.toString());
            else
                LOGGER.error("Extraction of emails was interrupted on " + fileName + " " + e.toString());

            throw new TikaException(this.getClass().getSimpleName() + " interrupted", e);

        } finally {
            if (p != null)
                p.destroyForcibly();
            tmpFile.delete();
            tmp.close();
        }

        xhtml.endDocument();

    }

    private void walkFolder(File dir, int parent) throws SAXException, IOException, InterruptedException {

        for (File file : dir.listFiles()) {
            if (Thread.currentThread().isInterrupted())
                throw new InterruptedException("Parsing interrupted");

            try {
                String fileName = file.getName();

                boolean isObject = false;
                for (int i = 0; i < types.length; i++) {
                    if (file.isDirectory() && fileName.startsWith(types[i])
                            && fileName.length() == types[i].length() + 5) {
                        try {
                            Integer.parseInt(fileName.substring(types[i].length()));

                            isObject = true;
                            if (i != 1) {
                                handleObject(file, parent);
                                try {
                                    IOUtil.deleteDirectory(file);
                                } catch (Exception e) {
                                }

                            } else
                                walkFolder(file, parent);

                        } catch (NumberFormatException ne) {
                        }

                    }
                }

                if (!isObject) {
                    if (file.isDirectory()) {
                        int folder = processFolder(file.getName(), parent);
                        walkFolder(file, folder);
                    } else {
                        handleAttachment(file, parent);
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        try {
            IOUtil.deleteDirectory(dir);
        } catch (Exception e) {
        }

    }

    private int processFolder(String folderName, int parent) throws SAXException, IOException {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.TITLE, folderName);
        metadata.set(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(++virtualId));
        metadata.set(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(parent));
        // metadata.set(TikaCoreProperties.CREATED, folder.getCreationTime());
        // metadata.set(TikaCoreProperties.MODIFIED, folder.getLastModificationTime());
        // metadata.set(Metadata.COMMENT, folder.getComment());
        metadata.set(ExtraProperties.EMBEDDED_FOLDER, "true");
        if (deleted)
            metadata.set(ExtraProperties.DELETED, "true");

        extractor.parseEmbedded(new ByteArrayInputStream(new byte[0]), handler, metadata, true);

        return virtualId;
    }

    private void handleObject(File file, int parent) throws IOException, SAXException, InterruptedException {

        File attachments = new File(file, "Attachments");

        parent = handleMessage(file, parent);

        if (attachments.exists() && attachments.isDirectory()) {
            walkFolder(attachments, parent);
        }

    }

    private int handleMessage(File file, int parent) throws IOException, SAXException {

        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, OutlookPSTParser.OUTLOOK_MSG_MIME);
        metadata.set(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(++virtualId));
        metadata.set(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(parent));
        metadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
        if (deleted)
            metadata.set(ExtraProperties.DELETED, "true");

        Charset charset = Charset.forName("UTF-8");
        StringBuilder preview = new StringBuilder();

        preview.append("<html>");
        preview.append("<!--PST Email Message Indexer Preview-->");
        preview.append("<head>");
        preview.append("<meta http-equiv=\"content-type\" content=\"text/html; charset=" + charset + "\" />");
        preview.append("</head>");
        preview.append(
                "<body style=\"background-color:white;text-align:left;font-family:arial;color:black;font-size:14px;margin:0px;\">");

        preview.append("<div class=\"ipedtheme\">");
        writeHeader(file, metadata, preview);
        writeRecipients(file, metadata, preview);
        writeOtherProps(file, metadata, preview);

        List<String> attachNames = getAttachNames(file);
        if (!attachNames.isEmpty()) {
            preview.append("<b>" + Messages.getString("LibpffPSTParser.Attachments") + " (" + attachNames.size()
                    + "):</b><br>");
            for (String attach : attachNames) {
                preview.append(SimpleHTMLEncoder.htmlEncode(attach) + "<br>");
            }
        }
        metadata.set(ExtraProperties.MESSAGE_ATTACHMENT_COUNT, attachNames.size());

        preview.append("<hr>");
        preview.append("</div>\n");

        writeBody(file, metadata, preview);
        /* Issue #65 - add internet headers as metadata */
        writeInternetHeaders(file, preview, metadata);

        preview.append("</body>");
        preview.append("</html>");

        ByteArrayInputStream stream = new ByteArrayInputStream(preview.toString().getBytes(charset));
        preview = null;

        if (extractor.shouldParseEmbedded(metadata))
            extractor.parseEmbedded(stream, handler, metadata, true);

        stream.close();

        return virtualId;
    }

    private void writeBody(File file, Metadata metadata, StringBuilder preview) throws IOException {
        String text = "";
        File body = new File(file, "Message.html");
        if (body.exists()) {
            text = Util.decodeUnknownCharsetSimpleThenTika(Files.readAllBytes(body.toPath())).trim();
            if(!text.isEmpty()) {
                preview.append(text);
                metadata.set(ExtraProperties.MESSAGE_BODY, Util.getContentPreview(text, MediaType.TEXT_HTML.toString()));
                return;
            }
        }
        body = new File(file, "Message.txt");
        if (text.isEmpty() && body.exists()) {
            text = Util.decodeUnknownCharsetSimpleThenTika(Files.readAllBytes(body.toPath())).trim();
        }
        body = new File(file, "Message.rtf");
        if (text.isEmpty() && body.exists()) {
            try (InputStream is = Files.newInputStream(body.toPath())) {
                RTFParser parser = new RTFParser();
                BodyContentHandler handler = new BodyContentHandler();
                parser.parse(is, handler, new Metadata(), context);
                text = handler.toString().trim();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        if (!text.isEmpty()) {
            metadata.set(ExtraProperties.MESSAGE_BODY, Util.getContentPreview(text, MediaType.TEXT_PLAIN.toString()));
            preview.append("<pre>");
            preview.append(SimpleHTMLEncoder.htmlEncode(text));
            preview.append("</pre>");
        }
    }

    private void writeOtherProps(File file, Metadata metadata, StringBuilder preview) {
        for (int i = 1; i < types.length; i++) {
            File item = new File(file, types[i] + ".txt");
            if (item.exists()) {
                metadata.set(TikaCoreProperties.TITLE, types[i]);
                if (item.getName().equals("Contact.txt"))
                    metadata.set(StandardParser.INDEXER_CONTENT_TYPE, OutlookPSTParser.OUTLOOK_CONTACT_MIME);

                List<String> lines = readAllLines(item);
                for (String line : lines) {
                    String[] l = line.split(":", 2);
                    if (l.length > 1) {
                        String value = l[1].trim();
                        if (!value.isEmpty()) {
                            preview.append("<b>" + l[0] + ":</b> " + SimpleHTMLEncoder.htmlEncode(value) + "<br>");
                            fillMetadata(metadata, l[0].trim(), value);
                        }
                    }
                }
            }
        }
    }

    private void fillMetadata(Metadata metadata, String key, String val) {
        switch (key) {
            case "Account":
                metadata.add(ExtraProperties.USER_ACCOUNT, val);
                metadata.add(ExtraProperties.USER_ACCOUNT_TYPE, "Outlook");
                break;
            case "Business phone number 1":
            case "Business phone number 2":
            case "Primary phone number":
            case "Company main phone number":
            case "Home phone number":
            case "Mobile phone number":
            case "Other phone number":
                metadata.add(ExtraProperties.USER_PHONE, val);
                break;
            case "Email address 1":
            case "Email address 2":
            case "Email address 3":
                metadata.add(ExtraProperties.USER_EMAIL, val);
                break;
            case "Company name":
                metadata.add(ExtraProperties.USER_ORGANIZATION, val);
                break;
            case "Postal address":
            case "Home address":
            case "Work address":
            case "Other address":
                metadata.add(ExtraProperties.USER_ADDRESS, val);
                break;
            case "Display name":
            case "Given name":
            case "Surname":
                metadata.add(ExtraProperties.USER_NAME, val);
                break;
            case "Birthday":
                try {
                    // TODO not checked, without sample, based on java parser output
                    SimpleDateFormat df = new SimpleDateFormat("EEE MMM dd HH:mm:ss z yyyy");
                    metadata.set(ExtraProperties.USER_BIRTH, df.parse(val));
                } catch (ParseException e) {
                    e.printStackTrace();
                }
                break;
            case "Personal home page":
            case "Business home page":
                metadata.add(ExtraProperties.USER_URLS, val);
                break;
            case "Note":
            case "Comment":
                metadata.add(ExtraProperties.USER_NOTES, val);
                break;
        }
    }

    private void writeRecipients(File file, Metadata metadata, StringBuilder preview) {
        File recipients = new File(file, "Recipients.txt");
        if (recipients.exists()) {
            List<String> lines = readAllLines(recipients);
            List<String> to = new ArrayList<>();
            List<String> cc = new ArrayList<>();
            List<String> bcc = new ArrayList<>();
            String name = "", addr = "";
            for (int i = 0; i < lines.size(); i++) {
                String[] l = lines.get(i).split(":", 2);
                if (l.length > 1 && !l[1].trim().isEmpty()) {
                    if (l[0].trim().equals("Display name"))
                        name = l[1].trim();
                    if (l[0].trim().equals("Email address")) {
                        addr = l[1].trim();
                        MetadataUtil.fillRecipientAddress(metadata, addr);
                    }
                    if (l[0].trim().equals("Recipient type")) {
                        String type = l[1].trim();
                        name = OutlookPSTParser.formatNameAndAddress(name, addr);
                        if (!name.isEmpty()) {
                            if (type.equals("To"))
                                to.add(name);
                            else if (type.equals("CC"))
                                cc.add(name);
                            else if (type.equals("CCO"))
                                bcc.add(name);
                        }
                        name = addr = "";
                    }
                }
            }
            if (to.size() > 0) {
                to.stream().forEach(r -> metadata.add(Message.MESSAGE_TO, r));
                preview.append("<b>TO:</b> "
                        + SimpleHTMLEncoder.htmlEncode(to.stream().collect(Collectors.joining("; "))) + "<br>");
            }
            if (cc.size() > 0) {
                cc.stream().forEach(r -> metadata.add(Message.MESSAGE_CC, r));
                preview.append("<b>CC:</b> "
                        + SimpleHTMLEncoder.htmlEncode(cc.stream().collect(Collectors.joining("; "))) + "<br>");
            }
            if (bcc.size() > 0) {
                bcc.stream().forEach(r -> metadata.add(Message.MESSAGE_BCC, r));
                preview.append("<b>bcc:</b> "
                        + SimpleHTMLEncoder.htmlEncode(bcc.stream().collect(Collectors.joining("; "))) + "<br>");
            }
        }
    }

    private void writeHeader(File file, Metadata metadata, StringBuilder preview) {
        File outlookHeader = new File(file, "OutlookHeaders.txt");
        if (outlookHeader.exists()) {
            List<String> lines = readAllHeaderLines(outlookHeader);
            String from = "", fromAddr = "", subject = Messages.getString("LibpffPSTParser.NoSubject");
            for (String line : lines) {
                String[] l = line.split(":", 2);
                if (l.length > 1) {
                    String value = l[1].trim();
                    if (!value.isEmpty()) {
                        if (l[0].trim().equals("Subject"))
                            subject = value;

                        if (l[0].trim().equals("Client submit time"))
                            try {
                                metadata.set(ExtraProperties.MESSAGE_DATE,
                                        df.parse(value.substring(0, value.length() - 14)));
                            } catch (ParseException e) {
                                e.printStackTrace();
                            }

                        if (l[0].trim().equals("Sender name")) {
                            from = value;
                        } else if (l[0].trim().equals("Sender email address")) {
                            fromAddr = value;
                        } else if (l[0].trim().equals("Sent representing name")) {
                            if (from.isEmpty())
                                from = value;
                        } else if (l[0].trim().equals("Sent representing email address")) {
                            if (fromAddr.isEmpty())
                                fromAddr = value;
                        } else {
                            preview.append("<b>" + l[0] + ":</b> " + SimpleHTMLEncoder.htmlEncode(value) + "<br>");
                            if (MetadataUtil.isToAddRawMailHeader(l[0])) {
                                metadata.add(Message.MESSAGE_RAW_HEADER_PREFIX + l[0], value);
                            }
                        }
                    }
                }
            }
            from = OutlookPSTParser.formatNameAndAddress(from, fromAddr);
            if (!from.isEmpty()) {
                preview.append("<b>From:</b> " + SimpleHTMLEncoder.htmlEncode(from) + "<br>\n");
                metadata.set(Message.MESSAGE_FROM, from);
            }
            metadata.set(ExtraProperties.MESSAGE_SUBJECT, subject);
        }
    }

    private void writeInternetHeaders(File file, StringBuilder preview, Metadata metadata) {
        File internetHeaders = new File(file, "InternetHeaders.txt");
        if (internetHeaders.exists()) {
            preview.append(
                    "<div class=\"ipedtheme\" style=\"background-color:white;text-align:left;font-family:arial;color:black;font-size:12px;margin:0px;\">");
            preview.append("<hr>");
            preview.append("Internet Headers:<br>");
            List<String> lines = readAllHeaderLines(internetHeaders);
            for (String line : lines) {
                if (!line.trim().isEmpty()) {
                    preview.append(SimpleHTMLEncoder.htmlEncode(line.trim()) + "<br>");
                    String[] l = line.split(":", 2);
                    if (l.length > 1) {
                        String value = l[1].trim();
                        if (MetadataUtil.isToAddRawMailHeader(l[0]) && !value.isEmpty()) {
                            /* Issue #65 - add internet headers as metadata */
                            metadata.add(Message.MESSAGE_RAW_HEADER_PREFIX + l[0], value);
                        }
                    }
                }
            }
            preview.append("</div>");
        }
    }

    private void handleAttachment(File file, int parent) throws IOException, SAXException {

        // ignora arquivos/pastas com nomes proibidos no FS gerados pelo pffexport
        if (!file.isFile())
            return;

        try (InputStream is = Files.newInputStream(file.toPath())) {

            String name = getAttachName(file);
            Metadata metadata = new Metadata();
            metadata.set(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(++virtualId));
            metadata.set(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(parent));
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
            metadata.set(ExtraProperties.MESSAGE_IS_ATTACHMENT, Boolean.TRUE.toString());
            if (deleted)
                metadata.set(ExtraProperties.DELETED, "true");

            // metadata.set(TikaCoreProperties.CREATED, file.);
            // metadata.set(TikaCoreProperties.MODIFIED, attach.getLastModificationTime());

            if (extractor.shouldParseEmbedded(metadata))
                extractor.parseEmbedded(is, handler, metadata, true);
        }

        file.delete();

    }

    private List<String> getAttachNames(File file) {
        ArrayList<String> names = new ArrayList<>();
        File attachments = new File(file, "Attachments");
        if (attachments.isDirectory())
            for (File attach : attachments.listFiles())
                names.add(getAttachName(attach));
        return names;
    }

    private String getAttachName(File file) {
        String name = file.getName();
        int i = name.indexOf('_');
        if (i > 0)
            try {
                Integer.parseInt(name.substring(0, i));
                name = name.substring(i + 1);

            } catch (NumberFormatException e) {
            }

        if (name.startsWith("Attachment0") && file.isDirectory())
            for (File f : file.listFiles())
                if (f.getName().startsWith("Message")) {
                    name = Messages.getString("LibpffPSTParser.AttachedMessage");
                    break;
                }

        return name;
    }

    private List<String> readAllLines(File file) {
        try {
            String content = Util.decodeUnknownCharsetSimpleThenTika(Files.readAllBytes(file.toPath()));
            String[] newLines = { "\r\n", "\n", "\r" };
            for (String newLine : newLines) {
                String[] lines = content.split(newLine);
                if (lines.length > 1)
                    return Arrays.asList(lines);
            }
        } catch (IOException e) {
        }
        return Collections.EMPTY_LIST;
    }

    private List<String> readAllHeaderLines(File file) {
        try {
            String content = Util.decodeUnknownCharsetSimpleThenTika(Files.readAllBytes(file.toPath()));
            // unfold multiple line fields according to RFC822
            content = content.replaceAll("\r\n[ \t]", " ");
            String[] lines = content.split("\r\n|\n|\r");
            return Arrays.asList(lines);

        } catch (IOException e) {
        }
        return Collections.EMPTY_LIST;
    }

}
