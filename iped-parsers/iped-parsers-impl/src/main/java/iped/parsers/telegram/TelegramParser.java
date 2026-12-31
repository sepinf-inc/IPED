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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathFactory;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import dpf.ap.gpinf.interfacetelegram.DecoderTelegramInterface;
import iped.data.IItemReader;
import iped.parsers.sqlite.SQLite3DBParser;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.ConversationConstants;
import iped.parsers.util.EmbeddedDocuments;
import iped.parsers.util.HashUtils;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.PhoneParsingConfig;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;
import iped.utils.EmptyInputStream;

@TikaComponent(name = "iped-telegram-parser", spi = false)
public class TelegramParser extends SQLite3DBParser {

    /**
     * 
     */
    private static final long serialVersionUID = -2981296547291818873L;

    static {
        DecodedFields.init();
    }

    public static final String TELEGRAM = "Telegram";
    public static final MediaType TELEGRAM_ACCOUNT = MediaType.parse("application/x-telegram-account");
    public static final MediaType TELEGRAM_USER_CONF = MediaType.parse("application/x-telegram-user-conf");
    public static final MediaType TELEGRAM_DB = MediaType.parse("application/x-telegram-db");
    public static final MediaType TELEGRAM_DB_IOS = MediaType.parse("application/x-telegram-db-ios");
    public static final MediaType TELEGRAM_CHAT = MediaType.parse("application/x-telegram-chat");
    public static final MediaType TELEGRAM_CONTACT = MediaType.parse("contact/x-telegram-contact");
    public static final MediaType TELEGRAM_MESSAGE = MediaType.parse("message/x-telegram-message");
    public static final MediaType TELEGRAM_ATTACHMENT = MediaType.parse("message/x-telegram-attachment");
    public static final MediaType TELEGRAM_CALL = MediaType.parse("call/x-telegram-call");

    private static Set<MediaType> SUPPORTED_TYPES = MediaType.set(TELEGRAM_DB, TELEGRAM_USER_CONF, TELEGRAM_DB_IOS);

    // TODO improve this: prefix to show 'attachment' before body text (values
    // are sorted)
    private static final String ATTACHMENT_PREFIX = "! ";

    // TODO externalize to locale properties
    private static final String ATTACHMENT_MESSAGE = ATTACHMENT_PREFIX + "Attachment: ";

    private static boolean enabledForUfdr = false;

    private boolean extractMessages = true;
    private int minChatSplitSize = 6000000;

    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    public static boolean isEnabledForUfdr() {
        return enabledForUfdr;
    }

    public void setEnabledForUfdr(boolean enable) {
        enabledForUfdr = enable;
    }

    public void setExtractMessages(boolean extractMessages) {
        this.extractMessages = extractMessages;
    }

    public void setMinChatSplitSize(int minChatSplitSize) {
        this.minChatSplitSize = minChatSplitSize;
    }

    private void storeLinkedHashes(List<MessageMultiMedia> messages, Metadata metadata) {
        for (MessageMultiMedia mmm : messages) {
            Message m = mmm.getMessage();
            if (m != null && HashUtils.isValidHash(m.getMediaHash())) {
                metadata.add(ExtraProperties.LINKED_ITEMS, BasicProps.HASH + ":" + m.getMediaHash());
                if (m.isFromMe()) {
                    metadata.add(ExtraProperties.SHARED_HASHES, m.getMediaHash());
                }
            }
        }
    }

    public void parseTelegramDBAndroid(InputStream stream, ContentHandler handler, Metadata metadata,
            ParseContext context) throws IOException, SAXException, TikaException {
        try (Connection conn = getConnection(stream, metadata, context)) {
            IItemSearcher searcher = context.get(IItemSearcher.class);
            DecoderTelegramInterface d = (DecoderTelegramInterface) Class.forName(Extractor.DECODER_CLASS)
                    .getDeclaredConstructor().newInstance();
            Extractor e = new Extractor(conn, d);
            e.setSearcher(searcher);
            e.setLoadMessageFields(extractMessages);
            e.extractContacts();
            ReportGenerator r = new ReportGenerator(searcher);
            EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);

            if (e.getContacts() != null) {
                for (Contact c : e.getContacts().values()) {
                    byte[] bytes = r.genarateContactHtml(c);
                    Metadata cMetadata = new Metadata();
                    cMetadata.set(StandardParser.INDEXER_CONTENT_TYPE, TELEGRAM_CONTACT.toString());
                    cMetadata.set(TikaCoreProperties.TITLE, c.getTitle());
                    cMetadata.set(ExtraProperties.USER_NAME, c.getName());
                    cMetadata.set(ExtraProperties.USER_PHONE, c.getPhone());
                    cMetadata.set(ExtraProperties.USER_ACCOUNT, c.getId() + "");
                    cMetadata.set(ExtraProperties.USER_ACCOUNT_TYPE, TELEGRAM);
                    cMetadata.set(ExtraProperties.USER_NOTES, c.getUsername());
                    cMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
                    DecodedFields.addTo(cMetadata, c.getDecodedFields());
                    if (c.getAvatar() != null) {
                        cMetadata.set(ExtraProperties.THUMBNAIL_BASE64, Base64.getEncoder().encodeToString(c.getAvatar()));
                    }
                    ByteArrayInputStream contactStream = new ByteArrayInputStream(bytes);
                    EmbeddedDocuments.parseEmbedded(extractor, contactStream, handler, cMetadata, context, false);
                }
            }

            String dbPath = ((ItemInfo) context.get(ItemInfo.class)).getPath();
            Contact account = searchAndroidAccount(searcher, dbPath);

            e.extractChatList();
            Chat c;
            while ((c = e.extractMessages()) != null) {
                if (e.getUserAccount() != null) {
                    account = e.getUserAccount();
                }
                generateChat(c, account, e, searcher, handler, extractor, context);
            }
            // gerar os chats sem mensagens
            for (Chat ch : e.getChatList()) {
                if (ch.getMessages().isEmpty()) {
                    generateChat(ch, account, e, searcher, handler, extractor, context);
                }

            }

        } catch (Exception e1) {
            e1.printStackTrace();
            throw new TikaException("Error parsing telegram database", e1);
        }

    }

    private void generateChat(Chat c, Contact account, Extractor e, IItemSearcher searcher, ContentHandler handler,
            EmbeddedDocumentExtractor extractor, ParseContext context) throws SAXException, IOException {
        int frag = 0;
        int firstMsg = 0;
        byte[] bytes;
        int messagesCount = (int) c.getMessages().stream().filter(m -> m.getType() == null).count();
        ReportGenerator r = new ReportGenerator(searcher);
        r.setMinChatSplitSize(this.minChatSplitSize);
        while ((bytes = r.generateNextChatHtml(c)) != null) {
            int nextMsg = r.getNextMsgNum();

            String chatName = getChatNamePrefix(c);
            if (frag > 0 || nextMsg < c.getMessages().size())
                chatName += "_" + frag++; //$NON-NLS-1$

            Metadata chatMetadata = new Metadata();
            chatMetadata.set(TikaCoreProperties.TITLE, chatName);
            chatMetadata.set(StandardParser.INDEXER_CONTENT_TYPE, TELEGRAM_CHAT.toString());
            chatMetadata.set(ExtraProperties.ITEM_VIRTUAL_ID, Long.toString(c.getId()));
            chatMetadata.set(ExtraProperties.DELETED, Boolean.toString(c.isDeleted()));
            chatMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

            // the account may be unresolved (null on iOS, or id 0 when unknown)
            Contact ownerAccount = null;
            if (account != null && account.getId() != 0) {
                ownerAccount = e.getContacts() != null ? e.getContacts().get(account.getId()) : null;
                if (ownerAccount == null) {
                    ownerAccount = account;
                }
            }

            if (c.isGroupOrChannel()) {
                ChatGroup cg = (ChatGroup) c;
                DecodedFields.addTo(chatMetadata, c.getC().getDecodedFields());
                // admins are also participants, and may also be in the members set
                Set<Long> participants = new LinkedHashSet<>(cg.getAdmins());
                participants.addAll(cg.getMembers());
                Set<Long> admins = new LinkedHashSet<>(cg.getAdmins());
                if (cg.isOwnerAdmin() && ownerAccount != null) {
                    // owner is creator/admin according to the group data
                    admins.add(ownerAccount.getId());
                    participants.add(ownerAccount.getId());
                }
                if (cg.isOwnerMember() && ownerAccount != null) {
                    participants.add(ownerAccount.getId());
                }
                if (cg.isOwnerAdmin() || (ownerAccount != null && admins.contains(ownerAccount.getId()))) {
                    chatMetadata.set(ExtraProperties.CONVERSATION_IS_OWNER_ADMIN, true);
                }
                for (long id : admins) {
                    if (ownerAccount != null && id == ownerAccount.getId()) {
                        addPartyFields(chatMetadata, ExtraProperties.CONVERSATION_ADMINS, ownerAccount);
                    } else {
                        addPartyFields(chatMetadata, e, ExtraProperties.CONVERSATION_ADMINS, id);
                    }
                }
                for (long id : participants) {
                    addPartyFields(chatMetadata, e, ExtraProperties.CONVERSATION_PARTICIPANTS, id);
                }
                // total informed by the app, may be greater than the known participants
                if (cg.getParticipantsCount() > 0) {
                    chatMetadata.set(ExtraProperties.CONVERSATION_PARTICIPANTS_COUNT, cg.getParticipantsCount());
                }
            } else {
                addPartyFields(chatMetadata, e, ExtraProperties.CONVERSATION_PARTICIPANTS, c.getId());
                addPartyFields(chatMetadata, ExtraProperties.CONVERSATION_PARTICIPANTS, ownerAccount);
            }

            if (c.isChannel()) {
                chatMetadata.set(ExtraProperties.CONVERSATION_TYPE, ConversationConstants.TYPE_BROADCAST);
            } else if (c.isGroup()) {
                chatMetadata.set(ExtraProperties.CONVERSATION_TYPE, ConversationConstants.TYPE_GROUP);
            } else {
                chatMetadata.set(ExtraProperties.CONVERSATION_TYPE, ConversationConstants.TYPE_ONEONONE);
            }

            // Communication:Account
            addPartyFields(chatMetadata, ExtraProperties.CONVERSATION_ACCOUNT, ownerAccount);

            // Communication:{ID, Name, , MessagesCount} 
            chatMetadata.set(ExtraProperties.CONVERSATION_ID, Long.toString(c.isGroupOrChannel() ? -c.getShownId() : c.getShownId()));
            chatMetadata.set(ExtraProperties.CONVERSATION_NAME, getChatName(c));
            chatMetadata.set(ExtraProperties.CONVERSATION_MESSAGES_COUNT, messagesCount);

            List<MessageMultiMedia> msgSubset = c.getMessages().subList(firstMsg, nextMsg);

            if (extractMessages && !msgSubset.isEmpty()) {
                chatMetadata.set(BasicProps.HASCHILD, Boolean.TRUE.toString());
            }
            storeLinkedHashes(msgSubset, chatMetadata);

            ByteArrayInputStream chatStream = new ByteArrayInputStream(bytes);
            EmbeddedDocuments.parseEmbedded(extractor, chatStream, handler, chatMetadata, context, false);

            if (extractMessages) {
                extractMessages(chatName, msgSubset, account, e, c.getId(), handler, extractor, context);
            }

            firstMsg = nextMsg;
        }
    }

    private void addPartyFields(Metadata meta, Extractor e, String field, long contactId) {
        Contact contact = e.getContact(contactId);
        addPartyFields(meta, field, contact);
    }

    private void addPartyFields(Metadata meta, String field, Contact c) {
        if (c == null) {
            return;
        }
        meta.add(field,  c.toString());
        meta.add(field + ExtraProperties.CONVERSATION_SUFFIX_ID, Long.toString(c.getUserId()));
        meta.add(field + ExtraProperties.CONVERSATION_SUFFIX_NAME, c.getFullname());
        meta.add(field + ExtraProperties.CONVERSATION_SUFFIX_PHONE, c.getPhone());
        meta.add(field + ExtraProperties.CONVERSATION_SUFFIX_USERNAME, c.getUsername());
    }

    private String getChatNamePrefix(Chat c) {
        String title = "Telegram ";
        if (c.isChannel()) {
            title += "Channel";
        } else if (c.isGroup()) {
            title += "Group";
        } else {
            title += "Chat";
        }
        if (c.isGroupOrChannel() && StringUtils.isBlank(c.getC().getFullname()) && StringUtils.isNotBlank(c.getName())) {
            // group/channel data not decoded, use the name stored in the chats table
            title += " - " + c.getName() + " (ID:" + Math.abs(c.getShownId()) + ")";
        } else {
            title += " - " + c.getC().toString();
        }
        return title;
    }

    private static String getChatName(Chat c) {
        String name = c.getC().getFullname();
        if (c.isGroupOrChannel() && StringUtils.isBlank(name)) {
            name = c.getName();
        }
        return StringUtils.isNotBlank(name) ? name : null;
    }

    private void extractMessages(String chatName, List<MessageMultiMedia> messages, Contact account, Extractor e,
            long parentId, ContentHandler handler, EmbeddedDocumentExtractor extractor, ParseContext context)
            throws SAXException, IOException {
        int msgCount = 0;
        for (MessageMultiMedia m : messages) {
            Metadata meta = new Metadata();
            meta.set(TikaCoreProperties.TITLE, chatName + "_message_" + msgCount++); //$NON-NLS-1$
            meta.set(StandardParser.INDEXER_CONTENT_TYPE, TELEGRAM_MESSAGE.toString());
            meta.set(ExtraProperties.PARENT_VIRTUAL_ID, Long.toString(parentId));
            meta.set(ExtraProperties.PARENT_VIEW_POSITION, String.valueOf(m.getId()));
            meta.set(ExtraProperties.USER_ACCOUNT_TYPE, TELEGRAM);
            meta.set(ExtraProperties.MESSAGE_DATE, m.getTimeStamp());
            meta.set(TikaCoreProperties.CREATED, m.getTimeStamp());
            meta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
            if (m.isDeleted()) {
                meta.set(ExtraProperties.DELETED, Boolean.toString(true));
            }
            if (m.getEditDate() != null) {
                meta.set(ExtraProperties.COMMUNICATION_IS_EDITED, true);
                meta.set(ExtraProperties.COMMUNICATION_EDIT_DATE, m.getEditDate());
            }
            String location = m.getLocation();
            if (location != null) {
                meta.add(ExtraProperties.LOCATIONS, location);
            }
            addPartyFields(meta, ExtraProperties.COMMUNICATION_FROM, m.getFrom());

            if (m.getChat().isGroupOrChannel()) {
                ChatGroup groupChat = (ChatGroup) m.getChat();
                String to = groupChat.isGroup() ? "Group " : "Channel ";
                to += groupChat.getName() + " (ID:" + (-groupChat.getShownId()) + ")";
                meta.add(ExtraProperties.COMMUNICATION_TO, to);
                meta.set(ExtraProperties.IS_GROUP_MESSAGE, Boolean.toString(true));
            } else {
                if (m.getToId() != 0) {
                    addPartyFields(meta, ExtraProperties.COMMUNICATION_TO, e.getContact(m.getToId()));
                } else if (m.isFromMe()) {
                    addPartyFields(meta, ExtraProperties.COMMUNICATION_TO, m.getChat().getC());
                } else if (account != null) {
                    addPartyFields(meta, ExtraProperties.COMMUNICATION_TO, account);
                }
            }

            if (m.isFromMe()) {
                meta.set(ExtraProperties.COMMUNICATION_DIRECTION, ConversationConstants.DIRECTION_OUTGOING);
            } else {
                meta.set(ExtraProperties.COMMUNICATION_DIRECTION, ConversationConstants.DIRECTION_INCOMING);
            }

            meta.set(ExtraProperties.MESSAGE_BODY, m.getData());

            Message media = m.getMessage();
            if (media != null) {
                DecodedFields.addTo(meta, media.getDecodedFields());
                meta.add("mediaName", media.getMediaName());

                if (media.getMediaMime() != null) {
                    meta.add(ExtraProperties.MESSAGE_BODY, ATTACHMENT_MESSAGE + media.getMediaMime());
                }
                if (media.getMediaSize() != 0) {
                    meta.set("mediaSize", Long.toString(media.getMediaSize()));
                }
                if (HashUtils.isValidHash(media.getMediaHash())) {
                    meta.add(StandardParser.INDEXER_CONTENT_TYPE, TELEGRAM_ATTACHMENT.toString());
                    meta.add(ExtraProperties.LINKED_ITEMS, BasicProps.HASH + ":" + media.getMediaHash()); //$NON-NLS-1$
                    if (!media.getChildPornSets().isEmpty()) {
                        meta.add(ExtraProperties.HASHDB_STATUS, "pedo");
                        for (String set : media.getChildPornSets()) {
                            meta.add(ExtraProperties.HASHDB_SET, set);
                        }
                    }
                    // TODO store thumb in metadata?
                }

            }

            if (m.isPhoneCall()) {
                meta.set(StandardParser.INDEXER_CONTENT_TYPE, TELEGRAM_CALL.toString());
            }
            // system messages
            if (meta.get(ExtraProperties.MESSAGE_BODY) == null && m.getType() != null && !m.getType().isEmpty()) {
                meta.add(ExtraProperties.MESSAGE_BODY, m.getType().toUpperCase());
            }

            meta.set(BasicProps.LENGTH, "");
            EmbeddedDocuments.parseEmbedded(extractor, new EmptyInputStream(), handler, meta, context, false);
        }
    }

    public void parseTelegramDBIOS(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        try (Connection conn = getConnection(stream, metadata, context)) {
            IItemSearcher searcher = context.get(IItemSearcher.class);
            Extractor e = new Extractor(conn);
            e.setSearcher(searcher);

            e.extractContactsIOS();

            // extract user account after contacts to link the account id with the contact
            Contact useraccount = e.extractUserAccountIOS();
            if (useraccount != null) {
                createAccountHTML(useraccount, handler, context);
            }
            ReportGenerator r = new ReportGenerator(searcher);
            EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);

            if (e.getContacts() != null) {
                for (Contact c : e.getContacts().values()) {
                    byte[] bytes = r.genarateContactHtml(c);
                    Metadata cMetadata = new Metadata();
                    cMetadata.set(StandardParser.INDEXER_CONTENT_TYPE, TELEGRAM_CONTACT.toString());
                    cMetadata.set(TikaCoreProperties.TITLE, c.getTitle());
                    cMetadata.set(ExtraProperties.USER_NAME, c.getName());
                    cMetadata.set(ExtraProperties.USER_PHONE, c.getPhone());
                    cMetadata.set(ExtraProperties.USER_ACCOUNT, c.getUserId() + "");
                    cMetadata.set(ExtraProperties.USER_ACCOUNT_TYPE, TELEGRAM);
                    cMetadata.set(ExtraProperties.USER_NOTES, c.getUsername());
                    cMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
                    DecodedFields.addTo(cMetadata, c.getDecodedFields());
                    if (c.getAvatar() != null) {
                        cMetadata.set(ExtraProperties.THUMBNAIL_BASE64, Base64.getEncoder().encodeToString(c.getAvatar()));
                    }
                    ByteArrayInputStream contactStream = new ByteArrayInputStream(bytes);
                    EmbeddedDocuments.parseEmbedded(extractor, contactStream, handler, cMetadata, context, false);
                }
            }

            e.extractChatListIOS();
            // extract medias from table, used when the message has only a media reference
            e.extractMediaIOS();
            for (Chat c : e.getChatList()) {
                c.getMessages().addAll(e.extractMessagesIOS(c));
                generateChat(c, useraccount, e, searcher, handler, extractor, context);
                c.getMessages().clear();
            }

        } catch (SQLException e) {
            e.printStackTrace();
            throw new TikaException("Error parsing telegram ios database", e);
        }
    }

    private Contact searchAndroidAccount(IItemSearcher searcher, String dbPath) {
        if (searcher != null) {
            String query = BasicProps.CONTENTTYPE + ":\"" + TELEGRAM_USER_CONF.toString() + "\"";
            List<IItemReader> result = searcher.search(query);
            IItemReader item = getBestItem(result, dbPath);
            if (item != null) {
                try (InputStream is = item.getBufferedInputStream()) {
                    Contact account = decodeAndroidAccount(is);
                    if (account != null)
                        return account;

                } catch (Exception e) {
                    e.printStackTrace();
                }

            }
        }
        Contact account = new Contact(0);
        // TODO externalize to locale properties
        account.setName("unknown account");
        return account;
    }

    private IItemReader getBestItem(List<IItemReader> result, String path) {
        if (result.size() == 1) {
            return result.get(0);
        } else if (result.size() > 1) {
            while ((path = new File(path).getParent()) != null) {
                for (IItemReader item : result) {
                    if (item.getPath().startsWith(path)) {
                        return item;
                    }
                }
            }
        }
        return null;
    }

    private Contact decodeAndroidAccount(InputStream stream) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        DocumentBuilder builder = factory.newDocumentBuilder();
        Document doc = builder.parse(stream);
        XPathFactory xPathfactory = XPathFactory.newInstance();
        XPath xpath = xPathfactory.newXPath();
        XPathExpression expr = xpath.compile("//string[@name=\"user\"]");
        NodeList nl = (NodeList) expr.evaluate(doc, XPathConstants.NODESET);
        DecoderTelegramInterface d = (DecoderTelegramInterface) Class.forName(Extractor.DECODER_CLASS)
                .getDeclaredConstructor().newInstance();

        if (nl.getLength() > 0) {
            Element e = (Element) nl.item(0);
            byte[] b = Base64.getMimeDecoder().decode(e.getTextContent());
            Contact user = Contact.getContactFromBytes(b, d);
            return user;
        }
        return null;
    }

    public void parseAndroidAccount(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws SAXException, IOException, TikaException {

        try {
            Contact user = decodeAndroidAccount(stream);
            if (user != null) {
                createAccountHTML(user, handler, context);
            }

        } catch (Exception e) {
            throw new TikaException("Error parsing telegram account", e);
        }

    }

    private void createAccountHTML(Contact user, ContentHandler handler, ParseContext context)
            throws IOException, SAXException {
        Metadata meta = new Metadata();
        meta.set(StandardParser.INDEXER_CONTENT_TYPE, TELEGRAM_ACCOUNT.toString());
        meta.set(TikaCoreProperties.TITLE, "Telegram - " + user.getFullname());
        meta.set(ExtraProperties.USER_NAME, user.getName());
        meta.set(ExtraProperties.USER_PHONE, user.getPhone());
        meta.set(ExtraProperties.USER_ACCOUNT, user.getUsername());
        meta.set(ExtraProperties.USER_ACCOUNT_TYPE, TELEGRAM);
        meta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
        Extractor ex = new Extractor();
        IItemSearcher searcher = context.get(IItemSearcher.class);
        ex.setSearcher(searcher);
        ex.searchAvatar(user, user.getPhotos());
        if (user.getAvatar() != null) {
            meta.set(ExtraProperties.THUMBNAIL_BASE64, Base64.getEncoder().encodeToString(user.getAvatar()));
        }

        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        ReportGenerator reportGenerator = new ReportGenerator(searcher);
        byte[] bytes = reportGenerator.genarateContactHtml(user);
        ByteArrayInputStream contactStream = new ByteArrayInputStream(bytes);
        EmbeddedDocuments.parseEmbedded(extractor, contactStream, handler, meta, context, false);
    }

    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        IItemReader item = context.get(IItemReader.class);
        if ((!enabledForUfdr || PhoneParsingConfig.isExternalPhoneParsersOnly())
                && PhoneParsingConfig.isFromUfdrDatasourceReader(item)) {
            return;
        }

        String mimetype = metadata.get(StandardParser.INDEXER_CONTENT_TYPE);
        if (mimetype.equals(TELEGRAM_DB.toString())) {
            parseTelegramDBAndroid(stream, handler, metadata, context);
        } else if (mimetype.equals(TELEGRAM_DB_IOS.toString())) {
            parseTelegramDBIOS(stream, handler, metadata, context);
        } else if (mimetype.equals(TELEGRAM_USER_CONF.toString())) {
            parseAndroidAccount(stream, handler, metadata, context);
        }
    }
}
