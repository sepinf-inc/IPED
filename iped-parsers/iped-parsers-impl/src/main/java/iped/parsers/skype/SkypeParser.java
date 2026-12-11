package iped.parsers.skype;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.data.IItemReader;
import iped.parsers.sqlite.SQLite3Parser;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.ChildPornHashLookup;
import iped.parsers.util.ConversationConstants;
import iped.parsers.util.EmbeddedDocuments;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.Messages;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;
import iped.utils.EmptyInputStream;
import iped.utils.IOUtil;

/**
 * Parser para banco de dados do Skype
 *
 * @author Patrick Dalla Bernardina patrick.pdb@pf.gov.br
 */
@TikaComponent(name = "iped-skype-parser", spi = false)
public class SkypeParser extends AbstractParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    public static final String SKYPE = "Skype"; //$NON-NLS-1$
    public static final MediaType SKYPE_MIME = MediaType.application("sqlite-skype"); //$NON-NLS-1$
    public static final MediaType SKYPE_MIME_V12 = MediaType.application("sqlite-skype-v12"); //$NON-NLS-1$
    private static final Set<MediaType> SUPPORTED_TYPES = new HashSet<MediaType>();

    static {
        SUPPORTED_TYPES.add(SKYPE_MIME);
        SUPPORTED_TYPES.add(SKYPE_MIME_V12);
    }

    private SQLite3Parser sqliteParser = new SQLite3Parser();

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    public static final String CONTACT_MIME_TYPE = "contact/x-skype-contact"; //$NON-NLS-1$
    public static final String ACCOUNT_MIME_TYPE = "contact/x-skype-account"; //$NON-NLS-1$
    public static final String MESSAGE_MIME_TYPE = "message/x-skype-message"; //$NON-NLS-1$
    public static final String ATTACHMENT_MIME_TYPE = "message/x-skype-attachment"; //$NON-NLS-1$
    public static final String FILETRANSFER_MIME_TYPE = "message/x-skype-filetransfer"; //$NON-NLS-1$
    public static final String CONVERSATION_MIME_TYPE = "application/x-skype-conversation"; //$NON-NLS-1$

    private boolean extractMessages = true;

    public void setExtractMessages(boolean extractMessages) {
        this.extractMessages = extractMessages;
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        SkypeStorage sqlite = null;

        IItemSearcher searcher = context.get(IItemSearcher.class);

        String filePath = ""; //$NON-NLS-1$
        ItemInfo itemInfo = context.get(ItemInfo.class);
        if (itemInfo != null)
            filePath = itemInfo.getPath();

        try {
            // call here instead of catch clause because calls, videos and other info are
            // not parsed currently
            sqliteParser.parse(stream, handler, metadata, context);

            if (extractor.shouldParseEmbedded(metadata, context)) {
                sqlite = new SkypeStorageFactory().createFromMediaType(stream, metadata, context, filePath);

                if (searcher != null)
                    sqlite.searchMediaCache(searcher);
                ReportGenerator r = new ReportGenerator(handler, metadata, sqlite.getSkypeName());

                Collection<SkypeContact> contatos = sqlite.extraiContatos();
                SkypeAccount account = sqlite.getAccount();

                HashMap<String, SkypeUser> contactMap = new HashMap<>();
                contactMap.put(account.getId(), account);
                contactMap.put(account.getSkypeName(), account);

                for (SkypeContact c : contatos) {
                    contactMap.put(c.getId(), c);
                    contactMap.put(c.getSkypeName(), c);

                    Metadata cMetadata = new Metadata();
                    cMetadata.set(StandardParser.INDEXER_CONTENT_TYPE, CONTACT_MIME_TYPE);
                    cMetadata.set(HttpHeaders.CONTENT_TYPE, CONTACT_MIME_TYPE);
                    String name = c.getBestName();
                    cMetadata.set(TikaCoreProperties.TITLE, name);
                    cMetadata.set(ExtraProperties.USER_NAME, name);
                    cMetadata.set(ExtraProperties.USER_ACCOUNT, c.getSkypeName());
                    cMetadata.set(ExtraProperties.USER_ACCOUNT_TYPE, SKYPE);
                    cMetadata.set(ExtraProperties.CONTACT_OF_ACCOUNT, account.getSkypeName());
                    cMetadata.set(ExtraProperties.USER_EMAIL, c.getEmail());
                    cMetadata.set(ExtraProperties.USER_PHONE, c.getAssignedPhone());
                    cMetadata.set(ExtraProperties.USER_BIRTH, c.getBirthday());
                    cMetadata.set(ExtraProperties.USER_ADDRESS, c.getCity());
                    cMetadata.set(ExtraProperties.USER_NOTES, c.getAbout());
                    cMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
                    if (c.getAvatar() != null) {
                        cMetadata.set(ExtraProperties.THUMBNAIL_BASE64, Base64.getEncoder().encodeToString(c.getAvatar()));
                    }

                    if (extractor.shouldParseEmbedded(cMetadata, context)) {
                        ByteArrayInputStream chatStream = new ByteArrayInputStream(r.generateSkypeContactHtml(c));
                        EmbeddedDocuments.parseEmbedded(extractor, chatStream, handler, cMetadata, context, false);
                    }
                }

                Collection<SkypeConversation> convs = sqlite.extraiMensagens();

                int msgCount = 0;
                for (SkypeConversation conv : convs) {

                    if (conv.getMessages() == null || conv.getMessages().isEmpty()) {
                        /* se não houver mensagens na conversa não a processa */
                        continue;
                    }
                    msgCount += conv.getMessages().size();

                    // normalize message recipients to use skypeName
                    for (SkypeMessage sm : conv.getMessages()) {
                        if (sm.getAutor() != null) {
                            SkypeUser user = contactMap.get(sm.getAutor());
                            if (user != null && user.getSkypeName() != null
                                    && !sm.getAutor().equals(user.getSkypeName()))
                                sm.setAutor(user.getSkypeName());
                        }
                        if (sm.getDestino() != null) {
                            SkypeUser user = contactMap.get(sm.getDestino());
                            if (user != null && user.getSkypeName() != null
                                    && !sm.getDestino().equals(user.getSkypeName()))
                                sm.setDestino(user.getSkypeName());
                        }
                    }

                    /* adiciona a conversação */
                    boolean isGroup = conv.getParticipantes() != null && conv.getParticipantes().size() > 1;

                    Metadata chatMetadata = new Metadata();
                    chatMetadata.set(StandardParser.INDEXER_CONTENT_TYPE, CONVERSATION_MIME_TYPE);
                    chatMetadata.set(HttpHeaders.CONTENT_TYPE, CONVERSATION_MIME_TYPE);
                    chatMetadata.set(TikaCoreProperties.TITLE, conv.getTitle());
                    chatMetadata.set(TikaCoreProperties.CREATED, conv.getCreationDate());
                    chatMetadata.set(TikaCoreProperties.MODIFIED, conv.getLastActivity());
                    chatMetadata.set(ExtraProperties.ITEM_VIRTUAL_ID, conv.getId());
                    chatMetadata.set(BasicProps.HASCHILD, Boolean.TRUE.toString());
                    chatMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    // Conversation:Account
                    addPartyFields(chatMetadata, ExtraProperties.CONVERSATION_ACCOUNT, contactMap, account.getSkypeName());
                    addPartyFields(chatMetadata, ExtraProperties.CONVERSATION_PARTICIPANTS, contactMap, account.getSkypeName());

                    // Conversation:Participants
                    if (conv.getParticipantes() != null) {
                        for (String participant : conv.getParticipantes()) {
                            addPartyFields(chatMetadata, ExtraProperties.CONVERSATION_PARTICIPANTS, contactMap, participant);
                        }
                    }

                    // Conversation:{ID, Name, Type, MessagesCount}
                    chatMetadata.set(ExtraProperties.CONVERSATION_ID, conv.getId());
                    chatMetadata.set(ExtraProperties.CONVERSATION_NAME,
                            StringUtils.firstNonBlank(conv.getDisplayName(), conv.getChatName(), conv.getTitle()));
                    chatMetadata.set(ExtraProperties.CONVERSATION_TYPE,
                            isGroup ? ConversationConstants.TYPE_GROUP : ConversationConstants.TYPE_ONEONONE);
                    chatMetadata.set(ExtraProperties.CONVERSATION_MESSAGES_COUNT, conv.getMessages().size());

                    storeSharedHashes(conv, chatMetadata);

                    if (extractor.shouldParseEmbedded(chatMetadata, context)) {
                        ByteArrayInputStream chatStream = new ByteArrayInputStream(
                                r.generateSkypeConversationHtml(conv));
                        EmbeddedDocuments.parseEmbedded(extractor, chatStream, handler, chatMetadata, context, false);
                    }

                    int msgNum = 0;
                    /* adiciona as mensagens */
                    if (extractMessages)
                        for (SkypeMessage sm : conv.getMessages()) {
                            Metadata meta = new Metadata();
                            meta.set(StandardParser.INDEXER_CONTENT_TYPE, MESSAGE_MIME_TYPE);
                            meta.set(TikaCoreProperties.TITLE, conv.getTitle() + "_msg_" + msgNum++);
                            meta.set(TikaCoreProperties.CREATED, sm.getData());
                            meta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
                            meta.set(ExtraProperties.PARENT_VIRTUAL_ID, conv.getId());
                            meta.set(ExtraProperties.PARENT_VIEW_POSITION, String.valueOf(sm.getId()));
                            meta.set(ExtraProperties.USER_ACCOUNT_TYPE, SKYPE);
                            meta.set(ExtraProperties.MESSAGE_DATE, sm.getData());
                            meta.set(ExtraProperties.COMMUNICATION_DIRECTION, sm.isFromMe()
                                    ? ConversationConstants.DIRECTION_OUTGOING : ConversationConstants.DIRECTION_INCOMING);
                            addPartyFields(meta, ExtraProperties.COMMUNICATION_FROM, contactMap, sm.getAutor());
                            if (sm.getDestino() != null) {
                                addPartyFields(meta, ExtraProperties.COMMUNICATION_TO, contactMap, sm.getDestino());
                            } else if (isGroup) {
                                meta.set(ExtraProperties.COMMUNICATION_TO, conv.getTitle());
                            }
                            if (isGroup) {
                                meta.set(ExtraProperties.IS_GROUP_MESSAGE, Boolean.toString(true));
                            }
                            meta.set(ExtraProperties.MESSAGE_BODY, sm.getConteudo());
                            meta.set("messageStatus", String.valueOf(sm.getChatMessageStatus()));
                            meta.set("sendingStatus", String.valueOf(sm.getSendingStatus()));
                            meta.set(BasicProps.LENGTH, "");

                            if (sm.getDataEdicao() != null) {
                                meta.set(TikaCoreProperties.MODIFIED, sm.getDataEdicao());
                                meta.set(ExtraProperties.COMMUNICATION_IS_EDITED, true);
                                meta.set(ExtraProperties.COMMUNICATION_EDIT_DATE, sm.getDataEdicao());
                            }
                            if (sm.getAnexoUri() != null && sm.getAnexoUri().getCacheFile() != null) {
                                IItemReader item = sm.getAnexoUri().getCacheFile();
                                String referenceQuery = BasicProps.HASH + ":" + item.getHash();
                                meta.set(ExtraProperties.LINKED_ITEMS, referenceQuery); // $NON-NLS-1$
                                meta.set(StandardParser.INDEXER_CONTENT_TYPE, ATTACHMENT_MIME_TYPE);
                                List<String> hashSets = ChildPornHashLookup.lookupHash(item.getHash());
                                if (!hashSets.isEmpty()) {
                                    meta.set(ExtraProperties.HASHDB_STATUS, "pedo");
                                    for (String set : hashSets) {
                                        meta.add(ExtraProperties.HASHDB_SET, set);
                                    }
                                }
                            }

                            EmbeddedDocuments.parseEmbedded(extractor, new EmptyInputStream(), handler, meta, context, false);
                        }
                }

                Collection<SkypeFileTransfer> transfers = sqlite.extraiTransferencias();

                for (SkypeFileTransfer t : transfers) {
                    /* add file transfers */
                    Metadata tMetadata = new Metadata();
                    tMetadata.set(StandardParser.INDEXER_CONTENT_TYPE, FILETRANSFER_MIME_TYPE);
                    String name = Messages.getString("SkypeParser.SkypeTransfer") + " " + t.getFilename();
                    tMetadata.set(TikaCoreProperties.TITLE, name);
                    tMetadata.set(ExtraProperties.PARENT_VIRTUAL_ID, t.getConversation().getId());
                    tMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
                    // TODO embed transfer in parent chat html
                    // tMetadata.set(ExtraProperties.PARENT_VIEW_POSITION,
                    // String.valueOf(t.getId()));
                    tMetadata.set(ExtraProperties.USER_ACCOUNT_TYPE, SKYPE);
                    tMetadata.set(TikaCoreProperties.CREATED, t.getStart());
                    tMetadata.set(TikaCoreProperties.MODIFIED, t.getFinish());
                    tMetadata.set(ExtraProperties.MESSAGE_DATE, t.getStart());
                    tMetadata.set(ExtraProperties.MESSAGE_BODY, name);
                    tMetadata.set(ExtraProperties.COMMUNICATION_DIRECTION,
                            t.getFrom() != null && t.getFrom().equals(sqlite.getSkypeName())
                                    ? ConversationConstants.DIRECTION_OUTGOING : ConversationConstants.DIRECTION_INCOMING);
                    addPartyFields(tMetadata, ExtraProperties.COMMUNICATION_FROM, contactMap, t.getFrom());
                    if (t.getType() == 3 && t.getConversation().getParticipantes() != null && t.getConversation().getParticipantes().size() > 1) {
                        tMetadata.set(ExtraProperties.COMMUNICATION_TO, t.getConversation().getTitle());
                        tMetadata.set(ExtraProperties.IS_GROUP_MESSAGE, Boolean.toString(true));
                    } else {
                        addPartyFields(tMetadata, ExtraProperties.COMMUNICATION_TO, contactMap, t.getTo());
                    }

                    if (searcher != null) {
                        t.setItemQuery(getItemQuery(t, searcher));
                        t.setItem(getItem(t.getItemQuery(), searcher));
                    }

                    if (t.getItem() != null) {
                        // do not bookmark small items with common hashes
                        if (t.getItem().getLength() >= 512) {
                            tMetadata.add(ExtraProperties.LINKED_ITEMS, BasicProps.HASH + ":" + t.getItem().getHash());
                            if (t.getFrom().equals(sqlite.getSkypeName()))
                                tMetadata.add(ExtraProperties.SHARED_HASHES, t.getItem().getHash());
                        }
                        List<String> hashSets = ChildPornHashLookup.lookupHash(t.getItem().getHash());
                        if (!hashSets.isEmpty()) {
                            tMetadata.set(ExtraProperties.HASHDB_STATUS, "pedo");
                            for (String set : hashSets) {
                                tMetadata.add(ExtraProperties.HASHDB_SET, set);
                            }
                        }
                    }

                    if (extractor.shouldParseEmbedded(tMetadata, context)) {
                        ByteArrayInputStream chatStream = new ByteArrayInputStream(
                                r.generateSkypeTransferenciaHtml(t, searcher));
                        EmbeddedDocuments.parseEmbedded(extractor, chatStream, handler, tMetadata, context, false);
                    }
                }

                // cria o item que representa a conta do usuário (Account)
                Metadata meta = new Metadata();
                meta.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());
                meta.set(StandardParser.INDEXER_CONTENT_TYPE, ACCOUNT_MIME_TYPE);
                meta.set(HttpHeaders.CONTENT_TYPE, ACCOUNT_MIME_TYPE);
                String name = account.getBestName();
                meta.set(TikaCoreProperties.TITLE, name);
                meta.set(ExtraProperties.USER_NAME, name);
                meta.set(ExtraProperties.USER_ACCOUNT, account.getSkypeName());
                meta.set(ExtraProperties.USER_ACCOUNT_TYPE, SKYPE);
                meta.set(ExtraProperties.USER_EMAIL, account.getEmail());
                meta.set(ExtraProperties.USER_BIRTH, account.getBirthday());
                meta.set(ExtraProperties.USER_NOTES, account.getAbout());
                if (account.getPhoneHome() != null)
                    meta.add(ExtraProperties.USER_PHONE, account.getPhoneHome());
                if (account.getPhoneOffice() != null)
                    meta.add(ExtraProperties.USER_PHONE, account.getPhoneOffice());
                if (account.getPhoneMobile() != null)
                    meta.add(ExtraProperties.USER_PHONE, account.getPhoneMobile());
                if (account.getCity() != null)
                    meta.add(ExtraProperties.USER_ADDRESS, account.getCity());
                if (account.getProvince() != null)
                    meta.add(ExtraProperties.USER_ADDRESS, account.getProvince());
                if (account.getCountry() != null)
                    meta.add(ExtraProperties.USER_ADDRESS, account.getCountry());
                if (account.getAvatar() != null) {
                    meta.set(ExtraProperties.THUMBNAIL_BASE64, Base64.getEncoder().encodeToString(account.getAvatar()));
                }

                if (extractor.shouldParseEmbedded(meta, context)) {
                    ByteArrayInputStream chatStream = new ByteArrayInputStream(
                            r.generateSkypeAccountHtml(account, contatos.size(), transfers.size(), msgCount));
                    EmbeddedDocuments.parseEmbedded(extractor, chatStream, handler, meta, context, false);
                }

            }

        } catch (Exception e) {
            throw new TikaException("SkypeParserException Exception", e); //$NON-NLS-1$

        } finally {
            IOUtil.closeQuietly(sqlite);
        }

    }

    private void addPartyFields(Metadata meta, String field, Map<String, SkypeUser> contactMap, String skypeName) {
        if (StringUtils.isBlank(skypeName)) {
            return;
        }
        meta.add(field, formatSkypeName(contactMap, skypeName));
        SkypeUser user = contactMap.get(skypeName);
        String id = (user != null && StringUtils.isNotBlank(user.getSkypeName())) ? user.getSkypeName() : skypeName;
        meta.add(field + ExtraProperties.CONVERSATION_SUFFIX_ID, id);
        if (user != null && StringUtils.isNotBlank(user.getBestName())) {
            meta.add(field + ExtraProperties.CONVERSATION_SUFFIX_NAME, user.getBestName());
        }
    }

    private String formatSkypeName(Map<String, SkypeUser> contactMap, String skypeName) {
        if (skypeName == null)
            return null;
        SkypeUser contact = contactMap.get(skypeName);
        if (contact != null && contact.getSkypeName() != null
                && !contact.getSkypeName().equals(contact.getBestName())) {
            return contact.getBestName() + " (" + contact.getSkypeName() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        } else if (contact != null && !skypeName.equals(contact.getBestName())) {
            return contact.getBestName() + " (" + skypeName + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        } else {
            return skypeName;
        }
    }

    private void storeSharedHashes(SkypeConversation conv, Metadata metadata) {
        for (SkypeMessage sm : conv.getMessages()) {
            if (sm.getAnexoUri() != null && sm.getAnexoUri().getCacheFile() != null)
                // do not bookmark small items with common hashes
                if (sm.getAnexoUri().getCacheFile().getLength() >= 512) {
                    metadata.add(ExtraProperties.LINKED_ITEMS,
                            BasicProps.HASH + ":" + sm.getAnexoUri().getCacheFile().getHash());
                    if (sm.isFromMe())
                        metadata.add(ExtraProperties.SHARED_HASHES, sm.getAnexoUri().getCacheFile().getHash());
                }
        }

    }

    private String getItemQuery(SkypeFileTransfer c, IItemSearcher searcher) {
        String sizeQuery = BasicProps.LENGTH + ":" + c.getFileSize(); //$NON-NLS-1$
        if (c.getFilePath() != null && !c.getFilePath().trim().isEmpty()) {
            String path = c.getFilePath().replace("\\", "/"); //$NON-NLS-1$ //$NON-NLS-2$
            if (path.indexOf(':') == 1)
                path = path.substring(3);
            if (searcher != null)
                path = searcher.escapeQuery(path);
            String query = sizeQuery + " && " + BasicProps.PATH + ":\"" + path + "\""; //$NON-NLS-1$//$NON-NLS-2$ //$NON-NLS-3$
            if (!searcher.search(query).isEmpty())
                return query;
        }
        String name = searcher != null ? searcher.escapeQuery(c.getFilename()) : c.getFilename();
        return sizeQuery + " && " + BasicProps.NAME + ":\"" + name + "\""; //$NON-NLS-1$//$NON-NLS-2$ //$NON-NLS-3$
    }

    private IItemReader getItem(String query, IItemSearcher searcher) {
        List<IItemReader> items = searcher.search(query);
        if (items.size() > 0)
            return items.get(0);
        else
            return null;
    }

}