package iped.parsers.image;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.apache.tika.metadata.DublinCore;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TIFF;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.junit.BeforeClass;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;

import iped.parsers.misc.MultipleParser;
import iped.parsers.util.ShippedParserConfig;
import iped.parsers.util.ShippedParserConfig.Result;

/**
 * Checks, with the parser configuration distributed with IPED, the image
 * formats that got a metadata parser with Tika 4: Canon CR3, the RAW formats
 * that are not TIFF files (Olympus ORF, Panasonic RW2) and AVIF. As the other
 * images, they must go through the OCR too.
 */
public class RawImageParserConfigTest {

    private static final String OCR_PARSER = "iped-tesseract-ocr-parser";

    private static ShippedParserConfig config;
    private static MimeTypes types;

    @BeforeClass
    public static void loadConfig() throws Exception {
        config = ShippedParserConfig.load("iped-multiple-parser", OCR_PARSER);
        types = ShippedParserConfig.loadMimeTypes();
    }

    private static Result parse(String resource, String expectedType) throws Exception {
        MediaType type = ShippedParserConfig.detect(types, resource);
        assertEquals(expectedType, type.toString());
        Result result = config.parse(resource, type);
        assertEquals(MultipleParser.class, result.parser.getClass());
        return result;
    }

    /** An image type handled by a parser alone would not be read by the OCR. */
    @Test
    public void testOcrIsTheFirstParserOfTheImageTypes() throws Exception {
        int images = 0;
        for (JsonNode entry : ShippedParserConfig.readJson().get("parsers")) {
            JsonNode multiple = entry.get("iped-multiple-parser");
            if (multiple == null || !multiple.has("_mime-include")) {
                continue;
            }
            for (JsonNode type : multiple.get("_mime-include")) {
                if (type.asText().startsWith("image/")) {
                    images++;
                    assertEquals(type.asText(), OCR_PARSER, multiple.get("parsers").get(0).asText());
                }
            }
        }
        assertTrue(images > 0);
    }

    @Test
    public void testCanonCr3() throws Exception {
        Result result = parse("/test-files/test_cr3.cr3", "image/x-canon-cr3");
        Metadata metadata = result.metadata;
        assertEquals("Canon", metadata.get(TIFF.EQUIPMENT_MAKE));
        assertEquals("Canon EOS R7", metadata.get(TIFF.EQUIPMENT_MODEL));
        assertEquals("100", metadata.get(TIFF.ISO_SPEED_RATINGS));
        assertEquals("3", metadata.get("xmp:Rating"));
        // the previews of the camera
        assertEquals(Arrays.asList("image-0.jpg", "thumbnail-0.jpg"), result.embeddedNames());
    }

    @Test
    public void testOlympusOrf() throws Exception {
        Result result = parse("/test-files/test_orf.orf", "image/x-raw-olympus");
        Metadata metadata = result.metadata;
        assertEquals("OLYMPUS CORPORATION", metadata.get(TIFF.EQUIPMENT_MAKE));
        assertEquals("4032", metadata.get(TIFF.IMAGE_WIDTH));
        assertEquals("3024", metadata.get(TIFF.IMAGE_LENGTH));
        assertEquals(Arrays.asList("thumbnail-0.jpg", "image-0.jpg"), result.embeddedNames());
    }

    @Test
    public void testPanasonicRw2() throws Exception {
        Result result = parse("/test-files/test_rw2.rw2", "image/x-raw-panasonic");
        Metadata metadata = result.metadata;
        assertEquals("64", metadata.get(TIFF.IMAGE_WIDTH));
        assertEquals("48", metadata.get(TIFF.IMAGE_LENGTH));
        assertEquals(Arrays.asList("thumbnail-0.jpg"), result.embeddedNames());
    }

    @Test
    public void testAvif() throws Exception {
        Result result = parse("/test-files/test_avif.avif", "image/avif");
        Metadata metadata = result.metadata;
        assertEquals("AVIF XMP Title", metadata.get(DublinCore.TITLE));
        assertEquals("Jane Photographer", metadata.get(DublinCore.CREATOR));
    }
}
