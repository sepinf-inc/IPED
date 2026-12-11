package iped.parsers.video;

import java.io.IOException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Geographic;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.util.ISO6709Converter;
import junit.framework.TestCase;

public class EmptyVideoParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testEmptyVideoParserParsing() throws IOException, SAXException, TikaException {

        EmptyVideoParser parser = new EmptyVideoParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        ISO6709Converter converter = new ISO6709Converter();
        converter.populateLocation(metadata, "+48.8577+002.295/");
        try (TikaInputStream stream = getStream("test-files/test_videoMp4.mp4")) {
            parser.parse(stream, handler, metadata, context);

            assertEquals("+48.8577", metadata.get(Geographic.LATITUDE));
            assertEquals("+002.295", metadata.get(Geographic.LONGITUDE));
        }

    }

}
