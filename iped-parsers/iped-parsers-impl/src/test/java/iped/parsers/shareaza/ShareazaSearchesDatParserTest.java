package iped.parsers.shareaza;

import java.io.IOException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.ToTextContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import junit.framework.TestCase;

public class ShareazaSearchesDatParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testShareazaSearchesDatParser() throws IOException, SAXException, TikaException {

        ShareazaSearchesDatParser parser = new ShareazaSearchesDatParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new ToTextContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_shareazaSearches.dat")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("http://www.limewire.com/schemas/audio.xsd"));
            assertTrue(hts.contains("Musique Classique Bethoven - Sonate Au Clair De Lune.mp3"));
            assertTrue(hts.contains("90401ec0241f9000edaf53da4ef1b542"));
            assertTrue(hts.contains("Symphony No. 5 In C Minor Opus 67. Bethoven - Paul Mauriat.mp3"));
            assertTrue(hts.contains("ed2kftp://7191240@91.208.184.143:4232/4d29a8f82cfca1f5f987de6f16714a61/4753906/"));
            assertEquals(ShareazaSearchesDatParser.SEARCH_DAT_MIME_TYPE, metadata.get(HttpHeaders.CONTENT_TYPE));

        }

    }

}
