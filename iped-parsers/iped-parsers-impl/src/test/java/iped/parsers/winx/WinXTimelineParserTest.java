package iped.parsers.winx;

import java.io.IOException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import junit.framework.TestCase;

public class WinXTimelineParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testWinXTimelineParser() throws IOException, SAXException, TikaException {

        WinXTimelineParser parser = new WinXTimelineParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler(1 << 20);
        ParseContext context = new ParseContext();
        parser.setExtractEntries(true);
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_activitiesCache.db")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertTrue(hts.contains("WinXTimeline"));
            assertTrue(hts.contains("Entry"));
            assertTrue(hts.contains("2052"));
            assertTrue(hts.contains("44310"));
            assertTrue(hts.contains("24175"));
            assertTrue(hts.contains("Eclipse"));
            assertTrue(hts.contains("UserEngaged - America/Sao_Paulo"));
            assertTrue(hts.contains("App In Use/Focus  (6)"));
            assertTrue(hts.contains("Valve.Steam.Client"));
            assertTrue(hts.contains("C:\\Users\\guilh\\AppData\\Roaming\\Telegram Desktop\\Telegram.exe"));
            assertTrue(hts.contains("System\\cmd.exe"));

        }
    }

}
