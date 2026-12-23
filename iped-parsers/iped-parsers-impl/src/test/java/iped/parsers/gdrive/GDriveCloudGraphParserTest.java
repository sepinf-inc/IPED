package iped.parsers.gdrive;

import java.io.IOException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import junit.framework.TestCase;

public class GDriveCloudGraphParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testGDriveCloudGraphParsing() throws IOException, SAXException, TikaException {

        GDriveCloudGraphParser parser = new GDriveCloudGraphParser();
        Metadata metadata = new Metadata();
        metadata.add(HttpHeaders.CONTENT_TYPE, GDriveCloudGraphParser.GDRIVE_CLOUD_GRAPH.toString());
        ContentHandler handler = new BodyContentHandler(10000000);
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_cloudGraph.db")) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("Google Drive.lnk"));
            assertTrue(hts.contains("12jDbJlY6dA7uqMuiQAEDOD43QCKz3Ird"));
            assertTrue(hts.contains("testRFC822_quoted"));
            assertTrue(hts.contains("testRFC822-multipart"));
            assertTrue(hts.contains("Md5Checker.exe"));

        }

    }
}
