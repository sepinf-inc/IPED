package iped.parsers.ufed;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.JSoupParser;
import org.apache.tika.sax.XHTMLContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;

import iped.data.IItem;
import iped.data.IItemReader;
import iped.parsers.standard.StandardParser;
import iped.parsers.ufed.handler.AttachmentHandler;
import iped.parsers.ufed.handler.ChatActivityHandler;
import iped.parsers.ufed.handler.ContactHandler;
import iped.parsers.ufed.handler.InstantMessageHandler;
import iped.parsers.ufed.model.Attachment;
import iped.parsers.ufed.model.ChatActivity;
import iped.parsers.ufed.model.Contact;
import iped.parsers.ufed.model.InstantMessage;
import iped.parsers.util.EmbeddedDocuments;
import iped.parsers.util.Messages;
import iped.parsers.util.OmitEmptyArraysTypeAdapterFactory;
import iped.properties.BasicProps;
import iped.properties.MediaTypes;
import iped.search.IItemSearcher;
import iped.utils.EmptyInputStream;

@TikaComponent(name = "iped-ufed-message-parser", spi = false)
public class UfedMessageParser extends AbstractParser {

    private static final long serialVersionUID = -4738095481615972119L;

    private static final Logger logger = LoggerFactory.getLogger(UfedMessageParser.class);

    private static final Set<MediaType> SUPPORTED_TYPES = Set.of(MediaTypes.UFED_MESSAGE_MIME);

    private static final String JSON_TEMP_ATTR = "message:json";

    private static final Set<String> chatMessageUfedIds = ConcurrentHashMap.newKeySet();

    private Gson gson = new GsonBuilder() //
            .registerTypeAdapterFactory(new OmitEmptyArraysTypeAdapterFactory()) //
            .addSerializationExclusionStrategy(new ExclusionStrategy() {
                @Override
                public boolean shouldSkipField(FieldAttributes f) {
                    return f.getName().equals("attributes"); // don't print attributes in JSON
                }
                @Override
                public boolean shouldSkipClass(Class<?> clazz) {
                    return false;
                }
            })
            .setPrettyPrinting() //
            .disableHtmlEscaping() //
            .setDateFormat(Messages.getString("UfedMessageParser.DateFormat")) //
            .create();

    private boolean extractActivityLogs = true;
    private boolean extractAttachments = true;
    private boolean extractSharedContacts = true;

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    public void setExtractActivityLogs(boolean extractActivityLogs) {
        this.extractActivityLogs = extractActivityLogs;
    }

    public void setExtractAttachments(boolean extractAttachments) {
        this.extractAttachments = extractAttachments;
    }

    public void setExtractSharedContacts(boolean extractSharedContacts) {
        this.extractSharedContacts = extractSharedContacts;
    }

    public static void addChatMessageUfedId(String ufedId) {
        chatMessageUfedIds.add(ufedId);
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        try {
            IItemSearcher searcher = context.get(IItemSearcher.class);
            IItemReader item = context.get(IItemReader.class);
            EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);

            if (item == null || searcher == null) {
                return;
            }

            InstantMessage message = null;
            if (stream instanceof TikaInputStream) {
                message = (InstantMessage) stream.getOpenContainer();
            }
            if (message == null) {
                // view is already generated — proceed to parse with JSoupParser
                JSoupParser parser = new JSoupParser();
                parser.parse(stream, handler, metadata, context);
                return;
            }

            if (!item.isSubItem() && item instanceof IItem && chatMessageUfedIds.contains(message.getId())) {
                // ignore orphan messages (not related to chats) whose IDs were from messages already extracted from chats
                ((IItem) item).setToIgnore(true);
                return;
            }

            InstantMessageHandler messageHandler = new InstantMessageHandler(message, item);
            messageHandler.loadReferences(searcher);
            messageHandler.fillMetadata(metadata);
            messageHandler.updateItemNameWithTitle();
            messageHandler.addLinkedItemsAndSharedHashes(metadata, searcher);

            if (extractor.shouldParseEmbedded(metadata, context)) {

                if (extractActivityLogs) {
                    extractActivityLog(message, handler, extractor, context);
                }
                if (extractAttachments) {
                    extractAttachments(message, handler, extractor, false, context);
                } else {
                    extractAttachments(message, handler, extractor, true, context);
                }
                if (extractSharedContacts) {
                    extractSharedContacts(message, handler, extractor, context);
                }
            }

            // parse message content into the XHTML handler
            XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
            xhtml.startDocument();
            try {
                parseMessage(item, message, xhtml);
            } finally {
                xhtml.endDocument();
            }

        } catch (Exception e) {
            logger.error("Error processing InstantMessage", e);
            throw e;
        }
    }

    private void parseMessage(IItemReader item, InstantMessage message, XHTMLContentHandler handler) throws SAXException {

        String json = null;
        if (item instanceof IItem) {
            // restore previously generated JSON
            json = (String) ((IItem) item).getTempAttribute(JSON_TEMP_ATTR);
        }

        if (json == null) {

            json = toJson(message);
        }

        // render
        handler.element("pre", json);

        if (item instanceof IItem) {
            // to be reused by MakePreviewTask
            ((IItem) item).setTempAttribute(JSON_TEMP_ATTR, json);
        }
    }

    /**
     * Serializes the message to JSON, without the properties that are empty
     * objects.
     */
    String toJson(InstantMessage message) {
        // They are removed from the tree and not from the printed lines, which left
        // a trailing comma when the removed line was the last one of its object. The
        // tree is built only once: checking each object while it is written, in a
        // type adapter, serializes the nested ones several times.
        JsonElement tree = gson.toJsonTree(message);
        removeEmptyObjects(tree);
        return gson.toJson(tree);
    }

    private static void removeEmptyObjects(JsonElement element) {
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                removeEmptyObjects(child);
            }
        } else if (element.isJsonObject()) {
            Iterator<JsonElement> children = element.getAsJsonObject().asMap().values().iterator();
            while (children.hasNext()) {
                JsonElement child = children.next();
                // children first: an object left with no properties is removed too
                removeEmptyObjects(child);
                if (child.isJsonObject() && child.getAsJsonObject().isEmpty()) {
                    children.remove();
                }
            }
        }
    }

    private void extractActivityLog(InstantMessage message, ContentHandler handler, EmbeddedDocumentExtractor extractor, ParseContext context)
            throws SAXException, IOException {

        ChatActivity activity = message.getActivityLog();
        if (activity != null) {

            ChatActivityHandler activityHandler = new ChatActivityHandler(activity, message.getSource());

            Metadata activityMeta = activityHandler.createMetadata();
            activityMeta.set(TikaCoreProperties.TITLE, activityHandler.getTitle());
            activityMeta.set(StandardParser.INDEXER_CONTENT_TYPE, activity.getMediaType().toString());
            activityMeta.set(BasicProps.LENGTH, "");

            EmbeddedDocuments.parseEmbedded(extractor, new EmptyInputStream(), handler, activityMeta, context, false);
        }
    }

    private void extractAttachments(InstantMessage message, ContentHandler handler, EmbeddedDocumentExtractor extractor,
            boolean onlyUnreferenced, ParseContext context) throws SAXException, IOException {

        // own + forwarded embedded attachments, without duplicates
        for (Attachment attach : message.getAllAttachments()) {
            if (onlyUnreferenced && attach.getUnreferencedContent() == null) {
                continue;
            }

            AttachmentHandler attachHandler = new AttachmentHandler(attach, null);
            Metadata attachMeta = attachHandler.createMetadata();

            InputStream inputStream;
            if (attach.getUnreferencedContent() != null) {
                inputStream = new ByteArrayInputStream(attach.getUnreferencedContent());
                attachMeta.set(TikaCoreProperties.RESOURCE_NAME_KEY, attach.getFilename());
                attachMeta.set(StandardParser.INDEXER_CONTENT_TYPE, attach.getContentType());
                attachMeta.set(BasicProps.LENGTH, Integer.toString(attach.getUnreferencedContent().length));
            } else {
                inputStream = new EmptyInputStream();
                attachMeta.set(TikaCoreProperties.TITLE, attachHandler.getTitle());
                attachMeta.set(StandardParser.INDEXER_CONTENT_TYPE, attach.getMediaType().toString());
                attachMeta.set(BasicProps.LENGTH, "");
            }

            EmbeddedDocuments.parseEmbedded(extractor, inputStream, handler, attachMeta, context, false);
        }
    }

    private void extractSharedContacts(InstantMessage message, ContentHandler handler, EmbeddedDocumentExtractor extractor, ParseContext context)
            throws SAXException, IOException {

        for (Contact sharedContact : message.getSharedContacts()) {

            // don't extract shared contact already present in the case
            if (sharedContact.getReferencedContact().isPresent()) {
                continue;
            }

            ContactHandler contactHandler = new ContactHandler(sharedContact);

            Metadata shareContactMeta = contactHandler.createMetadata();
            shareContactMeta.set(TikaCoreProperties.TITLE, contactHandler.getTitle());
            shareContactMeta.set(StandardParser.INDEXER_CONTENT_TYPE, sharedContact.getMediaType().toString());
            shareContactMeta.set(BasicProps.LENGTH, "");

            TikaInputStream sharedContactInput = TikaInputStream.get(new EmptyInputStream());
            sharedContactInput.setOpenContainer(sharedContact);
            EmbeddedDocuments.parseEmbedded(extractor, sharedContactInput, handler, shareContactMeta, context, false);
        }
    }
}
