package iped.engine.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import org.apache.commons.io.IOUtils;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.html.HtmlMapper;
import org.apache.tika.parser.html.IdentityHtmlMapper;
import org.apache.tika.parser.html.JsoupFilter;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import com.dd.plist.BinaryPropertyListWriter;
import com.dd.plist.NSArray;
import com.dd.plist.NSDictionary;
import com.dd.plist.NSString;
import com.dd.plist.UID;

import iped.content.TikaManager;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.ParsingTaskConfig;
import iped.parsers.html.StreamingHtmlParser;
import iped.parsers.plist.NSKeyedArchiverParser;
import iped.parsers.plist.detector.PListDetector;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.HtmlHeadFilter;
import iped.properties.MediaTypes;

public class ParsingReaderTest {

    private static final String HTML = "<html><head><title>titleword</title><style>.headstyle { color: red }</style>"
            + "<script>var headscript = 'a < b';</script><script src=\"lib.js\"></script></head>"
            + "<body><p>first<script type=\"text/javascript\">var bodyscript = 1;</script>second</p>"
            + "<style>.bodystyle { color: red }</style><noscript>noscriptword</noscript><!-- commentword --></body></html>";

    private static final MediaType XHTML_TYPE = MediaType.application("xhtml+xml");
    private static final MediaType REPORT_TYPE = MediaType.application("x-test-html-report");

    @BeforeClass
    public static void setUp() {
        TikaManager.initializeTikaConfig(false, false);
        // like in CustomSignatures.xml: XHTML, and the chats and the other reports
        TikaManager.getMediaTypeRegistry().addSuperType(XHTML_TYPE, MediaType.TEXT_HTML);
        TikaManager.getMediaTypeRegistry().addSuperType(REPORT_TYPE, MediaType.TEXT_HTML);

        // no configuration folder: the default values are used
        ConfigurationManager.createInstance(null).addObject(new ParsingTaskConfig());
    }

    @AfterClass
    public static void tearDown() throws Exception {
        Field singleton = ConfigurationManager.class.getDeclaredField("singleton");
        singleton.setAccessible(true);
        singleton.set(null, null);
    }

    private static String read(String html, MediaType type, long maxDomSize) throws IOException {
        StreamingHtmlParser htmlParser = new StreamingHtmlParser();
        htmlParser.setMaxDomSize(maxDomSize);
        return read(html.getBytes(StandardCharsets.UTF_8), type, htmlParser);
    }

    private static String read(byte[] content, MediaType type, Parser typeParser) throws IOException {
        StandardParser parser = new StandardParser();
        MediaType parserType = MediaTypes.isInstanceOf(type, MediaType.TEXT_HTML) ? MediaType.TEXT_HTML : type;
        parser.setParsers(Collections.singletonMap(parserType, typeParser));
        parser.setPrintMetadata(false);

        // the same of ParsingTask
        ParseContext context = new ParseContext();
        context.set(HtmlMapper.class, IdentityHtmlMapper.INSTANCE);
        context.set(JsoupFilter.class, HtmlHeadFilter.INSTANCE);

        Metadata metadata = new Metadata();
        metadata.set(StandardParser.INDEXER_CONTENT_TYPE, type.toString());
        TikaInputStream tis = TikaInputStream.get(content);
        try (ParsingReader reader = new ParsingReader(parser, tis, metadata, context)) {
            reader.startBackgroundParsing();
            return IOUtils.toString(reader);
        }
    }

    @Test
    public void testScriptsOfHtmlAreRead() throws IOException {
        for (MediaType type : new MediaType[] { MediaType.TEXT_HTML, XHTML_TYPE }) {
            // the whole document in memory, and as a stream
            for (long maxDomSize : new long[] { 1 << 20, 10 }) {
                String text = read(HTML, type, maxDomSize);
                assertTrue(text, text.contains("var headscript = 'a < b';"));
                assertTrue(text, text.contains("var bodyscript = 1;"));
                assertTrue(text, text.contains("noscriptword"));
                // the words around a script are not joined to it
                assertTrue(text, text.matches("(?s).*\\bfirst\\b.*\\bvar bodyscript\\b.*\\bsecond\\b.*"));
                assertFalse(text, text.contains("headstyle"));
                assertFalse(text, text.contains("bodystyle"));
                assertFalse(text, text.contains("commentword"));
            }
        }
    }

    @Test
    public void testScriptsOfReportsAreNotRead() throws IOException {
        for (long maxDomSize : new long[] { 1 << 20, 10 }) {
            String text = read(HTML, REPORT_TYPE, maxDomSize);
            assertTrue(text, text.contains("first"));
            assertTrue(text, text.contains("noscriptword"));
            assertFalse(text, text.contains("headscript"));
            assertFalse(text, text.contains("bodyscript"));
        }
    }

    @Test
    public void testScriptAddedByParserIsNotRead() throws Exception {
        // NSKeyedArchiverParser adds a script of IPED to its output, which is not HTML evidence
        NSDictionary top = new NSDictionary();
        top.put("root", new UID("root", new byte[] { 1 }));
        NSDictionary plist = new NSDictionary();
        plist.put("$archiver", "NSKeyedArchiver");
        plist.put("$version", 100000);
        plist.put("$top", top);
        plist.put("$objects", new NSArray(new NSString("$null"), new NSString("plistword")));

        String text = read(BinaryPropertyListWriter.writeToArray(plist), PListDetector.NSKEYEDARCHIVER_PLIST,
                new NSKeyedArchiverParser());
        assertTrue(text, text.contains("plistword"));
        assertFalse(text, text.contains("querySelector"));
    }

    @Test
    public void testPipeSizeFollowsTheItemSize() {
        assertEquals(8 * 1024, ParsingReader.getPipeSize(0));
        assertEquals(8 * 1024, ParsingReader.getPipeSize(100));
        assertEquals(50000, ParsingReader.getPipeSize(50000));
        assertEquals(128 * 1024, ParsingReader.getPipeSize(Long.MAX_VALUE));
        // unknown size
        assertEquals(128 * 1024, ParsingReader.getPipeSize(-1));
    }
}
