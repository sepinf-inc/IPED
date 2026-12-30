package iped.parsers.database;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.io.IOException;

import org.apache.commons.lang3.SystemUtils;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.util.TestTools;

public class EDBParserTest {

    @BeforeClass
    public static void setUpTool() throws IOException {
        if (SystemUtils.IS_OS_WINDOWS) {
            System.setProperty(EDBParser.TOOL_PATH_PROP, TestTools.dir("esedbexport"));
        }
    }

    @AfterClass
    public static void tearDownTool() throws IOException {
        if (SystemUtils.IS_OS_WINDOWS) {
            System.clearProperty(EDBParser.TOOL_PATH_PROP);
        }
    }

    
    @Test
    public void testEDBParser() throws IOException, SAXException, TikaException {
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, EDBParser.EDB.toString());
        ContentHandler handler = new BodyContentHandler(1 << 20);
        ParseContext context = new ParseContext();
        EDBParser parser = new EDBParser();

        assumeFalse(parser.getSupportedTypes(context).isEmpty());

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/test_EntClientDb.edb"))) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertEquals(EDBParser.EDB.toString(), metadata.get(HttpHeaders.CONTENT_TYPE));
            assertTrue(hts.contains("Sample Video"));
            assertTrue(hts.contains("Title of police video"));
            assertTrue(hts.contains("C:\\Users\\Felipe Costa\\Videos\\samples\\video.mp4"));
            assertTrue(hts.contains("C:\\Users\\Felipe Costa\\Videos\\samples\\ocean_video.mkv"));
            assertTrue(hts.contains("C:\\Users\\Felipe Costa\\Videos\\samples2\\police.mp4"));
            assertTrue(hts.contains("SeriesId"));
            assertTrue(hts.contains("ReleaseDate"));
            assertTrue(hts.contains("idxSeriesIdDateAddedReleaseDate"));
        }
    }

}
