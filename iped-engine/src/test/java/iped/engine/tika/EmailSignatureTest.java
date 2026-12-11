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
 * The e-mail signature of CustomSignatures.xml, for messages whose first header
 * is not one of those that Tika knows.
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
    }

    @Test
    public void testKnownFirstHeader() throws IOException {
        assertEquals("message/rfc822", detect(HEADERS + BODY));
    }

    @Test
    public void testNotEmail() throws IOException {
        assertEquals("text/html", detect(BODY));
        assertEquals("text/plain", detect("name: x\nversion: 1\nfrom: a\nto: b\ndate: 2020\n"));
        assertEquals("text/plain", detect("Note: meeting\nFrom: me\nTo: you\nother text\n"));
    }

}
