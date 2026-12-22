package iped.engine.tika;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.file.Paths;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypeException;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.mime.MimeTypesFactory;
import org.apache.tika.parser.ParseContext;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The types of the OneNote files with CustomSignatures.xml. IPED keeps only the
 * base type, and application/onenote goes to OneNoteParser: sections and tables
 * of contents must have it, and packages, which are CAB files, must not.
 */
public class OneNoteSignatureTest {

    private static final byte[] SECTION = { (byte) 0xE4, 0x52, 0x5C, 0x7B, (byte) 0x8C, (byte) 0xD8, (byte) 0xA7, 0x4D, (byte) 0xAE,
            (byte) 0xB1, 0x53, 0x78, (byte) 0xD0, 0x29, (byte) 0x96, (byte) 0xD3, 0, 0, 0, 0 };

    private static final byte[] CAB = { 'M', 'S', 'C', 'F', 0, 0, 0, 0, 0x2C, 0, 0, 0, 0, 0, 0, 0 };

    private static MimeTypes types;

    @BeforeClass
    public static void loadSignatures() throws IOException, MimeTypeException {
        types = MimeTypesFactory.create(MimeTypes.class.getResource("tika-mimetypes.xml"),
                Paths.get("../iped-app/resources/config/conf/CustomSignatures.xml").toUri().toURL());
    }

    /** the base type of the detected type, as SignatureTask keeps it */
    private static String detect(byte[] content, String name) throws IOException {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        try (TikaInputStream tis = TikaInputStream.get(content)) {
            return types.detect(tis, metadata, new ParseContext()).getBaseType().toString();
        }
    }

    @Test
    public void testSection() throws IOException {
        assertEquals("application/onenote", detect(SECTION, "notes.one"));
        assertEquals("application/onenote", detect(SECTION, "notes.bin"));
    }

    @Test
    public void testPackage() throws IOException {
        assertEquals("application/x-onenote-package", detect(CAB, "notebook.onepkg"));
        // without the CAB signature, e.g. a file with no content left
        assertEquals("application/x-onenote-package", detect(new byte[16], "notebook.onepkg"));
    }

    @Test
    public void testPackageIsCab() throws IOException {
        MediaType type = MediaType.parse("application/x-onenote-package");
        assertEquals("application/vnd.ms-cab-compressed", types.getMediaTypeRegistry().getSupertype(type).toString());
        assertEquals("application/vnd.ms-cab-compressed", detect(CAB, "files.cab"));
    }
}
