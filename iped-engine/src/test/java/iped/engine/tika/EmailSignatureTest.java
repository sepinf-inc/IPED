package iped.engine.tika;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MimeTypeException;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.mime.MimeTypesFactory;
import org.apache.tika.parser.ParseContext;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The e-mail signature of CustomSignatures.xml: two known headers in a file that
 * starts with any header, as Tika 2 did, without the false positives reported
 * to Tika.
 */
public class EmailSignatureTest {

    private static final String HEADERS = "From: \"Name\" <user@example.com>\n" + "To: <other@example.com>\n"
            + "Subject: test\n" + "Date: Mon, 1 Mar 2010 10:00:00 -0300\n" + "MIME-Version: 1.0\n"
            + "Content-Type: text/html; charset=\"iso-8859-1\"\n" + "X-Mailer: Microsoft Office Outlook 12.0\n\n";

    private static final String BODY = "<html xmlns:v=\"urn:schemas-microsoft-com:vml\">\n<head>\n"
            + "<meta name=Generator content=\"Microsoft Word 12 (filtered medium)\">\n"
            + "</head><body><p>Hello</p></body></html>\n";

    private static MimeTypes types;

    @BeforeClass
    public static void loadSignatures() throws IOException, MimeTypeException {
        types = MimeTypesFactory.create(MimeTypes.class.getResource("tika-mimetypes.xml"),
                Paths.get("../iped-app/resources/config/conf/CustomSignatures.xml").toUri().toURL());
    }

    private static String detect(String content) throws IOException {
        try (TikaInputStream tis = TikaInputStream.get(content.getBytes(StandardCharsets.ISO_8859_1))) {
            return types.detect(tis, new Metadata(), new ParseContext()).toString();
        }
    }

    @Test
    public void testOtherFirstHeader() throws IOException {
        assertEquals("message/rfc822", detect("Return-Receipt-To: \"Name\" <user@example.com>\n" + HEADERS + BODY));
        assertEquals("message/rfc822", detect("Thread-Topic: test\r\n" + HEADERS.replace("\n", "\r\n") + BODY));
        assertEquals("message/rfc822", detect("X-MS-Exchange-Organization-AuthSource: server.example.com\n" + HEADERS + BODY));
    }

    @Test
    public void testKnownFirstHeader() throws IOException {
        assertEquals("message/rfc822", detect(HEADERS + BODY));
    }

    @Test
    public void testTwoKnownHeaders() throws IOException {
        assertEquals("message/rfc822", detect("Disposition-Notification-To: <user@example.com>\nFrom: <user@example.com>\n"
                + "To: <other@example.com>\n\n" + BODY));
    }

    @Test
    public void testBomAndBlankLines() throws IOException {
        assertEquals("message/rfc822", detect("\u00EF\u00BB\u00BFReturn-Receipt-To: <user@example.com>\r\n" + HEADERS + BODY));
        assertEquals("message/rfc822", detect("\r\n\r\nReturn-Receipt-To: <user@example.com>\r\n" + HEADERS + BODY));
    }

    @Test
    public void testHeadersBeyondTheFirstKilobyte() throws IOException {
        StringBuilder received = new StringBuilder("Received: from mx.example.com (mx.example.com [10.0.0.1])\n");
        for (int i = 0; i < 40; i++) {
            received.append("\tby relay").append(i).append(".example.com with ESMTPS id ").append(i).append(";\n");
        }
        assertEquals("message/rfc822", detect(received + "From: <user@example.com>\nTo: <other@example.com>\n\nbody"));
    }

    @Test
    public void testXhtmlBody() throws IOException {
        // long headers, like the ones of iCloud, put the XHTML body in the first 8 KB, where the XHTML signature looks
        StringBuilder longHeader = new StringBuilder("X-ICL-Info: ");
        for (int i = 0; i < 50; i++) {
            longHeader.append("\r\n\tAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        }
        String xhtml = "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.0 Transitional//EN\" \"x.dtd\">\r\n"
                + "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Hello</p></body></html>\r\n";
        assertEquals("message/rfc822", detect("Return-path: <user@example.com>\r\nReceived: from mx.example.com\r\n"
                + longHeader + "\r\n" + HEADERS.replace("\n", "\r\n") + xhtml));
        assertEquals("multipart/related", detect("MIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=\"b\"\r\n"
                + "Subject: page\r\nDate: Mon, 1 Mar 2010 10:00:00 -0300\r\n\r\n--b\r\nContent-Type: text/html\r\n\r\n" + xhtml));
        // XHTML documents keep their type
        assertEquals("application/xhtml+xml", detect("<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Hello</p></body></html>"));
        assertEquals("application/xhtml+xml", detect(xhtml));
    }

    @Test
    public void testNotEmail() throws IOException {
        assertEquals("text/html", detect(BODY));
        // false positives reported to Tika: text quoting an email (TIKA-4153), HTML (TIKA-3710) and PNG (TIKA-3771)
        String quoted = "From: <user@example.com>\nSent: Monday\nTo: <other@example.com>\nSubject: test\n";
        assertEquals("text/plain", detect("Some text here.\nMore text.\n-----Original Message-----\n" + quoted + "Hi\n"));
        assertEquals("text/html", detect("<h2>Title</h2>\n" + quoted + "<p>Hi</p>\n"));
        assertEquals("image/png", detect("\u0089PNG\r\n\u001A\n\0\0\0\rIHDR\nhttp://example.com/\nDate: Mon\nFrom: x\nServer: y\n"));
    }

}
