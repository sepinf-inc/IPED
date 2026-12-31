/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 * 
 * This file is part of Indexador e Processador de Evidências Digitais (IPED).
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
package iped.parsers.mail;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.Vector;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.codec.binary.Hex;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.MAPI;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.microsoft.OutlookExtractor;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.microsoft.rtf.RTFParser;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import com.pff.AutoCharsetDetector;
import com.pff.PSTAttachment;
import com.pff.PSTContact;
import com.pff.PSTException;
import com.pff.PSTFile;
import com.pff.PSTFolder;
import com.pff.PSTMessage;
import com.pff.PSTObject;
import com.pff.PSTRecipient;
import com.pff.PSTTimeZone;

import com.pff.PSTConversationIndex;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.EmbeddedDocuments;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.Messages;
import iped.parsers.util.MetadataUtil;
import iped.parsers.util.Util;
import iped.properties.ExtraProperties;
import iped.utils.DateUtil;
import iped.utils.SimpleHTMLEncoder;

/**
 * Parser para arquivos PST. Extrai emails, anexos, contatos, tarefas, etc. O
 * Outlook fragmenta o email em diversos objetos, então é gerado e extraído um
 * preview HTML do email.
 * 
 * @author Nassif
 *
 */
@TikaComponent(name = "iped-outlook-pst-parser", spi = false)
public class OutlookPSTParser extends AbstractParser {

    private static Logger LOGGER = LoggerFactory.getLogger(OutlookPSTParser.class);
    private static final long serialVersionUID = 5552796814190294332L;
    public static final String OUTLOOK_MSG_MIME = "message/outlook-pst"; //$NON-NLS-1$
    public static final String OUTLOOK_CONTACT_MIME = "application/outlook-contact"; //$NON-NLS-1$

    public static Set<MediaType> SUPPORTED_TYPES = Collections.singleton(MediaType.application("vnd.ms-outlook-pst")); //$NON-NLS-1$

    private ParseContext context;
    private EmbeddedDocumentExtractor extractor;
    private XHTMLContentHandler xhtml;

    private SimpleDateFormat df = new SimpleDateFormat(Messages.getString("OutlookPSTParser.DateFormat")); //$NON-NLS-1$
    private LibpffPSTParser libpffParser = new LibpffPSTParser();
    private boolean recoverDeleted = true;
    private boolean useLibpffParser = true;

    private int numEmails = 0;

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext arg0) {
        return SUPPORTED_TYPES;
    }

    public void setRecoverDeleted(boolean value) {
        this.recoverDeleted = value;
    }

    public void setUseLibpffParser(boolean value) {
        this.useLibpffParser = value;
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        OutlookPSTParser pstParser = new OutlookPSTParser();
        pstParser.setRecoverDeleted(recoverDeleted);
        pstParser.setUseLibpffParser(useLibpffParser);
        pstParser.safeParse(stream, handler, metadata, context);
    }

    private void safeParse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        this.context = context;
        extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);

        String fileName = metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
        ItemInfo itemInfo = context.get(ItemInfo.class);
        if (itemInfo != null)
            fileName = itemInfo.getPath();

        xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();

        File tmpFile = null;
        PSTFile pstFile = null;
        boolean libpffCalled = false;
        try {
            tmpFile = stream.getFile();

            pstFile = new PSTFile(tmpFile);
            pstFile.setAutoCharsetDetector(new TikaAutoCharsetDetector());

            if (useLibpffParser && pstFile.getPSTFileType() == PSTFile.PST_TYPE_2013_UNICODE) {
                throw new TikaException("current java-libpst support for OST 2013 format is broken,"
                        + " see https://github.com/rjohnsondev/java-libpst/issues/60");
            }

            if (extractor.shouldParseEmbedded(metadata, context))
                walkFolder(pstFile.getRootFolder(), "", -1); //$NON-NLS-1$

            metadata.set(TikaCoreProperties.TITLE, pstFile.getMessageStore().getDisplayName());
            metadata.set("NumEmails", numEmails + "");

            if (recoverDeleted) {
                libpffParser.setExtractOnlyDeleted(true);
                libpffCalled = true;
                libpffParser.parse(stream, handler, metadata, context);
            }

        } catch (InterruptedException e) {
            LOGGER.error("Extraction of emails was interrupted on " + fileName + " " + e.toString()); //$NON-NLS-1$ //$NON-NLS-2$
            throw new TikaException(this.getClass().getSimpleName() + " interrupted", e); //$NON-NLS-1$

        } catch (Exception e) {
            if (e instanceof IOException && tmpFile == null) {
                LOGGER.error("Tempfile creation and processing failed on " + fileName + " " + e.toString()); //$NON-NLS-1$ //$NON-NLS-2$
                throw (IOException) e;
            } else if (e instanceof TikaException && e.getCause() instanceof InterruptedException)
                throw (TikaException) e;
            else {
                boolean throwException = false;
                if (useLibpffParser && !libpffCalled) {
                    LOGGER.warn("java-libpst failed, using libpff on " + fileName, e); //$NON-NLS-1$
                    libpffParser.setExtractOnlyDeleted(false);
                    if (!recoverDeleted)
                        libpffParser.setExtractOnlyActive(true);
                    libpffParser.parse(stream, handler, metadata, context);
                } else {
                    LOGGER.error("PST/OST parsing failed on {}", fileName); //$NON-NLS-1$
                    throwException = true;
                }

                if (e.toString().contains("Only unencrypted and compressable PST files are supported at this time")) //$NON-NLS-1$
                    throw new EncryptedDocumentException(e);

                if (throwException) {
                    if (e instanceof TikaException) {
                        throw (TikaException) e;
                    } else {
                        throw new TikaException("PST/OST parsing failed", e);
                    }
                }
            }

        } finally {
            if (pstFile != null && pstFile.getFileHandle() != null)
                pstFile.getFileHandle().close();
        }

        xhtml.endDocument();

    }

    public static class TikaAutoCharsetDetector implements AutoCharsetDetector {

        @Override
        public String decodeString(byte[] data) {
            return Util.decodeUnknownCharsetSimpleThenTika(data);
        }

    }

    public void walkFolder(PSTFolder folder, String path, long parent) throws InterruptedException {

        try {
            String folderName = folder.getDisplayName();
            if (folderName != null && !folderName.isEmpty()) {
                path += ">>" + folderName; //$NON-NLS-1$
                parent = processFolder(folder, parent);
            }

            // process the emails for this folder
            if (folder.getContentCount() > 0) {
                PSTObject child;
                do {
                    child = folder.getNextChild();

                    if (child != null)
                        if (child.getClass().equals(PSTMessage.class)) {
                            PSTMessage email = (PSTMessage) child;
                            processEmailAndAttachs(email, path, parent + "");

                        } else
                            processPSTObject(child, path, parent);

                    if (Thread.currentThread().isInterrupted()) {
                        // System.out.println("PSTParser interrompido. " +
                        // Thread.currentThread().getName());
                        throw new InterruptedException("PSTParser interrupted."); //$NON-NLS-1$

                    }

                } while (child != null);
            }

        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.warn("Exception walking email folder {}\t{}", path, e.toString()); //$NON-NLS-1$
            // e.printStackTrace();
        }

        // recurse into subfolders
        try {
            if (folder.hasSubfolders()) {
                Vector<PSTFolder> childFolders = folder.getSubFolders();
                for (PSTFolder childFolder : childFolders) {
                    walkFolder(childFolder, path, parent);
                }
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.warn("Exception recursing into subfolders of {}\t{}", path, e.toString()); //$NON-NLS-1$
            // e.printStackTrace();
        }

    }

    private long processFolder(PSTFolder folder, long parent) throws SAXException, IOException {
        Metadata entrydata = new Metadata();
        entrydata.set(TikaCoreProperties.TITLE, folder.getDisplayName());
        entrydata.set(TikaCoreProperties.CREATED, folder.getCreationTime());
        entrydata.set(TikaCoreProperties.MODIFIED, folder.getLastModificationTime());
        entrydata.set("comment", folder.getComment());
        entrydata.set(ExtraProperties.EMBEDDED_FOLDER, "true"); //$NON-NLS-1$
        entrydata.set(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(folder.getDescriptorNodeId()));
        entrydata.set(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(parent));
        EmbeddedDocuments.parseEmbedded(extractor, new ByteArrayInputStream(new byte[0]), xhtml, entrydata, context, true);
        return folder.getDescriptorNodeId();
    }

    private void processEmailAndAttachs(PSTMessage email, String path, String parent) {

        parent = processEmail(email, path, parent);
        if (email.hasAttachments()) {
            processAttachs(email, path + ">>" + email.getSubject(), parent); //$NON-NLS-1$
        }
    }

    private void fillMetadata(Metadata metadata, String prop, String... values) {
        HashSet<String> set = new HashSet<>();
        for (String val : values) {
            if (val != null && !val.isEmpty()) {
                set.add(val);
            }
        }
        for (String val : set) {
            metadata.add(prop, val);
        }
    }

    private void processPSTObject(PSTObject obj, String path, long parent) {

        try {
            Metadata metadata = new Metadata();
            String objName = obj.getClass().getSimpleName();
            if (obj.getClass().equals(PSTContact.class)) {
                PSTContact contact = (PSTContact) obj;
                String suffix = contact.getGivenName();
                if (suffix == null || suffix.isEmpty())
                    suffix = contact.getSMTPAddress();
                if (suffix != null && !suffix.isEmpty())
                    objName += "-" + suffix; //$NON-NLS-1$
                metadata.set(StandardParser.INDEXER_CONTENT_TYPE, OUTLOOK_CONTACT_MIME); // $NON-NLS-1$
                metadata.set(ExtraProperties.USER_ACCOUNT_TYPE, "Outlook"); //$NON-NLS-1$
                fillMetadata(metadata, ExtraProperties.USER_ACCOUNT, contact.getAccount());
                fillMetadata(metadata, ExtraProperties.USER_NAME, contact.getDisplayName(), contact.getGivenName(),
                        contact.getMiddleName(), contact.getSurname(), contact.getNickname());
                fillMetadata(metadata, ExtraProperties.USER_EMAIL, contact.getEmailAddress(),
                        contact.getEmail1EmailAddress(), contact.getEmail2EmailAddress(),
                        contact.getEmail3EmailAddress());
                fillMetadata(metadata, ExtraProperties.USER_PHONE, contact.getPrimaryTelephoneNumber(),
                        contact.getCompanyMainPhoneNumber(), contact.getRadioTelephoneNumber(),
                        contact.getCarTelephoneNumber(), contact.getBusinessTelephoneNumber(),
                        contact.getBusiness2TelephoneNumber(), contact.getMobileTelephoneNumber(),
                        contact.getHomeTelephoneNumber(), contact.getOtherTelephoneNumber());
                fillMetadata(metadata, ExtraProperties.USER_ADDRESS, contact.getHomeAddress(), contact.getWorkAddress(),
                        contact.getPostalAddress(), contact.getOtherAddress());
                metadata.set(ExtraProperties.USER_BIRTH, contact.getBirthday());
                fillMetadata(metadata, ExtraProperties.USER_ORGANIZATION, contact.getCompanyName());
                fillMetadata(metadata, ExtraProperties.USER_URLS, contact.getPersonalHomePage(),
                        contact.getBusinessHomePage());
                fillMetadata(metadata, ExtraProperties.USER_NOTES, contact.getNote(), contact.getComment());
            } else
                metadata.set(StandardParser.INDEXER_CONTENT_TYPE, OUTLOOK_MSG_MIME);

            metadata.set(TikaCoreProperties.TITLE, objName);
            Charset charset = Charset.forName("UTF-8"); //$NON-NLS-1$

            metadata.set(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(obj.getDescriptorNodeId()));
            metadata.set(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(parent));
            metadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

            StringBuilder preview = new StringBuilder();
            preview.append("<html>"); //$NON-NLS-1$
            preview.append("<head>"); //$NON-NLS-1$
            preview.append("<meta http-equiv=\"content-type\" content=\"text/html; charset=" + charset + "\" />"); //$NON-NLS-1$ //$NON-NLS-2$
            preview.append("</head>"); //$NON-NLS-1$

            Set<Method> methodList = new TreeSet<Method>(new MethodComarator());
            Method subject = null, body = null, bodyHtml = null;
            if (obj instanceof PSTMessage) {
                subject = PSTMessage.class.getMethod("getSubject"); //$NON-NLS-1$
                body = PSTMessage.class.getMethod("getBody"); //$NON-NLS-1$
                bodyHtml = PSTMessage.class.getMethod("getBodyHTML"); //$NON-NLS-1$
                Method[] methods = PSTMessage.class.getDeclaredMethods();
                methodList.addAll(Arrays.asList(methods));
                methodList.removeAll(Arrays.asList(subject, body, bodyHtml));
            }
            Method[] methods = obj.getClass().getDeclaredMethods();
            methodList.addAll(Arrays.asList(methods));

            if (subject != null)
                appendValue(obj, subject, preview);
            if (body != null)
                appendValue(obj, body, preview);
            for (Method method : methodList)
                appendValue(obj, method, preview);
            if (bodyHtml != null)
                appendValue(obj, bodyHtml, preview);

            preview.append("</html>"); //$NON-NLS-1$
            ByteArrayInputStream stream = new ByteArrayInputStream(preview.toString().getBytes(charset));

            if (extractor.shouldParseEmbedded(metadata, context))
                EmbeddedDocuments.parseEmbedded(extractor, stream, xhtml, metadata, context, true);

        } catch (Exception e) {
            LOGGER.warn("Exception extracting object {}>>{}", path, obj.getDisplayName()); //$NON-NLS-1$
            // e.printStackTrace();
        }

    }

    private void appendValue(PSTObject obj, Method method, StringBuilder preview)
            throws IllegalAccessException, IllegalArgumentException, InvocationTargetException {
        if (method.getParameterTypes().length == 0) {
            String name = method.getName();
            if (name.startsWith("get") && !name.equals("getRTFBody")) { //$NON-NLS-1$ //$NON-NLS-2$
                name = name.substring(3);
                String value = formatValue(method.invoke(obj));
                if (value != null && !value.trim().isEmpty())
                    preview.append(name + ": " + value + "<br>"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    private static String formatValue(Object value) {
        if (value == null)
            return null;
        if (value instanceof byte[])
            return Hex.encodeHexString((byte[]) value);
        if (value instanceof Object[])
            return Arrays.stream((Object[]) value).map(OutlookPSTParser::formatValue).collect(Collectors.joining(", ", "[", "]"));
        if (value instanceof PSTTimeZone)
            return ((PSTTimeZone) value).getName();
        // Date.toString() depends on the time zone and on the Java version of the machine
        if (value instanceof Date)
            return DateUtil.dateToString((Date) value);
        if (value instanceof PSTConversationIndex) {
            // same as its toString(), which formats the date with Date.toString()
            PSTConversationIndex index = (PSTConversationIndex) value;
            Date deliveryTime = index.getDeliveryTime();
            return index.getGuid() + "@" + (deliveryTime != null ? DateUtil.dateToString(deliveryTime) : null) + " "
                    + index.getResponseLevels().size() + " ResponseLevels";
        }
        return value.toString();
    }

    private class MethodComarator implements Comparator<Method> {
        @Override
        public int compare(Method o1, Method o2) {
            return o1.getName().compareTo(o2.getName());
        }
    }

    private static Pattern ignoreChars = Pattern.compile("[<>'\";]");//$NON-NLS-1$

    public static String formatNameAndAddress(String name, String address) {
        if (address == null)
            address = ""; //$NON-NLS-1$
        address = ignoreChars.matcher(address).replaceAll(" ").trim(); //$NON-NLS-1$
        if (name == null)
            return address;
        name = ignoreChars.matcher(name).replaceAll(" ").trim();//$NON-NLS-1$
        if (name.isEmpty())
            return address;
        if (address.isEmpty())
            return name;
        if (!name.contains(address)) {
            name += " <" + address + ">"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return name;
    }

    private String processEmail(PSTMessage email, String path, String parent) {
        String virtualId = "email-" + numEmails++; //$NON-NLS-1$
        Metadata metadata = new Metadata();
        try {
            String subject = email.getSubject();
            if (subject == null || subject.trim().isEmpty())
                subject = Messages.getString("OutlookPSTParser.NoSubject"); //$NON-NLS-1$
            metadata.set(ExtraProperties.MESSAGE_SUBJECT, subject);
            metadata.set(StandardParser.INDEXER_CONTENT_TYPE, OUTLOOK_MSG_MIME);
            metadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
            metadata.set(ExtraProperties.ITEM_VIRTUAL_ID, virtualId);
            metadata.set(ExtraProperties.PARENT_VIRTUAL_ID, parent);

            Charset charset = Charset.forName("UTF-8"); //$NON-NLS-1$
            StringBuilder preview = new StringBuilder();
            preview.append("<html>"); //$NON-NLS-1$
            preview.append("<!--PST Email Message Indexer Preview-->"); //$NON-NLS-1$
            preview.append("<head>"); //$NON-NLS-1$
            preview.append("<meta http-equiv=\"content-type\" content=\"text/html; charset=" + charset + "\" />"); //$NON-NLS-1$ //$NON-NLS-2$
            preview.append("</head>"); //$NON-NLS-1$
            preview.append(
                    "<body style=\"background-color:white;text-align:left;font-family:arial;color:black;font-size:14px;margin:0px;\">"); //$NON-NLS-1$

            preview.append("<div class=\"ipedtheme\">"); //$NON-NLS-1$
            preview.append("<b>" + Messages.getString("OutlookPSTParser.Subject") + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + SimpleHTMLEncoder.htmlEncode(subject) + "</b><br>"); //$NON-NLS-1$

            String from = formatNameAndAddress(email.getSenderName(), email.getSenderEmailAddress());
            if (!from.isEmpty()) {
                metadata.set(Message.MESSAGE_FROM, from);
                preview.append("<b>" + Messages.getString("OutlookPSTParser.From") + ":</b> " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + SimpleHTMLEncoder.htmlEncode(from) + "<br>"); //$NON-NLS-1$
            }

            Object[][] recipTypes = { { PSTRecipient.MAPI_TO, Messages.getString("OutlookPSTParser.To") }, //$NON-NLS-1$
                    { PSTRecipient.MAPI_CC, "CC:" }, { PSTRecipient.MAPI_BCC, "BCC:" } }; //$NON-NLS-1$ //$NON-NLS-2$
            String[] metaRecips = { Message.MESSAGE_TO.getName(), Message.MESSAGE_CC.getName(), Message.MESSAGE_BCC.getName() };

            for (int k = 0; k < recipTypes.length; k++) {
                List<String> recipients = new ArrayList<>();
                for (int i = 0; i < email.getNumberOfRecipients(); i++) {
                    PSTRecipient recip = email.getRecipient(i);
                    if (recipTypes[k][0].equals(recip.getRecipientType())) {
                        String recipName = formatNameAndAddress(recip.getDisplayName(), recip.getEmailAddress());
                        if (!recipName.isEmpty()) {
                            recipients.add(recipName); // $NON-NLS-1$
                        }
                        MetadataUtil.fillRecipientAddress(metadata, recip.getEmailAddress());
                    }
                }
                if (recipients.size() > 0) {
                    String key = metaRecips[k];
                    recipients.stream().forEach(r -> metadata.add(key, r));
                    preview.append("<b>" + recipTypes[k][1] + "</b> " //$NON-NLS-1$ //$NON-NLS-2$
                            + SimpleHTMLEncoder.htmlEncode(recipients.stream().collect(Collectors.joining("; "))) //$NON-NLS-1$
                            + "<br>"); //$NON-NLS-1$
                }
            }

            Date sent = email.getClientSubmitTime();
            Date delivered = email.getMessageDeliveryTime();
            if (sent != null) {
                metadata.set(ExtraProperties.MESSAGE_DATE, sent);
                preview.append("<b>" + Messages.getString("OutlookPSTParser.Sent") + ":</b> " + df.format(sent) + "<br>");
            } else if (delivered != null) {
                // a message without the time it was sent, like some of the received ones
                metadata.set(ExtraProperties.MESSAGE_DATE, delivered);
                preview.append("<b>" + Messages.getString("OutlookPSTParser.Delivered") + ":</b> " + df.format(delivered)
                        + "<br>");
            }
            metadata.set(MAPI.CLIENT_SUBMIT_TIME, sent);
            metadata.set(MAPI.MESSAGE_DELIVERY_TIME, delivered);
            setIfNotEmpty(metadata, MAPI.INTERNET_MESSAGE_ID, email.getInternetMessageId());
            String messageClass = email.getMessageClass();
            if (messageClass != null && !messageClass.trim().isEmpty()) {
                // the same two properties of a .msg file
                metadata.set(MAPI.MESSAGE_CLASS_RAW, messageClass.trim());
                metadata.set(MAPI.MESSAGE_CLASS, OutlookExtractor.getNormalizedMessageClass(messageClass));
            }
            setIfNotEmpty(metadata, MAPI.FROM_REPRESENTING_NAME, email.getSentRepresentingName());
            setIfNotEmpty(metadata, MAPI.FROM_REPRESENTING_EMAIL, email.getSentRepresentingEmailAddress());
            if (email.isFlagged()) {
                metadata.set(MAPI.IS_FLAGGED, true);
            }

            List<String> attachNames = getAttachNames(email);
            if (!attachNames.isEmpty()) {
                preview.append("<b>" + Messages.getString("OutlookPSTParser.Attachments") + " (" + attachNames.size() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + "):</b><br>"); //$NON-NLS-1$
                for (String attach : attachNames) {
                    preview.append(SimpleHTMLEncoder.htmlEncode(attach) + "<br>"); //$NON-NLS-1$
                }
            }
            metadata.set(ExtraProperties.MESSAGE_ATTACHMENT_COUNT, email.getNumberOfAttachments());

            preview.append("<hr>"); //$NON-NLS-1$
            preview.append("</div>\n"); //$NON-NLS-1$

            String bodyHtml = email.getBodyHTML();
            if (bodyHtml != null && !bodyHtml.trim().isEmpty()) {
                preview.append(bodyHtml);
                metadata.set(ExtraProperties.MESSAGE_BODY,
                        Util.getContentPreview(bodyHtml, MediaType.TEXT_HTML.toString()));
            } else {
                String text = email.getBody();
                if (text == null || text.trim().isEmpty()) {
                    text = email.getRTFBody();
                    if (text != null) {
                        try {
                            RTFParser parser = new RTFParser();
                            BodyContentHandler handler = new BodyContentHandler();
                            parser.parse(TikaInputStream.get(text.getBytes("UTF-8")), handler, new Metadata(),
                                    context);
                            text = handler.toString();

                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                    }
                }
                if (text != null && !text.trim().isEmpty()) {
                    metadata.set(ExtraProperties.MESSAGE_BODY,
                            Util.getContentPreview(text, MediaType.TEXT_PLAIN.toString()));
                    text = SimpleHTMLEncoder.htmlEncode(text);
                    preview.append("<pre>"); //$NON-NLS-1$
                    preview.append(text);
                    preview.append("</pre>"); //$NON-NLS-1$
                }
            }

            writeInternetHeaders(email.getTransportMessageHeaders(), preview);

            preview.append("</body>"); //$NON-NLS-1$
            preview.append("</html>"); //$NON-NLS-1$

            ByteArrayInputStream stream = new ByteArrayInputStream(preview.toString().getBytes(charset));
            preview = null;

            // Issue #65 - Store all email headers as metadata. Before the item is sent
            // to the extractor, which copies its metadata.
            String importanceMeta = Message.MESSAGE_PREFIX + "Importance";
            switch (email.getImportance()) {
                case PSTMessage.IMPORTANCE_HIGH:
                    metadata.add(importanceMeta, Messages.getString("OutlookPSTParser.ImportanceHigh"));
                    break;
                case PSTMessage.IMPORTANCE_LOW:
                    metadata.add(importanceMeta, Messages.getString("OutlookPSTParser.ImportanceLow"));
                    break;
                default:
                    metadata.add(importanceMeta, Messages.getString("OutlookPSTParser.ImportanceNormal"));
                    break;
            }
            populateMetadataWithEmailHeaders(email, metadata);

            if (extractor.shouldParseEmbedded(metadata, context))
                EmbeddedDocuments.parseEmbedded(extractor, stream, xhtml, metadata, context, true);

            stream.close();

        } catch (Exception e) {
            LOGGER.warn("Exception extracting email: {}>>{}\t{}", path, email.getSubject(), e.toString()); //$NON-NLS-1$
            // e.printStackTrace();
        }

        return virtualId;
    }

    private static void setIfNotEmpty(Metadata metadata, Property property, String value) {
        if (value != null && !value.trim().isEmpty()) {
            metadata.set(property, value.trim());
        }
    }

    private void writeInternetHeaders(String headers, StringBuilder preview) {
        if (!headers.isEmpty()) {
            preview.append(
                    "<div class=\"ipedtheme\" style=\"background-color:white;text-align:left;font-family:arial;color:black;font-size:12px;margin:0px;\">"); //$NON-NLS-1$
            preview.append("<hr>"); //$NON-NLS-1$
            preview.append("Internet Headers:<br>"); //$NON-NLS-1$
            String[] lines = headers.split("\n"); //$NON-NLS-1$
            for (String line : lines) {
                if (!line.trim().isEmpty())
                    preview.append(SimpleHTMLEncoder.htmlEncode(line.trim()) + "<br>"); //$NON-NLS-1$
            }
            preview.append("</div>"); //$NON-NLS-1$
        }
    }
    
    /* Issue #65 */
    private void populateMetadataWithEmailHeaders (PSTMessage email, Metadata metadata) {
        String headers = email.getTransportMessageHeaders();
        if (!headers.isEmpty()) {
            // unfold multiple line fields according to RFC822
            headers = headers.replaceAll("\r\n[ \t]", " ");
            String[] fields = headers.split("\r\n");
            for (String field : fields) {
                String[] h = field.split(":", 2);
                if (h.length > 1) {
                    String name = h[0];
                    String value = h[1].trim();
                    // ignore basic and non registered raw headers
                    if (!value.isEmpty() && MetadataUtil.isToAddRawMailHeader(name)) {
                        metadata.add(Message.MESSAGE_RAW_HEADER_PREFIX + name, value);
                    }
                } else {
                    LOGGER.warn("Unexpected header syntax: {}", field);
                }
            }
        }
    }

    private List<String> getAttachNames(PSTMessage email) {
        ArrayList<String> attachs = new ArrayList<>();
        for (int i = 0; i < email.getNumberOfAttachments(); i++) {
            try {
                PSTAttachment attach = email.getAttachment(i);
                String filename = attach.getLongFilename();
                if (filename.isEmpty())
                    filename = attach.getFilename();
                PSTMessage attachedEmail = attach.getEmbeddedPSTMessage();
                if (attachedEmail != null)
                    filename = attachedEmail.getSubject();
                if (filename.isEmpty())
                    filename = Messages.getString("OutlookPSTParser.Attachment") + i; //$NON-NLS-1$
                attachs.add(filename);

            } catch (PSTException | IOException e) {
            }
        }
        return attachs;
    }

    private void processAttachs(PSTMessage email, String path, String parent) {
        int numberOfAttachments = email.getNumberOfAttachments();
        for (int x = 0; x < numberOfAttachments; x++) {
            String filename = ""; //$NON-NLS-1$
            InputStream attachStream = null;
            try {
                PSTAttachment attach = email.getAttachment(x);

                PSTMessage attachedEmail = attach.getEmbeddedPSTMessage();
                if (attachedEmail != null) {
                    processEmailAndAttachs(attachedEmail, path, parent);

                } else {
                    attachStream = attach.getFileInputStream();

                    filename = attach.getLongFilename();
                    if (filename.isEmpty())
                        filename = attach.getFilename();

                    Metadata metadata = new Metadata();
                    metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, filename);
                    metadata.set(TikaCoreProperties.CREATED, attach.getCreationTime());
                    // metadata.set(TikaCoreProperties.MODIFIED,
                    // attach.getLastModificationTime());
                    // metadata.set(ExtraProperties.EMBEDDED_PATH, path);
                    metadata.set(HttpHeaders.CONTENT_TYPE, attach.getMimeTag());
                    metadata.set(ExtraProperties.MESSAGE_IS_ATTACHMENT, Boolean.TRUE.toString());

                    metadata.set(ExtraProperties.ITEM_VIRTUAL_ID, parent + "_attach" + x);
                    metadata.set(ExtraProperties.PARENT_VIRTUAL_ID, parent);

                    if (extractor.shouldParseEmbedded(metadata, context))
                        EmbeddedDocuments.parseEmbedded(extractor, attachStream, xhtml, metadata, context, true);
                }

            } catch (Exception e) {
                LOGGER.warn("Exception extracting attachment {}:{}>>{}\t{}", x, path, filename, e.toString()); //$NON-NLS-1$
                // e.printStackTrace();

            } finally {
                if (attachStream != null)
                    try {
                        attachStream.close();
                    } catch (IOException e) {
                    }
            }

        }
    }

    private PSTObject getObject(PSTFile pstFile, int objectId) throws IOException, PSTException {
        return PSTObject.detectAndLoadPSTObject(pstFile, objectId);
    }

}
