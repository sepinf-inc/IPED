package iped.parsers.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.apache.tika.metadata.MachineMetadata;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.parser.executable.UniversalExecutableParser;
import org.junit.BeforeClass;
import org.junit.Test;

import iped.parsers.util.ShippedParserConfig;
import iped.parsers.util.ShippedParserConfig.Result;

/**
 * Checks, with the parser configuration distributed with IPED, that the Mach-O
 * executables of macOS and iOS get the same treatment as the PE and ELF ones:
 * the metadata of the header and the strings of the file.
 */
public class MachOParserConfigTest {

    private static ShippedParserConfig config;
    private static MimeTypes types;

    @BeforeClass
    public static void loadConfig() throws Exception {
        config = ShippedParserConfig.load("iped-multiple-parser", "iped-raw-string-parser");
        types = ShippedParserConfig.loadMimeTypes();
    }

    @Test
    public void testExecutable() throws Exception {
        MediaType type = ShippedParserConfig.detect(types, "/test-files/test_machO");
        assertEquals("application/x-mach-o-executable", type.toString());

        Result result = config.parse("/test-files/test_machO", type);
        assertEquals(MultipleParser.class, result.parser.getClass());
        Metadata metadata = result.metadata;
        assertEquals("x86-64", metadata.get(MachineMetadata.MACHINE_TYPE));
        assertEquals("64", metadata.get(MachineMetadata.ARCHITECTURE_BITS));
        assertEquals("Little", metadata.get(MachineMetadata.ENDIAN));
        // the strings of the file are kept
        assertTrue(result.text, result.text.contains("__PAGEZERO"));
        assertTrue(result.text, result.text.contains("/usr/lib/dyld"));
    }

    /** Every Mach-O type the executable parser of Tika supports is in the EXEParser entry. */
    @Test
    public void testAllMachOTypes() {
        for (String subtype : new String[] { "x-mach-o", "x-mach-o-object", "x-mach-o-executable", "x-mach-o-fvmlib", "x-mach-o-core",
                "x-mach-o-preload", "x-mach-o-dylib", "x-mach-o-dylinker", "x-mach-o-bundle", "x-mach-o-dylib-stub", "x-mach-o-dsym",
                "x-mach-o-kext-bundle" }) {
            assertEquals(subtype, MultipleParser.class, config.getParser(MediaType.application(subtype)).getClass());
        }
    }

    @Test
    public void testUniversalBinary() throws Exception {
        MediaType type = ShippedParserConfig.detect(types, "/test-files/test_machOUniversal");
        assertEquals("application/x-mach-o-universal", type.toString());

        // the code of each architecture is an embedded Mach-O file
        Result result = config.parse("/test-files/test_machOUniversal", type);
        assertEquals(UniversalExecutableParser.class, result.parser.getClass());
        assertEquals(2, result.embedded.size());
        for (byte[] content : result.embeddedContent) {
            // 64 bits little endian Mach-O
            assertEquals((byte) 0xCF, content[0]);
            assertEquals((byte) 0xFA, content[1]);
            assertEquals((byte) 0xED, content[2]);
            assertEquals((byte) 0xFE, content[3]);
        }
    }
}
