package iped.parsers.signal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.content.TikaManager;
import iped.data.IItemReader;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.ItemInfo;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;
import junit.framework.TestCase;

public abstract class AbstractPkgTest extends TestCase {

    protected ParseContext signalContext;
    protected EmbeddedSignalParser signalTracker;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The detector and the registered types, used to check and name decrypted files
        TikaManager.initializeTikaConfig(false, false);
        // The keys and attachment rows read are kept by item: tests reuse ids and paths
        SignalKeys.clearCache();
        SignalAttachmentCryptoParser.clearCache();

        IItemSearcher noopSearcher = new IItemSearcher() {
            @Override
            public void close() throws IOException {}

            @Override
            public Iterable<IItemReader> searchIterable(String luceneQuery) {
                return Collections.emptyList();
            }

            @Override
            public List<IItemReader> search(String luceneQuery) {
                return Collections.emptyList();
            }

            @Override
            public IItemReader searchFirst(String luceneQuery) {
                return null;
            }

            @Override
            public String escapeQuery(String string) {
                return string;
            }
        };

        ItemInfo itemInfo = new ItemInfo(0, getName(), null, null, getName(), false);

        signalTracker = new EmbeddedSignalParser();
        signalContext = new ParseContext();
        signalContext.set(Parser.class, signalTracker);
        signalContext.set(ItemInfo.class, itemInfo);
        signalContext.set(IItemSearcher.class, noopSearcher);
    }

    @SuppressWarnings("serial")
    protected static class EmbeddedSignalParser extends AbstractParser {

        protected List<String> contentTypes     = new ArrayList<>();
        protected List<String> titles           = new ArrayList<>();
        protected List<String> messageBodies    = new ArrayList<>();
        protected List<String> messageFroms     = new ArrayList<>();
        protected List<String> messageTos       = new ArrayList<>();
        protected List<String> participants     = new ArrayList<>();
        protected List<String> messageDates     = new ArrayList<>();
        protected List<String> userAccountTypes = new ArrayList<>();
        protected List<String> groupIds         = new ArrayList<>();
        protected List<String> linkedItems      = new ArrayList<>();
        protected List<String> sharedHashes     = new ArrayList<>();
        protected List<String> chatHtml         = new ArrayList<>();
        // The metadata of every conversation, and of every message, call and attachment
        protected List<Metadata> chats          = new ArrayList<>();
        protected List<Metadata> communications = new ArrayList<>();
        // Decrypted attachments, by item name
        protected Map<String, byte[]> decoded   = new LinkedHashMap<>();

        @Override
        public Set<MediaType> getSupportedTypes(ParseContext context) {
            return new AutoDetectParser().getSupportedTypes(context);
        }

        @Override
        public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
                throws IOException, SAXException, TikaException {

            String ct = metadata.get(StandardParser.INDEXER_CONTENT_TYPE);
            if (ct != null)
                contentTypes.add(ct);

            String title = metadata.get(TikaCoreProperties.TITLE);
            if (title != null)
                titles.add(title);

            String body = metadata.get(ExtraProperties.MESSAGE_BODY);
            if (body != null)
                messageBodies.add(body);

            String from = metadata.get(ExtraProperties.COMMUNICATION_FROM);
            if (from != null)
                messageFroms.add(from);

            String to = metadata.get(ExtraProperties.COMMUNICATION_TO);
            if (to != null)
                messageTos.add(to);

            String[] parts = metadata.getValues(ExtraProperties.CONVERSATION_PARTICIPANTS);
            if (parts != null)
                for (String p : parts) participants.add(p);

            String date = metadata.get(ExtraProperties.COMMUNICATION_DATE);
            if (date != null)
                messageDates.add(date);

            String uat = metadata.get(ExtraProperties.USER_ACCOUNT_TYPE);
            // Messages and calls only: contact and account items carry the service name too
            if (uat != null && ct != null && (ct.startsWith("message/") || ct.startsWith("call/")))
                userAccountTypes.add(uat);

            // The id of a group conversation is its Signal group id
            if ("Group".equals(metadata.get(ExtraProperties.CONVERSATION_TYPE)))
                groupIds.add(metadata.get(ExtraProperties.CONVERSATION_ID));

            if ("application/x-signal-chat".equals(ct))
                chats.add(metadata);
            else if (ct != null && (ct.startsWith("message/") || ct.startsWith("call/")))
                communications.add(metadata);

            String[] linked = metadata.getValues(ExtraProperties.LINKED_ITEMS);
            if (linked != null)
                for (String l : linked) linkedItems.add(l);

            String[] shared = metadata.getValues(ExtraProperties.SHARED_HASHES);
            if (shared != null)
                for (String h : shared) sharedHashes.add(h);

            if ("application/x-signal-chat".equals(ct))
                chatHtml.add(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            else if (ct == null && Boolean.parseBoolean(metadata.get(ExtraProperties.DECODED_DATA)))
                decoded.put(metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY), stream.readAllBytes());
        }
    }
}
