package iped.parsers.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.parser.microsoft.activemime.ActiveMimeParser;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.parsers.util.ShippedParserConfig;
import iped.parsers.util.ShippedParserConfig.Result;

/**
 * Checks, with the parser configuration distributed with IPED, that the macros
 * of ActiveMime files are extracted. These are the "editdata.mso" parts that
 * Office writes in documents saved as web page (MHTML) or as XML, with a
 * compressed OLE2 file that holds the VBA project.
 * <p>
 * The test file was built for this test, as no real one with a free license was
 * found: the header of the format followed by the zlib stream of a spreadsheet
 * with macros of the test documents of Tika.
 */
public class ActiveMimeParserConfigTest {

    private static ShippedParserConfig config;
    private static MimeTypes types;

    @BeforeClass
    public static void loadConfig() throws Exception {
        config = ShippedParserConfig.load();
        types = ShippedParserConfig.loadMimeTypes();
    }

    @Test
    public void testMacrosAreExtracted() throws Exception {
        MediaType type = ShippedParserConfig.detect(types, "/test-files/test_activeMime.mso");
        assertEquals("application/x-activemime", type.toString());

        Result result = config.parse("/test-files/test_activeMime.mso", type);
        assertEquals(ActiveMimeParser.class, result.parser.getClass());
        assertEquals(Arrays.asList("Module1", "Sheet1", "Sheet2", "Sheet3", "ThisWorkbook"), sorted(result));
        for (Metadata macro : result.embedded) {
            assertEquals("text/x-vbasic", macro.get(HttpHeaders.CONTENT_TYPE));
            assertEquals(TikaCoreProperties.EmbeddedResourceType.MACRO.toString(), macro.get(TikaCoreProperties.EMBEDDED_RESOURCE_TYPE));
        }
        int module = result.embeddedNames().indexOf("Module1");
        String code = new String(result.embeddedContent.get(module), StandardCharsets.UTF_8);
        assertTrue(code, code.contains("Sub "));
    }

    private static java.util.List<String> sorted(Result result) {
        java.util.List<String> names = result.embeddedNames();
        java.util.Collections.sort(names);
        return names;
    }
}
