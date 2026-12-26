package iped.parsers.ufed;

import static org.hamcrest.CoreMatchers.hasItems;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.data.IItemReader;
import iped.datasource.IDataSource;
import iped.parsers.standard.StandardParser;
import iped.parsers.ufed.handler.InstantMessageHandler;
import iped.parsers.ufed.model.Chat;
import iped.parsers.ufed.model.InstantMessage;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;
import iped.utils.EmptyInputStream;

/**
 * Covers the top-level Tika {@code parse()} entry point: embedded-document
 * counts/metadata, content type per source app, and the ignoreEmptyChats
 * option.
 *
 * <p>
 * Out of scope for this baseline suite: the searcher-integration depth
 * (resolving attachments/shared contacts/quoted messages to actual indexed
 * items and asserting on the resulting LINKED_ITEMS/SHARED_HASHES metadata).
 * The {@link IItemSearcher} mock is stubbed just enough (see
 * {@link #newContextMock()}) so the reference-resolution code path in
 * {@code ChatHandler}/{@code PartyHandler}/{@code AttachmentHandler} runs to
 * completion instead of crashing on Mockito's null defaults, but it always
 * resolves to "no match found" — a real search-integration test is a
 * natural follow-up once this baseline lands.
 */
public class UfedChatParserTest {

    private static class EmbeddedDocTracker implements EmbeddedDocumentExtractor {

        final List<Metadata> docs = new ArrayList<>();

        @Override
        public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
            return true;
        }

        @Override
        public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
                throws SAXException, IOException {
            docs.add(metadata);
        }
    }

    /**
     * A minimally-stubbed IItemReader/IItemSearcher pair: enough that reference
     * -resolution code (e.g. AccountableHandler.createAccountableQuery(), which
     * dereferences item.getDataSource().getUUID()) runs its real query-building
     * logic instead of throwing a NullPointerException on Mockito's unstubbed
     * defaults. The searcher still finds nothing, matching a chat whose
     * referenced items were not indexed/carved.
     */
    private static IItemReader newItemReaderMock() {
        IItemReader item = mock(IItemReader.class);
        IDataSource dataSource = mock(IDataSource.class);
        when(dataSource.getUUID()).thenReturn(UUID.randomUUID().toString());
        when(item.getDataSource()).thenReturn(dataSource);
        return item;
    }

    /**
     * A contact item for {@code Party.setReferencedContact()}. ReferencedAccountable
     * reads its data from the item's metadata, so getMetadata() must not return
     * Mockito's null default.
     */
    private static IItemReader newContactMock() {
        IItemReader contact = mock(IItemReader.class);
        when(contact.getMetadata()).thenReturn(new Metadata());
        return contact;
    }

    private static IItemSearcher newItemSearcherMock() {
        IItemSearcher searcher = mock(IItemSearcher.class);
        when(searcher.escapeQuery(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        return searcher;
    }

    private EmbeddedDocTracker parse(Chat chat) throws IOException, SAXException, TikaException {
        return parse(chat, parser -> {
        });
    }

    private EmbeddedDocTracker parse(Chat chat, Consumer<UfedChatParser> configurer)
            throws IOException, SAXException, TikaException {
        UfedChatParser parser = new UfedChatParser();
        configurer.accept(parser);

        Metadata metadata = new Metadata();
        EmbeddedDocTracker tracker = new EmbeddedDocTracker();
        ParseContext context = new ParseContext();
        context.set(IItemSearcher.class, newItemSearcherMock());
        context.set(IItemReader.class, newItemReaderMock());
        context.set(EmbeddedDocumentExtractor.class, tracker);

        TikaInputStream tikaStream = TikaInputStream.get(new EmptyInputStream());
        tikaStream.setOpenContainer(chat);

        ContentHandler handler = new BodyContentHandler(1 << 20);
        parser.parse(tikaStream, handler, metadata, context);
        return tracker;
    }

    // ── embedded document counts ─────────────────────────────────────────────

    @Test
    public void testExtractsOneChatPreviewMessagesAndActivity() throws Exception {
        Chat chat = UfedChatFixtures.buildSampleChat();
        EmbeddedDocTracker tracker = parse(chat);

        // 1 chat preview HTML + 3 messages + 1 activity log entry (holds for a
        // chat small enough to render in a single HTML fragment; see
        // testActivityLogIsDuplicatedAcrossFragments for the multi-fragment case)
        int expectedTotal = 1 + chat.getMessages().size() + chat.getActivityLog().size();
        assertEquals(expectedTotal, tracker.docs.size());
    }

    @Test
    public void testChatPreviewHasContentTypeForSource() throws Exception {
        Chat chat = UfedChatFixtures.buildSampleChat();
        EmbeddedDocTracker tracker = parse(chat);

        boolean hasWhatsAppPreview = tracker.docs.stream()
                .anyMatch(m -> UfedChatParser.appToMime.get("whatsapp").toString()
                        .equals(m.get(StandardParser.INDEXER_CONTENT_TYPE)));
        assertTrue("Chat preview doc must use the WhatsApp-specific preview media type", hasWhatsAppPreview);
    }

    @Test
    public void testOldBrazilianMobileGetsNinthDigitForm() throws Exception {
        List<String> phones = parseParticipantPhones(UfedChatFixtures.buildChatWithOldMobileParticipant(newContactMock()));

        // the key gathers the phones of all participants, so check only that both forms are there
        assertThat(phones, hasItems("+556188887777", "+5561988887777"));
    }

    @Test
    public void testPhoneComesFromJidWithoutReferencedContact() throws Exception {
        List<String> phones = parseParticipantPhones(UfedChatFixtures.buildChatWithOldMobileParticipant(null));

        // owner, then the old mobile in both forms: the LID is not a phone number
        assertEquals(Arrays.asList("+5511900000000", "+556188887777", "+5561988887777"), phones);
    }

    @Test
    public void testAccountPhoneGetsNinthDigitForm() throws Exception {
        // UFED brings the phone of the WhatsApp account without the "+" prefix
        Metadata accountMetadata = new Metadata();
        accountMetadata.add(ExtraProperties.UFED_META_PREFIX + "PhoneNumber", "556188887777");
        IItemReader account = mock(IItemReader.class);
        when(account.getMetadata()).thenReturn(accountMetadata);

        Chat chat = UfedChatFixtures.buildChatWithOldMobileParticipant(null);
        chat.setReferencedAccount(account);
        EmbeddedDocTracker tracker = parse(chat);

        String previewMime = UfedChatParser.appToMime.get("whatsapp").toString();
        Metadata preview = tracker.docs.stream()
                .filter(m -> previewMime.equals(m.get(StandardParser.INDEXER_CONTENT_TYPE)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Chat preview doc not found"));

        assertEquals(Arrays.asList("556188887777", "5561988887777"), Arrays.asList(preview.getValues(
                ExtraProperties.CONVERSATION_ACCOUNT + ExtraProperties.CONVERSATION_SUFFIX_PHONE)));
    }

    private List<String> parseParticipantPhones(Chat chat) throws Exception {
        EmbeddedDocTracker tracker = parse(chat);

        String previewMime = UfedChatParser.appToMime.get("whatsapp").toString();
        Metadata preview = tracker.docs.stream()
                .filter(m -> previewMime.equals(m.get(StandardParser.INDEXER_CONTENT_TYPE)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Chat preview doc not found"));

        return Arrays.asList(preview.getValues(
                ExtraProperties.CONVERSATION_PARTICIPANTS + ExtraProperties.CONVERSATION_SUFFIX_PHONE));
    }

    @Test
    public void testChatPreviewCarriesVirtualId() throws Exception {
        Chat chat = UfedChatFixtures.buildSampleChat();
        EmbeddedDocTracker tracker = parse(chat);

        boolean hasVirtualId = tracker.docs.stream()
                .anyMatch(m -> UfedChatFixtures.CHAT_ID.equals(m.get(ExtraProperties.ITEM_VIRTUAL_ID)));
        assertTrue("Chat preview doc must carry the chat's virtual id", hasVirtualId);
    }

    @Test
    public void testExtractedMessagesReferenceParentChat() throws Exception {
        Chat chat = UfedChatFixtures.buildSampleChat();
        EmbeddedDocTracker tracker = parse(chat);

        long messagesWithParent = tracker.docs.stream()
                .filter(m -> UfedChatFixtures.CHAT_ID.equals(m.get(ExtraProperties.PARENT_VIRTUAL_ID)))
                .count();
        // messages + activity log entries are both linked to the chat as parent
        assertEquals(chat.getMessages().size() + chat.getActivityLog().size(), messagesWithParent);
    }

    @Test
    public void testActivityLogTitleIsExtracted() throws Exception {
        Chat chat = UfedChatFixtures.buildSampleChat();
        EmbeddedDocTracker tracker = parse(chat);

        // ChatActivityHandler.getTitle() format: "ChatActivity-<Action>-[<id>]"
        boolean hasActivityTitle = tracker.docs.stream()
                .map(m -> m.get(TikaCoreProperties.TITLE))
                .filter(java.util.Objects::nonNull)
                .anyMatch(title -> title.contains("ParticipantJoined") && title.contains(UfedChatFixtures.ACTIVITY_ID));
        assertTrue("Activity log doc title must reference its action and id", hasActivityTitle);
    }

    @Test
    public void testEmptyChatIsIgnoredWhenConfigured() throws Exception {
        Chat chat = new Chat();
        chat.setId("empty-chat");
        chat.setField("Source", Chat.SOURCE_WHATSAPP);

        EmbeddedDocTracker tracker = parse(chat, parser -> parser.setIgnoreEmptyChats(true));

        assertEquals("No embedded docs must be produced for an empty, ignored chat", 0, tracker.docs.size());
    }

    @Test
    public void testActivityLogIsDuplicatedAcrossFragments() throws Exception {
        // KNOWN LIMITATION, not fixed here (out of scope for a test-only PR):
        // UfedChatParser.parse() calls extractActivityLog(chat, ...) once per HTML
        // fragment inside the pagination loop, but that method always iterates the
        // FULL chat.getActivityLog() rather than a per-fragment slice (unlike
        // extractMessages(), which is correctly given a sliced subList). With
        // minChatSplitSize forcing N fragments, each of the chat's activity log
        // entries is emitted N times. This test locks in and documents that
        // observed behavior so a future fix is a deliberate, visible test change
        // rather than a silent one.
        Chat chat = UfedChatFixtures.buildSampleChat();
        int messageCount = chat.getMessages().size();
        EmbeddedDocTracker tracker = parse(chat, parser -> parser.setMinChatSplitSize(1));

        long activityDocs = tracker.docs.stream()
                .map(m -> m.get(TikaCoreProperties.TITLE))
                .filter(java.util.Objects::nonNull)
                .filter(title -> title.contains("ChatActivity"))
                .count();

        assertEquals("Each of the " + messageCount + " message fragments currently re-emits the full activity log",
                messageCount * (long) chat.getActivityLog().size(), activityDocs);
    }

    // ── message metadata ─────────────────────────────────────────────────────
    // Message metadata is filled by InstantMessageHandler when UfedMessageParser
    // parses each message item; UfedChatParser only passes title, content type and
    // parent id to the extractor. So these tests call the handler directly instead
    // of looking at tracker.docs.

    private static Metadata messageMetadata(Chat chat, String messageId) {
        InstantMessage message = chat.getMessages().stream()
                .filter(m -> messageId.equals(m.getId()))
                .findFirst().orElseThrow();
        return new InstantMessageHandler(message, null).createMetadata();
    }

    @Test
    public void testEditedMessageGetsIsEdited() {
        Chat chat = UfedChatFixtures.buildChatWithEditedMessage();
        Metadata meta = messageMetadata(chat, UfedChatFixtures.EDITED_MSG_ID);

        assertEquals("true", meta.get(ExtraProperties.COMMUNICATION_IS_EDITED));
        // UFED provides no edit date
        assertNull(meta.get(ExtraProperties.COMMUNICATION_EDIT_DATE));
    }

    @Test
    public void testNotEditedMessageHasNoIsEdited() {
        Chat chat = UfedChatFixtures.buildChatWithEditedMessage();
        Metadata meta = messageMetadata(chat, UfedChatFixtures.NOT_EDITED_MSG_ID);

        assertNull(meta.get(ExtraProperties.COMMUNICATION_IS_EDITED));
    }
}
