package iped.parsers.standard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.util.LimitedContentHandler;
import iped.parsers.util.ToCSVContentHandler;
import junit.framework.TestCase;

public class RawStringParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testRawStringUTF8() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf8")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();
            assertTrue(hts.contains("issO é OUTR4 stRin8888 codificada em UTF8"));
            assertTrue(hts.contains("Essa stRin8888G esta´ sendÖOO utilizada n0 P4RSER"));
            assertTrue(hts.contains("do 1P3D para R4W STR1N85...!!111"));
        }

    }

    @Test
    public void testRawStringUTF16() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf16")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();
            assertTrue(hts.contains("issO é + um4 stRin8888 codificada em UTF16!!1!"));
            assertTrue(hts
                    .contains("Essa stRin8888G esta\n sendÖOO utilizada n0 P4RSER do 1P3D para R4W STR1N85...!!111"));
            assertTrue(hts.contains("Essa pa5te está em UTF16."));
        }
    }

    @Test
    public void testRawStringISO88591() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_iso8859-1")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();
            assertTrue(hts.contains("ssO é ÜM4 stRin8888 codificada em ISO8859-1."));
            assertTrue(hts.contains("Essa stRinÝGG888 esta\n sendo utilizada n0 P4RsÈR"));
            assertTrue(hts.contains("do 1P3D para R4W STR1N85...!!111"));
        }
    }

    @Test
    public void testRawStringUTF8ISO() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf8iso88591")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();
            assertTrue(hts.contains("issO é OUTR4 stRin8888 codificada em UTF8."));
            assertTrue(hts.contains("Essa part3 está em UTF8.issO é ÜM4 stRin8888 codificada em ISO8859-1."));
            assertTrue(hts.contains("Essa p4rte está em ISO8859-1"));
        }
    }

    @Test
    public void testRawStringUTF16ISO() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf16iso88591")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();
            assertTrue(hts.contains("Essa p4rte está em ISO8859-1"));
            assertTrue(hts.contains("Essa pa5te está em UTF16."));
        }
    }

    @Test
    public void testRawStringUTF8UTF16() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf8utf16")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();
            assertTrue(hts.contains("Essa part3 está em UTF8.i\nssO"));
            assertTrue(hts.contains("Essa pa5te está em UTF16."));
        }

    }

    @Test
    public void testRawStringUTF16ISOUTF8() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf16iso88591utf8")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();
            assertTrue(hts.contains("Essa p4rte está em ISO8859-1issO"));
            assertTrue(hts.contains("Essa part3 está em UTF8."));
            assertTrue(hts.contains("Essa pa5te está em UTF16."));
        }
    }

    @Test
    public void testRawStringCSV() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        OutputStream outStream = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
            }
        };
        ContentHandler handler = new ToCSVContentHandler(outStream, "UTF-8");
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf16iso88591utf8")) {
            parser.parse(stream, handler, metadata, context);
        }
    }

    @Test
    public void testRawStringLimited() throws IOException, SAXException, TikaException {

        RawStringParser parser = new RawStringParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new LimitedContentHandler(500);
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_utf16iso88591utf8")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();
            assertTrue(hts.contains("Essa p4rte está em ISO8859-1issO"));
            assertTrue(hts.contains("Essa part3 está em UTF8."));
            assertTrue(hts.contains("Essa pa5te está em UTF16."));
        }
    }

    /**
     * Strings extracted from the data with the encodings of the rawStrings option
     * (null: option not set).
     */
    private static String extract(byte[] data, String encodings) throws IOException, SAXException, TikaException {
        return extract(data, encodings, false);
    }

    private static String extract(byte[] data, String encodings, boolean filterRandomBytes)
            throws IOException, SAXException, TikaException {
        RawStringOptions options = encodings == null ? null
                : new RawStringOptions(RawStringOptions.DEFAULT_MIN_STRING_SIZE, encodings);
        return extract(data, options, filterRandomBytes);
    }

    /** Strings extracted with the given options in the context (null: no options). */
    private static String extract(byte[] data, RawStringOptions options, boolean filterRandomBytes)
            throws IOException, SAXException, TikaException {
        ParseContext context = new ParseContext();
        if (options != null) {
            context.set(RawStringOptions.class, options);
        }
        ContentHandler handler = new BodyContentHandler(-1);
        new RawStringParser(filterRandomBytes).parse(TikaInputStream.get(data), handler, new Metadata(), context);
        return handler.toString();
    }

    /** Binary data between strings: controls, zeros and bytes that are not text. */
    private static byte[] binary(Random random, int length) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (random.nextBoolean() ? random.nextInt(8) : 0x80 + random.nextInt(0x40));
        }
        return bytes;
    }

    /** UTF-16 strings are usually ended by U+0000 or padded: zeros and 0xFF. */
    private static byte[] padding(Random random, int length) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (random.nextBoolean() ? 0 : 0xFF);
        }
        return bytes;
    }

    private static byte[] embed(Random random, String[] strings, Charset charset) throws IOException {
        boolean utf16 = charset.name().startsWith("UTF-16");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String s : strings) {
            // odd and even offsets
            int length = 15 + random.nextInt(10);
            out.write(utf16 ? padding(random, length) : binary(random, length));
            out.write(s.getBytes(charset));
        }
        out.write(utf16 ? padding(random, 16) : binary(random, 16));
        return out.toByteArray();
    }

    private static final String[] NON_LATIN = { "Привет, как дела?", "שלום עולם", "مرحبا بالعالم",
            "Γειά σου κόσμε", "नमस्ते दुनिया", "สวัสดีชาวโลก", "안녕하세요 세계 여러분", "これは日本語のテキストです。",
            "这是一个中文的测试，我们的时间", "Zażółć gęślą jaźń", "Tiếng Việt có dấu", "Kazakh: Қазақ тілі" };

    @Test
    public void testRawStringNonLatinUTF8() throws IOException, SAXException, TikaException {
        String text = extract(embed(new Random(1), NON_LATIN, StandardCharsets.UTF_8), RawStringParser.ALL);
        for (String s : NON_LATIN) {
            assertTrue(s, text.contains(s));
        }
    }

    @Test
    public void testRawStringNonLatinUTF16LE() throws IOException, SAXException, TikaException {
        String text = extract(embed(new Random(2), NON_LATIN, StandardCharsets.UTF_16LE), RawStringParser.ALL);
        for (String s : NON_LATIN) {
            assertTrue(s, text.contains(s));
        }
    }

    @Test
    public void testRawStringNonLatinUTF16BE() throws IOException, SAXException, TikaException {
        String text = extract(embed(new Random(3), NON_LATIN, StandardCharsets.UTF_16BE), RawStringParser.ALL);
        for (String s : NON_LATIN) {
            assertTrue(s, text.contains(s));
        }
    }

    @Test
    public void testRawStringDecomposedAndLigatures() throws IOException, SAXException, TikaException {
        // NFD strings are written in NFC; the ligature is kept, folded by the analyzer
        String[] strings = { "mañana", "libertà per tutti", "inﬁnity" };
        for (Charset charset : new Charset[] { StandardCharsets.UTF_8, StandardCharsets.UTF_16LE }) {
            String text = extract(embed(new Random(4), strings, charset), RawStringParser.ALL);
            assertTrue(charset + ": " + text, text.contains("mañana"));
            assertTrue(charset + ": " + text, text.contains("libertà per tutti"));
            assertTrue(charset + ": " + text, text.contains("inﬁnity"));
        }
    }

    @Test
    public void testRawStringUTF16AtWrongOffset() throws IOException, SAXException, TikaException {
        // Latin-1 UTF-16 read one byte off looks like CJK (U+4800 U+6500 U+6C00...)
        byte[] data = embed(new Random(5), new String[] { "Hello World from UTF-16 text", "Another string here" },
                StandardCharsets.UTF_16LE);
        String text = extract(data, RawStringParser.ALL);
        assertTrue(text, text.contains("Hello World from UTF-16 text"));
        assertTrue(text, text.contains("Another string here"));
        for (char c : text.toCharArray()) {
            assertTrue(text, c < 0x100);
        }
    }

    @Test
    public void testRawStringRandomData() throws IOException, SAXException, TikaException {
        // random bytes are valid UTF-8 or UTF-16 letters by chance: few must be taken as text
        // (random data is usually skipped by RandomFilterInputStream)
        byte[] data = new byte[1 << 20];
        new Random(6).nextBytes(data);
        String text = extract(data, RawStringParser.ALL);
        int nonLatin = 0;
        for (char c : text.toCharArray()) {
            if (c >= 0x250) {
                nonLatin++;
            }
        }
        assertTrue("chars above Latin: " + nonLatin, nonLatin < 5000);
    }

    @Test
    public void testRawStringLatin1ByDefault() throws IOException, SAXException, TikaException {
        // without the option or with "latin1": only ASCII and Latin-1 text, as before the option
        String[] strings = { "Hello World from Latin-1 text", "Ação e coração", "Привет, как дела?",
                "这是一个中文的测试，我们的时间" };
        for (Charset charset : new Charset[] { StandardCharsets.UTF_8, StandardCharsets.UTF_16LE }) {
            byte[] data = embed(new Random(7), strings, charset);
            String text = extract(data, null);
            assertEquals(charset.name(), text, extract(data, RawStringParser.LATIN1));
            assertTrue(charset + ": " + text, text.contains("Hello World from Latin-1 text"));
            assertTrue(charset + ": " + text, text.contains("Ação e coração"));
            for (char c : text.toCharArray()) {
                assertTrue(charset + ": " + text, c < 0x100);
            }
            String all = extract(data, RawStringParser.ALL);
            for (String s : strings) {
                assertTrue(charset + ": " + all, all.contains(s));
            }
        }
    }

    @Test
    public void testRawStringAcrossBufferBoundary() throws IOException, SAXException, TikaException {
        // each string crosses the end of the first 128 KiB buffer of the parser,
        // split inside a character
        int boundary = 128 * 1024;
        String[] strings = { "pneumonoultramicroscopicsilicovolcanoconiosis", "Достопримечательности",
                "中华人民共和国国务院新闻办公室" };
        Charset[] charsets = { StandardCharsets.US_ASCII, StandardCharsets.UTF_8, StandardCharsets.UTF_16LE };
        for (int i = 0; i < strings.length; i++) {
            byte[] bytes = strings[i].getBytes(charsets[i]);
            byte[] data = new byte[3 * boundary];
            System.arraycopy(bytes, 0, data, boundary - bytes.length / 2, bytes.length);
            for (boolean filterRandomBytes : new boolean[] { false, true }) {
                String text = extract(data, RawStringParser.ALL, filterRandomBytes);
                assertTrue(charsets[i] + ", filterRandomBytes=" + filterRandomBytes + ": " + text,
                        text.contains(strings[i]));
            }
        }
    }

    /** Text between other data: 16 zeros, before, the text, after and 16 zeros. */
    private static byte[] between(byte[] before, String text, Charset charset, byte[] after) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[16]);
        out.write(before);
        out.write(text.getBytes(charset));
        out.write(after);
        out.write(new byte[16]);
        return out.toByteArray();
    }

    private static byte[] spaces(int length) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) ' ');
        return bytes;
    }

    private static byte[] asciiText(int length) {
        byte[] text = "The quick brown fox jumps over the lazy dog and keeps running far away. "
                .getBytes(StandardCharsets.US_ASCII);
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = text[i % text.length];
        }
        return bytes;
    }

    /** zeros, spaces or ASCII text */
    private static byte[] fill(String kind, int length) {
        switch (kind) {
            case "zeros":
                return new byte[length];
            case "spaces":
                return spaces(length);
            default:
                return asciiText(length);
        }
    }

    @Test
    public void testRawStringUTF16AfterSingleByteText() throws IOException, SAXException, TikaException {
        // UTF-16 text right after a long run of single byte text, like text files
        // written one after the other in unallocated space: the first byte of
        // UTF-16LE text looks like one more character of the run
        String[] strings = { "Россия и Сибирь", "тест строки текста", "Kazakh: Қазақ тілі", "שלום עולם",
                "مرحبا بالعالم", "τέλος καλό", "สวัสดีชาวโลก", "Zażółć gęślą jaźń", "Tiếng Việt có dấu" };
        for (String s : strings) {
            for (Charset charset : new Charset[] { StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE }) {
                for (int offset = 0; offset < 2; offset++) {
                    for (byte[] after : new byte[][] { new byte[64], spaces(64) }) {
                        byte[] data = between(spaces(64 + offset), s, charset, after);
                        String text = extract(data, RawStringParser.ALL);
                        assertTrue(s + ", " + charset + ", offset " + offset + ": " + text, text.contains(s));
                    }
                }
            }
        }
    }

    @Test
    public void testRawStringUTF16FileAfterPadding() throws IOException, SAXException, TikaException {
        // a UTF-16LE text file in unallocated space, after the space padding of the
        // file before it (NIST CFTT string search data set, FT-SS-07-NoBOM): its first
        // letter was lost and the reading one byte off with the other byte order won,
        // with the first letter of the Cyrillic word moved after it. Inside a buffer of
        // the parser, and at the start of its second buffer, as in the data set
        String file = "TESTFILE: (LIVE-Russia-unalloc-utf-16-le) pond\r\nBrook Bay\r\n"
                + "NoBOM UTF 16 LE ====> Россия 1082 <==== unalloc Island. Creek. SEA BlueCrab Squid! pond\r\n";
        byte[] bytes = file.getBytes(StandardCharsets.UTF_16LE);
        int boundary = 128 * 1024;
        for (int at : new int[] { 4096, boundary }) {
            byte[] data = new byte[2 * boundary];
            Arrays.fill(data, at - 1581, at, (byte) ' ');
            System.arraycopy(bytes, 0, data, at, bytes.length);
            Arrays.fill(data, at + bytes.length, at + bytes.length + 600, (byte) ' ');
            String text = extract(data, RawStringParser.ALL);
            assertTrue(at + ": " + text, text.contains("TESTFILE: (LIVE-Russia-unalloc-utf-16-le) pond"));
            assertTrue(at + ": " + text, text.contains("====> Россия 1082 <===="));
        }
    }

    @Test
    public void testRawStringUTF16ByteOrderNotDecidedByEdges() throws IOException, SAXException, TikaException {
        // the reading one byte off with the other byte order differs from the right one
        // only next to letters of other scripts and at its edges. Here a first unit made
        // of the last byte of the single byte text before gave it more evidence
        Object[][] cases = { { "Привет, как дела?", StandardCharsets.UTF_16LE, "spaces", "text" },
                { "Москва столица", StandardCharsets.UTF_16LE, "spaces", "text" },
                { "สวัสดีชาวโลก", StandardCharsets.UTF_16BE, "spaces", "text" },
                { "NoBOM UTF 16 LE ====> Россия 1082 <==== unalloc", StandardCharsets.UTF_16BE, "spaces", "zeros" },
                { "NoBOM UTF 16 LE ====> Россия 1082 <==== unalloc", StandardCharsets.UTF_16BE, "text", "zeros" } };
        for (Object[] c : cases) {
            String s = (String) c[0];
            for (int offset = 0; offset < 2; offset++) {
                byte[] data = between(fill((String) c[2], 64 + offset), s, (Charset) c[1], fill((String) c[3], 64));
                String text = extract(data, RawStringParser.ALL);
                assertTrue(s + ", " + c[1] + ", " + c[2] + " before, offset " + offset + ": " + text,
                        text.contains(s));
            }
        }
    }

    @Test
    public void testRawStringUTF16CyrillicWordNotReadOneByteOff() throws IOException, SAXException, TikaException {
        // UTF-16LE text with Cyrillic words, padded with spaces or followed by text:
        // read one byte off with the other byte order, it has the same units except
        // next to the Cyrillic words, which then end with an uppercase letter glued to
        // them, and at its edges, which gave it more evidence
        String[][] cases = { { "NoBOM UTF 16 LE ====> Россия 1082 <==== unalloc", "zeros", "spaces" },
                { "NoBOM UTF 16 LE ====> Россия 1082 <==== unalloc", "zeros", "text" },
                { "Сибирь далеко", "spaces", "text" } };
        for (String[] c : cases) {
            for (int offset = 0; offset < 2; offset++) {
                byte[] data = between(fill(c[1], 64 + offset), c[0], StandardCharsets.UTF_16LE, fill(c[2], 64));
                String text = extract(data, RawStringParser.ALL);
                assertTrue(c[0] + ", " + c[1] + " before, " + c[2] + " after, offset " + offset + ": " + text,
                        text.contains(c[0]));
            }
        }
    }

    @Test
    public void testRawStringASCIIWordBeforeUTF16() throws IOException, SAXException, TikaException {
        // a registry key name in ASCII, a zero, a cell size and the UTF-16LE value: the
        // last letter of the name and the zero read as UTF-16BE (U+6500) must not take
        // the letter from the name. With minRawStringSize = 2, the rest of that string
        // is kept
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[16]);
        out.write(new byte[] { 1, 0, 0, 0, 1, 0, 0, 0 });
        out.write("RemoteAssistance-SSDPSrv-In-TCP-Active".getBytes(StandardCharsets.US_ASCII));
        out.write(new byte[] { 0, 0, (byte) 0xE8, (byte) 0xFD, (byte) 0xFF, (byte) 0xFF });
        out.write(("v2.10|Action=Allow|Active=TRUE|Dir=In|Protocol=6|Profile=Domain|Profile=Private|LPort=2869|"
                + "RA4=LocalSubnet|RA6=LocalSubnet|App=%SystemRoot%/system32/svchost.exe|Svc=SSDPSRV|")
                        .getBytes(StandardCharsets.UTF_16LE));
        out.write(new byte[16]);
        String text = extract(out.toByteArray(), new RawStringOptions(2, RawStringParser.ALL), false);
        assertTrue(text, text.contains("RemoteAssistance-SSDPSrv-In-TCP-Active"));
        assertTrue(text, text.contains("Action=Allow|Active=TRUE"));
    }

    /** Strings of 2, 4 and 6 letters between binary data. */
    private static byte[] shortStrings() {
        return new byte[] { 1, 2, 'a', 'b', 0, 1, 2, 'c', 'd', 'e', 'f', 0, 1, 2, 'g', 'h', 'i', 'j', 'k', 'l', 0, 1 };
    }

    @Test
    public void testMinStringSizeOfContext() throws IOException, SAXException, TikaException {
        for (String encodings : new String[] { RawStringParser.LATIN1, RawStringParser.ALL }) {
            String text = extract(shortStrings(), new RawStringOptions(2, encodings), false);
            assertTrue(text, text.contains("ab"));
            assertTrue(text, text.contains("cdef"));

            text = extract(shortStrings(), new RawStringOptions(6, encodings), false);
            assertFalse(text, text.contains("ab"));
            assertFalse(text, text.contains("cdef"));
            assertTrue(text, text.contains("ghijkl"));
        }
    }

    @Test
    public void testDefaultOptionsWithoutContextOptions() throws IOException, SAXException, TikaException {
        // no options in the context: minimum size of 4
        String text = extract(shortStrings(), (RawStringOptions) null, false);
        assertFalse(text, text.contains("ab"));
        assertTrue(text, text.contains("cdef"));
        assertTrue(text, text.contains("ghijkl"));

        // no context at all
        ContentHandler handler = new BodyContentHandler(-1);
        new RawStringParser().parse(TikaInputStream.get(shortStrings()), handler, new Metadata(), null);
        assertEquals(text, handler.toString());

        assertEquals(RawStringOptions.DEFAULT, RawStringOptions.get(null));
        assertEquals(RawStringOptions.DEFAULT, RawStringOptions.get(new ParseContext()));
        assertEquals(4, RawStringOptions.DEFAULT.getMinStringSize());
        assertFalse(RawStringOptions.DEFAULT.isAllEncodings());
        // the values of the configuration
        assertTrue(new RawStringOptions(4, "ALL").isAllEncodings());
        assertFalse(new RawStringOptions(4, RawStringParser.LATIN1).isAllEncodings());
        assertFalse(new RawStringOptions(4, (String) null).isAllEncodings());
    }

    @Test
    public void testRawStringAllSameAsLatin1OnLatin1Text() throws IOException, SAXException, TikaException {
        // the decoders of the other encodings find nothing more in Latin-1 text
        for (String name : new String[] { "test_utf8", "test_utf16", "test_iso8859-1", "test_utf8iso88591",
                "test_utf16iso88591", "test_utf8utf16", "test_utf16iso88591utf8" }) {
            byte[] data;
            try (TikaInputStream stream = getStream("test-files/" + name)) {
                data = stream.readAllBytes();
            }
            assertEquals(name, extract(data, RawStringParser.LATIN1), extract(data, RawStringParser.ALL));
        }
    }

}
