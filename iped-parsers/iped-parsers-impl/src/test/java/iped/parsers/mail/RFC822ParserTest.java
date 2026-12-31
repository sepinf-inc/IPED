package iped.parsers.mail;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.DublinCore;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.junit.Test;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import iped.content.TikaManager;
import iped.properties.ExtraProperties;
import junit.framework.TestCase;

public class RFC822ParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TikaManager.initializeTikaConfig(false, false);
    }

    @Test
    public void testSimple() throws IOException, SAXException, TikaException {
        RFC822Parser parser = new RFC822Parser();
        Metadata metadata = spy(new Metadata());
        ContentHandler handler = spy(new DefaultHandler());
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_rfc822")) {
            parser.parse(stream, handler, metadata, context);

            verify(handler).startDocument();
            verify(handler, never()).startElement(eq(XHTMLContentHandler.XHTML), eq("div"), eq("div"),
                    any(Attributes.class));
            verify(handler, never()).endElement(XHTMLContentHandler.XHTML, "div", "div");
            verify(handler).endDocument();
            assertEquals("Guilherme Andreuce <guilhermeandreuce@gmail.com>", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("[Test] Commented: Testing RFC822 parsing", metadata.get(ExtraProperties.MESSAGE_SUBJECT));
            assertEquals(
                    "[ https://test.test.org/test/test/test-test?page=com.test.test.test.test.test:test-test&"
                            + "test=test#test ] Guilherme Andreuce com(...)",
                    metadata.get(ExtraProperties.MESSAGE_BODY));
            assertEquals("2021-04-12T08:25:34Z", metadata.get(ExtraProperties.MESSAGE_DATE));
            assertEquals("Guilherme Andreuce <guilhermeandreuce@gmail.com>", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("test@test.pf.gov", metadata.get(Message.MESSAGE_TO));
            assertEquals("0", metadata.get(ExtraProperties.MESSAGE_ATTACHMENT_COUNT));
            assertEquals(null, metadata.get(ExtraProperties.MESSAGE_IS_ATTACHMENT));
        }

    }

    @Test
    public void testMultipart() throws IOException, SAXException, TikaException {
        RFC822Parser parser = new RFC822Parser();
        Metadata metadata = new Metadata();
        ContentHandler handler = mock(XHTMLContentHandler.class);
        try (TikaInputStream stream = getStream("test-files/test_rfc822Multipart")) {
            parser.parse(stream, handler, metadata, new ParseContext());
            verify(handler).startDocument();
            verify(handler).endDocument();
        }
        try (TikaInputStream stream = getStream("test-files/test_rfc822Multipart")) {

            // repeat, this time looking at content
            parser = new RFC822Parser();
            metadata = new Metadata();
            handler = new BodyContentHandler();
            parser.parse(stream, handler, metadata, new ParseContext());

            // tests correct decoding of quoted printable text, including UTF-8 bytes into
            // Unicode
            String hts = handler.toString();
            assertTrue(hts.contains("logo.gif"));
            assertEquals("DigitalPebble <julien@digitalpebble.com>", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("This is a test for parsing multi-part mails. "
                    + "With some funky HTML code an a picture attached. " + "Text specific to body 1. -- ** *(...)",
                    metadata.get(ExtraProperties.MESSAGE_BODY));
            assertEquals(null, metadata.get(ExtraProperties.MESSAGE_IS_ATTACHMENT));
            assertEquals("lists.digitalpebble@gmail.com", metadata.get(Message.MESSAGE_TO));
            assertEquals("1", metadata.get(ExtraProperties.MESSAGE_ATTACHMENT_COUNT));
            assertEquals("Test Multi Part Message", metadata.get(TikaCoreProperties.TITLE));
        }

    }

    @Test
    public void testQuotedPrintable() throws IOException, SAXException, TikaException {
        RFC822Parser parser = new RFC822Parser();
        Metadata metadata = new Metadata();
        ParseContext context = new ParseContext();
        ContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = getStream("test-files/test_rfc822Quoted")) {
            parser.parse(stream, handler, metadata, context);

            // tests correct decoding of quoted printable text, including UTF-8 bytes into
            // Unicode
            assertEquals("Another Person <another.person@another-example.com>",
                    metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("Düsseldorf has non-ascii. Lines can be split like this. Spaces at the end of a line \r\n"
                    + "must be encoded.", metadata.get(ExtraProperties.MESSAGE_BODY));
            assertEquals(null, metadata.get(ExtraProperties.MESSAGE_IS_ATTACHMENT));
            assertEquals("A. Person <a.person@example.com>", metadata.get(Message.MESSAGE_TO));
            assertEquals("0", metadata.get(ExtraProperties.MESSAGE_ATTACHMENT_COUNT));
            assertEquals("Sample with Quoted Printable Text", metadata.get(TikaCoreProperties.TITLE));
        }

    }

    @Test
    public void testBase64() throws IOException, SAXException, TikaException {
        RFC822Parser parser = new RFC822Parser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = getStream("test-files/test_rfc822Base64")) {
            parser.parse(stream, handler, metadata, new ParseContext());
            // tests correct decoding of base64 text, including ISO-8859-1 bytes into
            // Unicode
            String metadataMsgBody = metadata.get(ExtraProperties.MESSAGE_BODY).toString();
            assertTrue(metadataMsgBody.contains("Here is some text, with international characters, voil\u00E0!"));
        }

    }

    @Test
    public void testI18NHeaders() throws IOException, SAXException, TikaException {
        RFC822Parser parser = new RFC822Parser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = getStream("test-files/test_rfc822I18NHeaders")) {
            parser.parse(stream, handler, metadata, new ParseContext());
            assertEquals("Keld J\u00F8rn Simonsen <keld@dkuug.dk>", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("If you can read this you understand the example.",
                    metadata.get(ExtraProperties.MESSAGE_SUBJECT));
        }
    }

    @Test
    public void testUnusualFromAddress() throws Exception {
        RFC822Parser parser = new RFC822Parser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = getStream("test-files/test_rfc822OddFrom")) {
            parser.parse(stream, handler, metadata, new ParseContext());
            assertEquals("Saved by Windows Internet Explorer 7", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("Air Permit Programs | Air & Radiation | US EPA", metadata.get(TikaCoreProperties.TITLE));
            assertEquals("Air Permit Programs | Air & Radiation | US EPA",
                    metadata.get(ExtraProperties.MESSAGE_SUBJECT));
        }
    }

    @Test
    public void testSomeMissingHeaders() throws Exception {
        RFC822Parser parser = new RFC822Parser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = getStream("test-files/test_rfc822LimitedHeaders")) {
            parser.parse(stream, handler, metadata, new ParseContext());
            assertEquals(true, metadata.isMultiValued(TikaCoreProperties.CREATOR));
            assertEquals("xyz", metadata.getValues(TikaCoreProperties.CREATOR)[0]);
            assertEquals("abc", metadata.getValues(TikaCoreProperties.CREATOR)[1]);
            assertEquals(true, metadata.isMultiValued(Message.MESSAGE_FROM));
            assertEquals("xyz", metadata.getValues(Message.MESSAGE_FROM)[0]);
            assertEquals("abc", metadata.getValues(Message.MESSAGE_FROM)[1]);
            assertEquals(true, metadata.isMultiValued(Message.MESSAGE_TO));
            assertEquals("abc", metadata.getValues(Message.MESSAGE_TO)[0]);
            assertEquals("def", metadata.getValues(Message.MESSAGE_TO)[1]);
            assertEquals("abcd", metadata.get(DublinCore.TITLE));
            assertEquals("abcd", metadata.get(ExtraProperties.MESSAGE_SUBJECT));
        }
    }

    private static final String EMLX_PLIST = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
            + "<plist version=\"1.0\">\n<dict>\n"
            + "<key>date-received</key><integer>1700000000</integer>\n"
            + "<key>flags</key><integer>8590195713</integer>\n"
            + "<key>original-mailbox</key><string>imap://user@example.com/INBOX</string>\n"
            + "</dict>\n</plist>\n";

    private static Metadata parse(String content, ContentHandler handler) throws Exception {
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = TikaInputStream.get(content.getBytes(StandardCharsets.UTF_8))) {
            new RFC822Parser().parse(stream, handler, metadata, new ParseContext());
        }
        return metadata;
    }

    @Test
    public void testEmlxFraming() throws Exception {
        String message = "From: Sender <sender@example.com>\nTo: other@example.com\nSubject: emlx subject\n"
                + "Date: Tue, 14 Nov 2023 22:13:20 +0000\n\nbody of the message\n";
        int length = message.getBytes(StandardCharsets.UTF_8).length;

        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = parse(length + "\n" + message + EMLX_PLIST, handler);

        assertEquals("emlx subject", metadata.get(ExtraProperties.MESSAGE_SUBJECT));
        assertEquals("Sender <sender@example.com>", metadata.get(Message.MESSAGE_FROM));
        // the property list is not part of the message: its values are metadata
        assertEquals("body of the message", metadata.get(ExtraProperties.MESSAGE_BODY).trim());
        assertEquals("2023-11-14T22:13:20Z", metadata.get(RFC822Parser.EMLX_PREFIX + "date-received"));
        assertEquals("8590195713", metadata.get(RFC822Parser.EMLX_PREFIX + "flags"));
        assertEquals("imap://user@example.com/INBOX", metadata.get(RFC822Parser.EMLX_PREFIX + "original-mailbox"));
    }

    @Test
    public void testEmlxCountThatDoesNotMatch() throws Exception {
        // as in a partial file: only the first line is left out, nothing is cut
        String message = "Subject: emlx subject\n\nbody of the message\n";

        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = parse("5\n" + message + "end of the content\n", handler);

        assertEquals("emlx subject", metadata.get(ExtraProperties.MESSAGE_SUBJECT));
        assertTrue(metadata.get(ExtraProperties.MESSAGE_BODY).contains("body of the message"));
        assertTrue(metadata.get(ExtraProperties.MESSAGE_BODY).contains("end of the content"));
        assertNull(metadata.get(RFC822Parser.EMLX_PREFIX + "date-received"));
    }

    @Test
    public void testMessageStartingWithDigitsIsNotEmlx() throws Exception {
        ContentHandler handler = new BodyContentHandler();
        Metadata metadata = parse("Subject: 123\n\n456\nbody\n", handler);

        assertEquals("123", metadata.get(ExtraProperties.MESSAGE_SUBJECT));
        assertTrue(metadata.get(ExtraProperties.MESSAGE_BODY).contains("456"));
    }

    @Test
    public void testDateNotUnderstoodByMime4j() throws Exception {
        Metadata metadata = parse("Subject: a\nDate: 2012-10-10 10:10:10 UTC\n\nbody\n", new BodyContentHandler());
        assertEquals("2012-10-10T10:10:10Z", metadata.get(ExtraProperties.MESSAGE_DATE));
        assertEquals("2012-10-10 10:10:10 UTC", metadata.get(Message.MESSAGE_RAW_HEADER_PREFIX + "Date"));

        metadata = parse("Subject: a\nDate: not a date at all\n\nbody\n", new BodyContentHandler());
        assertNull(metadata.get(ExtraProperties.MESSAGE_DATE));
        assertEquals("not a date at all", metadata.get(Message.MESSAGE_RAW_HEADER_PREFIX + "Date"));

        // a date that mime4j understands is not kept twice
        metadata = parse("Subject: a\nDate: Tue, 14 Nov 2023 22:13:20 +0000\n\nbody\n", new BodyContentHandler());
        assertEquals("2023-11-14T22:13:20Z", metadata.get(ExtraProperties.MESSAGE_DATE));
        assertNull(metadata.get(Message.MESSAGE_RAW_HEADER_PREFIX + "Date"));
    }

    @Test
    public void testAttachmentDatesOfContentDisposition() throws Exception {
        String message = "From: sender@example.com\nSubject: with attachment\nMIME-Version: 1.0\n"
                + "Content-Type: multipart/mixed; boundary=\"sep\"\n\n"
                + "--sep\nContent-Type: text/plain\n\nbody of the message\n"
                + "--sep\nContent-Type: application/octet-stream\n"
                + "Content-Disposition: attachment; filename=\"with-dates.bin\";\n"
                + " creation-date=\"Wed, 12 Feb 1997 16:29:51 -0500\";\n"
                + " modification-date=\"Thu, 13 Feb 1997 10:00:00 +0000\";\n"
                + " read-date=\"Fri, 14 Feb 1997 11:30:00 +0100\"\n\ncontent one\n"
                + "--sep\nContent-Type: application/octet-stream\n"
                + "Content-Disposition: attachment; filename=\"bad-date.bin\"; creation-date=\"not a date\"\n\ncontent two\n"
                + "--sep--\n";

        List<Metadata> attachments = new ArrayList<>();
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
                    throws SAXException, IOException {
                attachments.add(metadata);
            }
        });
        Metadata metadata = new Metadata();
        try (TikaInputStream stream = TikaInputStream.get(message.getBytes(StandardCharsets.UTF_8))) {
            new RFC822Parser().parse(stream, new DefaultHandler(), metadata, context);
        }

        assertEquals(2, attachments.size());
        Metadata first = attachments.get(0);
        assertEquals("with-dates.bin", first.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertEquals(Date.from(Instant.parse("1997-02-12T21:29:51Z")), first.getDate(TikaCoreProperties.CREATED));
        assertEquals(Date.from(Instant.parse("1997-02-13T10:00:00Z")), first.getDate(TikaCoreProperties.MODIFIED));
        assertEquals(Date.from(Instant.parse("1997-02-14T10:30:00Z")), first.getDate(ExtraProperties.ACCESSED));
        // the dates are of the attachment, not of the message
        assertNull(metadata.get(TikaCoreProperties.CREATED));

        Metadata second = attachments.get(1);
        assertEquals("bad-date.bin", second.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        assertNull(second.get(TikaCoreProperties.CREATED));
        assertNull(second.get(TikaCoreProperties.MODIFIED));
    }

}
