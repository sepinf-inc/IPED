package iped.parsers.mail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.content.TikaManager;
import junit.framework.TestCase;

public class MailboxParsersTest extends TestCase {

    private static final String DIVIDER = "From sender@example.com\n";

    private static class MessageTracker implements EmbeddedDocumentExtractor {

        private final List<String> messages = new ArrayList<>();
        private final List<String> envelopes = new ArrayList<>();

        @Override
        public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
            return true;
        }

        @Override
        public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
                throws SAXException, IOException {
            messages.add(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            envelopes.add(metadata.get(MboxParser.ENVELOPE_FROM));
        }
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TikaManager.initializeTikaConfig(false, false);
    }

    private static List<String> getMessages(Parser parser, String mailbox) throws IOException, SAXException, TikaException {
        return parse(parser, mailbox).messages;
    }

    private static MessageTracker parse(Parser parser, String mailbox) throws IOException, SAXException, TikaException {
        MessageTracker tracker = new MessageTracker();
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, tracker);
        try (TikaInputStream stream = TikaInputStream.get(mailbox.getBytes(StandardCharsets.UTF_8))) {
            parser.parse(stream, new BodyContentHandler(), new Metadata(), context);
        }
        return tracker;
    }

    @Test
    public void testBytesNotDefinedInWindows1252() throws IOException, SAXException, TikaException {
        // in UTF-8, these letters end with the 5 bytes not defined in windows-1252
        String message = "Subject: ÁÍÏÐÝ\n\nÁÍÏÐÝ\n";
        List<String> expected = Collections.singletonList(message);

        assertEquals(expected, getMessages(new MboxParser(), DIVIDER + message));
        assertEquals(expected, getMessages(new IncrediMailParser(), message));
    }

    @Test
    public void testIncrediMailSplit() throws IOException, SAXException, TikaException {
        String first = "Subject: first\n\n<html>\n</html>\n";
        String second = "--boundary--\nDelivered-To: a@example.com\nSubject: second\n\nbody\n--inner--\n";
        String third = "--outer--\nMessage-Id: <1@example.com>\nSubject: third\n\nbody\n";

        assertEquals(Arrays.asList(first, second, third), getMessages(new IncrediMailParser(), first + second + third));
    }

    @Test
    public void testMboxEndingWithDivider() throws IOException, SAXException, TikaException {
        String message = "Subject: only message\n\nbody\n";

        assertEquals(Collections.singletonList(message), getMessages(new MboxParser(), DIVIDER + message + DIVIDER));
    }

    @Test
    public void testEmptyMbox() throws IOException, SAXException, TikaException {
        assertEquals(Collections.emptyList(), getMessages(new MboxParser(), ""));
    }

    @Test
    public void testMboxEnvelopeLine() throws IOException, SAXException, TikaException {
        String first = "Subject: first\n\nbody\n";
        String second = "Subject: second\n\nbody\n";
        String mailbox = first + "From other@example.com Mon Jan  5 10:00:00 2026\n" + second;

        MessageTracker tracker = parse(new MboxParser(), mailbox);
        assertEquals(Arrays.asList(first, second), tracker.messages);
        // the first message has no line before it
        assertEquals(Arrays.asList(null, "other@example.com Mon Jan  5 10:00:00 2026"), tracker.envelopes);
    }

    @Test
    public void testMboxMessageAboveTheSizeLimit() throws IOException, SAXException, TikaException {
        StringBuilder message = new StringBuilder("Subject: big\n\n");
        for (int i = 0; i < 50; i++) {
            message.append("line ").append(i).append('\n');
        }
        String next = "Subject: next\n\nbody\n";

        int maxSize = MboxParser.MAIL_MAX_SIZE;
        MboxParser.MAIL_MAX_SIZE = 100;
        List<String> messages;
        try {
            messages = getMessages(new MboxParser(), DIVIDER + message + DIVIDER + next);
        } finally {
            MboxParser.MAIL_MAX_SIZE = maxSize;
        }
        // the big message is split in items, without losing any line
        assertTrue(messages.size() > 2);
        assertEquals(next, messages.get(messages.size() - 1));
        assertEquals(message.toString(), String.join("", messages.subList(0, messages.size() - 1)));
    }
}
