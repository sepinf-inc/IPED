package iped.parsers.gdrive;

import java.io.IOException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import junit.framework.TestCase;

public class GDriveSnapshotParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testGDriveSnapshotParsing() throws IOException, SAXException, TikaException {

        GDriveSnapshotParser parser = new GDriveSnapshotParser();
        Metadata metadata = new Metadata();
        metadata.add(HttpHeaders.CONTENT_TYPE, GDriveSnapshotParser.GDRIVE_SNAPSHOT.toString());
        ContentHandler handler = new BodyContentHandler(100000000);
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        parser.setExtractEntries(true);
        try (TikaInputStream stream = getStream("test-files/test_snapshot.db")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("Segurança Computacional CIC"));
            assertTrue(hts.contains("Cheat Engine.lnk"));
            assertTrue(hts.contains("testRFC822_quoted"));
            assertTrue(hts.contains("mockrar5.rar"));
            assertTrue(hts.contains("a4tosticker9.png"));

        }

    }

}
