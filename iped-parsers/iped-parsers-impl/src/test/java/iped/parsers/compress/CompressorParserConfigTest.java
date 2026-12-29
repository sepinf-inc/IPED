package iped.parsers.compress;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipParameters;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.pkg.CompressorParser;
import org.junit.BeforeClass;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import iped.content.TikaManager;

/**
 * Checks what is extracted from compressed files with the parser configuration
 * distributed with IPED (iped-app/resources/config/conf/ParserConfig.json).
 */
public class CompressorParserConfigTest {

    private static final File PARSER_CONFIG = new File("../../iped-app/resources/config/conf/ParserConfig.json");

    private static final byte[] FIRST = randomText(1, 1130);
    private static final byte[] SECOND = randomText(2, 1130);

    private static Parser config;

    @BeforeClass
    public static void loadConfig() throws Exception {
        assertTrue("not found: " + PARSER_CONFIG.getAbsolutePath(), PARSER_CONFIG.isFile());
        ObjectMapper mapper = JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();
        JsonNode json = mapper.readTree(PARSER_CONFIG);
        // the other parsers of IPED are not needed here, and several keep environment-dependent state in static fields
        for (String section : new String[] { "parsers", "encoding-detectors" }) {
            for (Iterator<JsonNode> it = json.get(section).iterator(); it.hasNext();) {
                String name = it.next().fieldNames().next();
                if (name.startsWith("iped-") && !name.equals("iped-compressor-parser")) {
                    it.remove();
                }
            }
        }
        config = TikaManager.loadParsers(new ByteArrayInputStream(mapper.writeValueAsBytes(json)));
    }

    /** a subitem, read in blocks and up to an error, as ExportFileTask does */
    private static class Subitem {
        private Metadata metadata;
        private byte[] content;
        private Exception error;
    }

    private static Subitem extract(Parser parser, String type, String name, byte[] file) throws Exception {
        List<Subitem> subitems = new ArrayList<>();
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context,
                    boolean outputHtml) {
                Subitem subitem = new Subitem();
                subitem.metadata = metadata;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                try {
                    while ((read = stream.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                } catch (IOException e) {
                    subitem.error = e;
                }
                subitem.content = out.toByteArray();
                subitems.add(subitem);
            }
        });
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, type);
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        try (TikaInputStream stream = TikaInputStream.get(new ByteArrayInputStream(file))) {
            parser.parse(stream, new DefaultHandler(), metadata, context);
        }
        assertEquals(1, subitems.size());
        return subitems.get(0);
    }

    private static byte[] extractGzip(byte[]... parts) throws Exception {
        Subitem subitem = extract(config, "application/gzip", "app.log.gz", concat(parts));
        assertNull(subitem.error);
        assertEquals("app.log", subitem.metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        return subitem.content;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static byte[] randomText(long seed, int length) {
        Random random = new Random(seed);
        byte[] text = new byte[length];
        for (int i = 0; i < length; i++) {
            text[i] = (byte) ('a' + random.nextInt(16));
        }
        return text;
    }

    private static byte[] compress(String format, byte[] content) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream compressor = new CompressorStreamFactory().createCompressorOutputStream(format, out)) {
            compressor.write(content);
        }
        return out.toByteArray();
    }

    private static byte[] gzip(byte[] content) throws Exception {
        return compress(CompressorStreamFactory.GZIP, content);
    }

    private static byte[] gzip(byte[] content, String name, Instant date) throws Exception {
        GzipParameters parameters = new GzipParameters();
        parameters.setFileName(name);
        parameters.setModificationInstant(date);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream compressor = new GzipCompressorOutputStream(out, parameters)) {
            compressor.write(content);
        }
        return out.toByteArray();
    }

    @Test
    public void testSingleMember() throws Exception {
        assertArrayEquals(FIRST, extractGzip(gzip(FIRST)));
        assertEquals(0, extractGzip(gzip(new byte[0])).length);
    }

    @Test
    public void testAllMembers() throws Exception {
        assertArrayEquals(concat(FIRST, SECOND), extractGzip(gzip(FIRST), gzip(SECOND)));

        // members around and above the size of the buffers
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        for (int length : new int[] { 1, 8191, 8192, 8193, 200_000, 3, 65536 }) {
            byte[] content = randomText(length, length);
            expected.writeBytes(content);
            file.writeBytes(gzip(content));
        }
        assertArrayEquals(expected.toByteArray(), extractGzip(file.toByteArray()));
    }

    @Test
    public void testEmptyMembers() throws Exception {
        byte[] empty = gzip(new byte[0]);
        assertArrayEquals(concat(FIRST, SECOND), extractGzip(empty, gzip(FIRST), empty, empty, gzip(SECOND), empty));
    }

    @Test
    public void testNameAndDateOfTheFirstMember() throws Exception {
        Instant date = Instant.parse("2020-05-17T10:20:30Z");
        byte[] file = concat(gzip(FIRST, "first.txt", date), gzip(SECOND, "second.txt", date.plusSeconds(3600)));
        Subitem subitem = extract(config, "application/gzip", "app.log.gz", file);
        assertArrayEquals(concat(FIRST, SECOND), subitem.content);
        assertEquals("first.txt", subitem.metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY));
        // the same metadata that Tika gives to the content of the first member
        assertEquals(extract(new CompressorParser(), "application/gzip", "app.log.gz", file).metadata, subitem.metadata);
    }

    @Test
    public void testOtherDataAfterTheMembers() throws Exception {
        byte[] file = concat(gzip(FIRST), gzip(SECOND));
        byte[] expected = concat(FIRST, SECOND);
        for (byte[] tail : new byte[][] { new byte[1], new byte[20_000], "other data".getBytes(StandardCharsets.US_ASCII),
                // parts of the signature and of the header of a member
                { 0x1F }, { 0x1F, (byte) 0x8B }, { 0x1F, (byte) 0x8B, 8, 0, 0 },
                // signature followed by an unknown compression method and by reserved flags
                { 0x1F, (byte) 0x8B, 7, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3 }, { 0x1F, (byte) 0x8B, 8, (byte) 0xE0, 0, 0, 0, 0, 0, 0, 1, 2 } }) {
            assertArrayEquals(Arrays.toString(tail), expected, extractGzip(file, tail));
            assertArrayEquals(Arrays.toString(tail), FIRST, extractGzip(gzip(FIRST), tail));
        }
    }

    @Test
    public void testTruncatedSecondMember() throws Exception {
        byte[] first = gzip(FIRST);
        byte[] second = gzip(SECOND);
        byte[] all = concat(FIRST, SECOND);
        int previous = 0;
        for (int length = 0; length < second.length; length++) {
            byte[] content = extractGzip(first, Arrays.copyOf(second, length));
            assertTrue(content.length >= Math.max(previous, FIRST.length));
            assertArrayEquals(Arrays.copyOf(all, content.length), content);
            previous = content.length;
        }
        // only the end of the member is missing
        assertEquals(all.length, previous);
    }

    @Test
    public void testCorruptSecondMember() throws Exception {
        byte[] second = gzip(SECOND);
        // CRC32 of the content
        second[second.length - 8] ^= 1;
        // the next member is not read, as the end of this one is not reliable
        assertArrayEquals(concat(FIRST, SECOND), extractGzip(gzip(FIRST), second, gzip(FIRST)));
    }

    @Test
    public void testCorruptFirstMember() throws Exception {
        byte[] first = gzip(randomText(3, 100_000));
        byte[] wrongCrc = first.clone();
        wrongCrc[wrongCrc.length - 8] ^= 1;
        byte[] wrongData = first.clone();
        Arrays.fill(wrongData, 30_000, 30_100, (byte) 0xFF);
        byte[] truncated = Arrays.copyOf(first, 30_000);

        for (byte[] file : new byte[][] { concat(wrongCrc, gzip(SECOND)), concat(wrongData, gzip(SECOND)), truncated }) {
            Subitem expected = extract(new CompressorParser(), "application/gzip", "app.log.gz", file);
            Subitem subitem = extract(config, "application/gzip", "app.log.gz", file);
            assertNotNull(subitem.error);
            assertEquals(expected.error.getMessage(), subitem.error.getMessage());
            assertTrue(subitem.content.length > 0);
            assertArrayEquals(expected.content, subitem.content);
        }
    }

    @Test
    public void testTarGz() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(out)) {
            for (byte[] content : new byte[][] { FIRST, SECOND }) {
                TarArchiveEntry entry = new TarArchiveEntry("entry.txt");
                entry.setSize(content.length);
                tar.putArchiveEntry(entry);
                tar.write(content);
                tar.closeArchiveEntry();
            }
        }
        byte[] tar = out.toByteArray();
        // the second member starts in the middle of the first entry
        byte[] file = concat(gzip(Arrays.copyOf(tar, 1000)), gzip(Arrays.copyOfRange(tar, 1000, tar.length)));

        List<byte[]> entries = new ArrayList<>();
        ParseContext context = new ParseContext();
        context.set(Parser.class, new AbstractParser() {
            private boolean isTar = true;

            @Override
            public Set<MediaType> getSupportedTypes(ParseContext context) {
                return Collections.emptySet();
            }

            @Override
            public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
                    throws IOException, SAXException, TikaException {
                if (isTar) {
                    isTar = false;
                    assertEquals("backup.tar", metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY));
                    // the entries must not go to the extractor used to read the gzip
                    assertNull(context.get(EmbeddedDocumentExtractor.class));
                    new PackageParser().parse(stream, handler, metadata, context);
                } else {
                    entries.add(stream.readAllBytes());
                }
            }
        });
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "application/gzip");
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, "backup.tgz");
        try (TikaInputStream stream = TikaInputStream.get(new ByteArrayInputStream(file))) {
            config.parse(stream, new DefaultHandler(), metadata, context);
        }
        assertEquals(2, entries.size());
        assertArrayEquals(FIRST, entries.get(0));
        assertArrayEquals(SECOND, entries.get(1));
    }

    /** the other formats are read as before, also the ones that can have more than one stream */
    @Test
    public void testOtherFormats() throws Exception {
        String[][] formats = { { CompressorStreamFactory.BZIP2, "application/x-bzip2" }, { CompressorStreamFactory.XZ, "application/x-xz" },
                { CompressorStreamFactory.LZMA, "application/x-lzma" }, { CompressorStreamFactory.LZ4_FRAMED, "application/x-lz4" },
                { CompressorStreamFactory.SNAPPY_FRAMED, "application/x-snappy" }, { CompressorStreamFactory.DEFLATE, "application/zlib" } };
        for (String[] format : formats) {
            byte[] stream = compress(format[0], FIRST);
            for (byte[] file : new byte[][] { stream, concat(stream, compress(format[0], SECOND)), concat(stream, new byte[100]) }) {
                Subitem expected = extract(new CompressorParser(), format[1], "app.log", file);
                Subitem subitem = extract(config, format[1], "app.log", file);
                assertArrayEquals(format[0], expected.content, subitem.content);
                assertEquals(format[0], expected.metadata, subitem.metadata);
                assertEquals(format[0], String.valueOf(expected.error), String.valueOf(subitem.error));
            }
        }
    }

    /** the option of Tika still works for the other formats and has no effect in gzip */
    @Test
    public void testDecompressConcatenatedOption() throws Exception {
        String json = "{\"parsers\": [{\"iped-compressor-parser\": {\"decompressConcatenated\": true}}]}";
        Parser parser = TikaManager.loadParsers(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));

        byte[] file = concat(compress(CompressorStreamFactory.BZIP2, FIRST), compress(CompressorStreamFactory.BZIP2, SECOND));
        assertArrayEquals(concat(FIRST, SECOND), extract(parser, "application/x-bzip2", "app.log.bz2", file).content);

        file = concat(gzip(FIRST), gzip(SECOND), new byte[100]);
        Subitem subitem = extract(parser, "application/gzip", "app.log.gz", file);
        assertNull(subitem.error);
        assertArrayEquals(concat(FIRST, SECOND), subitem.content);
    }
}
