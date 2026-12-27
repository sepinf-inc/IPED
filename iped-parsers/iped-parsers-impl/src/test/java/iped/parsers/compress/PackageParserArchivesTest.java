package iped.parsers.compress;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;

import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream.UnicodeExtraFieldPolicy;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.detect.EncodingResult;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.Zip;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.properties.ExtraProperties;

/**
 * Archives with the features that most often make an entry or its properties
 * be lost: encrypted entries, missing central directory (carved files), data
 * descriptors, names that are not UTF-8 and the several places where a zip
 * keeps the dates of an entry.
 * <p>
 * The files were made with Info-ZIP (the ones with the dates in the Unix extra
 * field and the encrypted entry), 7-Zip (NTFS extra field, AES and the 7z
 * files) and a script (names, data descriptors and truncated files). Their
 * entries were last modified at 2020-01-02T03:04:05Z.
 */
public class PackageParserArchivesTest {

    private static final String MODIFIED = "2020-01-02T03:04:05Z";

    /** What the parser sent to the extractor for one entry. */
    private static class Entry {
        String name;
        String parent;
        boolean folder;
        Metadata metadata;
        String content;

        String get(String key) {
            return metadata.get(key);
        }

        String get(Property property) {
            return metadata.get(property);
        }
    }

    private static class Entries implements EmbeddedDocumentExtractor {

        final List<Entry> list = new ArrayList<>();
        final Metadata metadata = new Metadata();
        Exception exception;

        @Override
        public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
            return true;
        }

        @Override
        public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context, boolean outputHtml)
                throws IOException {
            Entry entry = new Entry();
            entry.name = metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
            entry.parent = metadata.get(ExtraProperties.PARENT_VIRTUAL_ID);
            entry.folder = Boolean.parseBoolean(metadata.get(ExtraProperties.EMBEDDED_FOLDER));
            entry.metadata = metadata;
            try {
                entry.content = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                // content that can not be read, e.g. encrypted
                entry.content = null;
            }
            list.add(entry);
        }

        List<String> names() {
            List<String> names = new ArrayList<>();
            for (Entry entry : list) {
                names.add(entry.name);
            }
            return names;
        }

        Entry get(String name) {
            for (Entry entry : list) {
                if (name.equals(entry.name)) {
                    return entry;
                }
            }
            fail(name + " not found in " + names());
            return null;
        }
    }

    private static byte[] read(String resource) throws IOException {
        try (InputStream in = PackageParserArchivesTest.class.getResourceAsStream("/test-files/" + resource)) {
            assertNotNull(resource, in);
            return in.readAllBytes();
        }
    }

    /** Parses the archive as a stream, as the items that have no file are read. */
    private static Entries parse(String resource) throws Exception {
        return parse(resource, read(resource), false);
    }

    /** Parses the archive from a file, so that the parser can go straight to any part of it. */
    private static Entries parseFile(String resource) throws Exception {
        return parse(resource, read(resource), true);
    }

    /**
     * Parses the archive as a stream of an item whose content can be read at any
     * position, as the items of a case.
     */
    private static Entries parseItem(String name, byte[] content) throws Exception {
        ParseContext context = new ParseContext();
        context.set(IStreamSource.class, new IStreamSource() {
            @Override
            public SeekableInputStream getSeekableInputStream() throws IOException {
                throw new IOException("not expected");
            }

            @Override
            public SeekableByteChannel getSeekableByteChannel() throws IOException {
                return new SeekableInMemoryByteChannel(content);
            }

            @Override
            public File getTempFile() throws IOException {
                throw new IOException("not expected");
            }
        });
        return parse(name, content, false, context);
    }

    private static Entries parse(String name, byte[] content, boolean asFile) throws Exception {
        return parse(name, content, asFile, new ParseContext());
    }

    private static Entries parse(String name, byte[] content, boolean asFile, ParseContext context) throws Exception {
        Entries entries = new Entries();
        entries.metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        context.set(EmbeddedDocumentExtractor.class, entries);
        File file = null;
        try {
            if (asFile) {
                file = File.createTempFile("package-parser-test", ".tmp");
                Files.write(file.toPath(), content);
            }
            try (TikaInputStream stream = asFile ? TikaInputStream.get(file.toPath()) : TikaInputStream.get(new ByteArrayInputStream(content))) {
                new PackageParser().parse(stream, new BodyContentHandler(-1), entries.metadata, context);
            } catch (IOException | TikaException e) {
                entries.exception = e;
            }
        } finally {
            if (file != null) {
                file.delete();
            }
        }
        return entries;
    }

    private static void assertTree(Entries entries) {
        assertEquals(Arrays.asList("a.txt", "dir", "dir/sub", "dir/sub/d.txt", "dir/c.txt", "emptydir"), entries.names());
        assertEquals("alpha content\n", entries.get("a.txt").content);
        assertEquals("charlie content\n", entries.get("dir/c.txt").content);
        assertEquals("delta content\n", entries.get("dir/sub/d.txt").content);
        assertNull(entries.get("a.txt").parent);
        assertNull(entries.get("dir").parent);
        assertEquals("dir", entries.get("dir/c.txt").parent);
        assertEquals("dir", entries.get("dir/sub").parent);
        assertEquals("dir/sub", entries.get("dir/sub/d.txt").parent);
        for (String folder : new String[] { "dir", "dir/sub", "emptydir" }) {
            assertTrue(folder, entries.get(folder).folder);
        }
        assertFalse(entries.get("a.txt").folder);
    }

    @Test
    public void testFoldersAndUnixDates() throws Exception {
        for (Entries entries : new Entries[] { parse("test_zipUnixDates.zip"), parseFile("test_zipUnixDates.zip") }) {
            assertNull(entries.exception);
            assertTree(entries);
            for (Entry entry : entries.list) {
                // the extended timestamp field has the times in UTC
                assertEquals(entry.name, MODIFIED, entry.get(TikaCoreProperties.MODIFIED));
                assertEquals(entry.name, MODIFIED, entry.get(ExtraProperties.ACCESSED));
            }
        }
    }

    /** As a zip carved from unallocated space, cut before the central directory. */
    @Test
    public void testNoCentralDirectory() throws Exception {
        for (Entries entries : new Entries[] { parse("test_zipNoCentralDirectory.zip"), parseFile("test_zipNoCentralDirectory.zip") }) {
            assertNull(entries.exception);
            assertTree(entries);
        }
    }

    /** The entries read before the end of a truncated file are kept. */
    @Test
    public void testTruncated() throws Exception {
        byte[] content = read("test_zipNoCentralDirectory.zip");
        Entries entries = parse("truncated.zip", Arrays.copyOf(content, content.length - 20), false);
        assertEquals(Arrays.asList("a.txt", "dir", "dir/sub", "dir/sub/d.txt", "dir/c.txt"), entries.names());
        assertEquals("delta content\n", entries.get("dir/sub/d.txt").content);
        assertTrue(String.valueOf(entries.exception), entries.exception instanceof IOException);
    }

    /** Names that are not possible for a file are a sign of a false zip signature in carved data. */
    @Test
    public void testCarvedNameChecks() throws Exception {
        assertNull(parse("Carved-1234.zip", zip("name.txt"), false).exception);

        Entries entries = parse("Carved-1234.zip", zip("control\u0007char.txt"), false);
        assertTrue(String.valueOf(entries.exception), entries.exception instanceof TikaException);
        assertTrue(entries.list.isEmpty());

        StringBuilder longName = new StringBuilder();
        while (longName.length() <= 1024) {
            longName.append("0123456789");
        }
        entries = parse("Carved-1234.zip", zip(longName.toString()), false);
        assertTrue(String.valueOf(entries.exception), entries.exception instanceof TikaException);

        // the same names are accepted in a file that was not carved
        assertEquals(1, parse("file.zip", zip("control\u0007char.txt"), false).list.size());
        assertEquals(1, parse("file.zip", zip(longName.toString()), false).list.size());
    }

    private static byte[] zip(String entryName) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(bytes)) {
            out.putArchiveEntry(new ZipArchiveEntry(entryName));
            out.write("content".getBytes(StandardCharsets.UTF_8));
            out.closeArchiveEntry();
        }
        return bytes.toByteArray();
    }

    /**
     * Entries that are not compressed and have their size after the data, as the
     * ones written to a stream: their end can only be known for sure with the
     * central directory.
     */
    @Test
    public void testStoredEntriesWithDataDescriptor() throws Exception {
        for (Entries entries : new Entries[] { parse("test_zipStoredDataDescriptor.zip"), parseFile("test_zipStoredDataDescriptor.zip") }) {
            assertNull(entries.exception);
            assertEquals(Arrays.asList("a.txt", "dir", "dir/c.txt", "b.txt"), entries.names());
            assertEquals("alpha content\n", entries.get("a.txt").content);
            assertEquals("charlie content\n", entries.get("dir/c.txt").content);
            assertEquals("bravo content\n", entries.get("b.txt").content);
            assertEquals("dir", entries.get("dir/c.txt").parent);
        }
    }

    /**
     * The same entries in a file without central directory, as a carved one: the
     * end of each entry is searched for in the data. The last one is not read: the
     * library needs the header that follows a data descriptor to know its format.
     */
    @Test
    public void testStoredEntriesWithDataDescriptorNoCentralDirectory() throws Exception {
        String resource = "test_zipStoredDataDescriptorNoCentralDirectory.zip";
        for (Entries entries : new Entries[] { parse(resource), parseFile(resource), parseItem(resource, read(resource)) }) {
            assertEquals(Arrays.asList("a.txt", "dir", "dir/c.txt", "b.txt"), entries.names());
            assertEquals("alpha content\n", entries.get("a.txt").content);
            assertEquals("charlie content\n", entries.get("dir/c.txt").content);
            assertNull(entries.get("b.txt").content);
            assertTrue(String.valueOf(entries.exception), entries.exception instanceof IOException);
        }
    }

    /** One entry encrypted between two that are not. */
    @Test
    public void testEncryptedEntry() throws Exception {
        for (Entries entries : new Entries[] { parse("test_zipEncryptedEntry.zip"), parseFile("test_zipEncryptedEntry.zip") }) {
            assertTrue(String.valueOf(entries.exception), entries.exception instanceof EncryptedDocumentException);
            assertEquals("alpha content\n", entries.get("a.txt").content);
            // the encrypted entry is listed and the ones after it are read
            assertEquals(Arrays.asList("a.txt", "b.txt", "dir", "dir/c.txt"), entries.names());
            assertNull(entries.get("b.txt").content);
            assertEquals("true", entries.get("b.txt").get(Zip.ENCRYPTED));
            assertEquals("14", entries.get("b.txt").get(HttpHeaders.CONTENT_LENGTH));
            assertEquals(MODIFIED, entries.get("b.txt").get(TikaCoreProperties.MODIFIED));
            assertNull(entries.get("a.txt").get(Zip.ENCRYPTED));
            assertEquals("charlie content\n", entries.get("dir/c.txt").content);
            assertEquals("dir", entries.get("dir/c.txt").parent);
        }
    }

    /** The entries of an encrypted zip are listed, with their names, sizes and dates. */
    @Test
    public void testAesEncrypted() throws Exception {
        for (Entries entries : new Entries[] { parse("test_zipAesEncrypted.zip"), parseFile("test_zipAesEncrypted.zip") }) {
            assertTrue(String.valueOf(entries.exception), entries.exception instanceof EncryptedDocumentException);
            assertEquals(Arrays.asList("a.txt", "b.txt"), entries.names());
            assertEquals("14", entries.get("a.txt").get(HttpHeaders.CONTENT_LENGTH));
            assertNotNull(entries.get("a.txt").get(TikaCoreProperties.MODIFIED));
            assertNull(entries.get("a.txt").content);
            assertEquals("true", entries.get("a.txt").get(Zip.ENCRYPTED));
            assertEquals("true", entries.get("b.txt").get(Zip.ENCRYPTED));
        }
    }

    @Test
    public void testNamesInUtf8() throws Exception {
        for (Entries entries : new Entries[] { parse("test_zipEntryNames.zip"), parseFile("test_zipEntryNames.zip") }) {
            assertNull(entries.exception);
            assertEquals(10, entries.list.size());
            List<String> names = entries.names();
            assertEquals("ascii.txt", names.get(0));
            // with the flag that says the name is UTF-8
            assertEquals("ação_utf8_flag.txt", names.get(2));
            // without the flag, as several tools write them
            assertEquals("ação_utf8_noflag.txt", names.get(3));
            assertEquals("日本語_utf8_noflag.txt", names.get(9));
            // the name of the Unicode path extra field replaces the one of the header
            assertEquals("ação_unicode_extra.txt", names.get(8));
            for (int i = 0; i < 10; i++) {
                assertEquals((i + 1) + "\n", entries.list.get(i).content);
            }
        }
    }

    private static final String[] PORTUGUESE_NAMES = { "relatório.txt", "fotos/coração.jpg", "fotos/São João.jpg", "Temp 25°C.txt", "plain.txt" };
    private static final String[] RUSSIAN_NAMES = { "Документы/отчёт за июнь.xlsx", "привет.txt", "Документы/фото.jpg", "plain.txt" };

    /** A zip whose names are in the given charset, with nothing that tells which it is. */
    private static byte[] zip(String charset, String... names) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(bytes)) {
            out.setEncoding(charset);
            out.setUseLanguageEncodingFlag(false);
            out.setCreateUnicodeExtraFields(UnicodeExtraFieldPolicy.NEVER);
            for (String name : names) {
                out.putArchiveEntry(new ZipArchiveEntry(name));
                out.write("content".getBytes(StandardCharsets.UTF_8));
                out.closeArchiveEntry();
            }
        }
        return bytes.toByteArray();
    }

    /** The context of a processing: Cp850 for the names of zip entries, and a detector that always gives the same answer. */
    private static ParseContext namesContext(String detected) {
        ParseContext context = new ParseContext();
        context.set(ArchiveStreamFactory.class, new ArchiveStreamFactory("Cp850"));
        if (detected != null) {
            context.set(EncodingDetector.class, new EncodingDetector() {
                private static final long serialVersionUID = 1L;

                @Override
                public List<EncodingResult> detect(TikaInputStream stream, Metadata metadata, ParseContext context) throws IOException {
                    return Collections.singletonList(new EncodingResult(Charset.forName(detected), 1f));
                }
            });
        }
        return context;
    }

    private static List<String> files(Entries entries) {
        List<String> names = new ArrayList<>();
        for (Entry entry : entries.list) {
            if (!entry.folder) {
                names.add(entry.name);
            }
        }
        return names;
    }

    /** Names that are not UTF-8 are in the charset of the system that made the zip: Cp850 unless the names tell another. */
    @Test
    public void testNamesInOtherCharsets() throws Exception {
        for (boolean asFile : new boolean[] { false, true }) {
            // the default
            Entries entries = parse("names.zip", zip("Cp850", PORTUGUESE_NAMES), asFile, namesContext(null));
            assertEquals(Arrays.asList(PORTUGUESE_NAMES), files(entries));

            // the detected charset is used when the default one gives names with characters that names do not have
            entries = parse("names.zip", zip("windows-1252", PORTUGUESE_NAMES), asFile, namesContext("windows-1252"));
            assertEquals(Arrays.asList(PORTUGUESE_NAMES), files(entries));
            assertEquals("fotos", entries.get("fotos/São João.jpg").parent);
            assertTrue(entries.get("fotos").folder);

            entries = parse("names.zip", zip("IBM866", RUSSIAN_NAMES), asFile, namesContext("IBM866"));
            assertEquals(Arrays.asList(RUSSIAN_NAMES), files(entries));
            assertEquals("Документы", entries.get("Документы/фото.jpg").parent);

            entries = parse("names.zip", zip("windows-1251", RUSSIAN_NAMES), asFile, namesContext("windows-1251"));
            assertEquals(Arrays.asList(RUSSIAN_NAMES), files(entries));

            entries = parse("names.zip", zip("Shift_JIS", "写真/東京タワーの夜景.jpg", "日本語.txt"), asFile, namesContext("Shift_JIS"));
            assertEquals(Arrays.asList("写真/東京タワーの夜景.jpg", "日本語.txt"), files(entries));

            // a detector is often wrong about a few short names: it does not replace a default that gives good names
            for (String wrong : new String[] { "windows-1252", "IBM852", "IBM866", "Shift_JIS", "UTF-8" }) {
                entries = parse("names.zip", zip("Cp850", PORTUGUESE_NAMES), asFile, namesContext(wrong));
                assertEquals(wrong, Arrays.asList(PORTUGUESE_NAMES), files(entries));
                entries = parse("names.zip", zip("Cp850", "João.vcf"), asFile, namesContext(wrong));
                assertEquals(wrong, Arrays.asList("João.vcf"), files(entries));
            }

            // UTF-8 without the flag is recognized by itself, also among names in another charset
            entries = parse("names.zip", zip("UTF-8", "ação.txt", "日本語.txt"), asFile, namesContext("windows-1252"));
            assertEquals(Arrays.asList("ação.txt", "日本語.txt"), files(entries));
        }
    }

    /**
     * Without the central directory the names are known as the entries are read:
     * the charset is detected when a name shows that the default one is wrong.
     */
    @Test
    public void testNamesInOtherCharsetsNoCentralDirectory() throws Exception {
        RawZip zip = new RawZip(Charset.forName("windows-1252"));
        for (String name : PORTUGUESE_NAMES) {
            zip.addLocal(name, "content");
        }
        Entries entries = parse("Carved-1.zip", zip.build(), false, namesContext("windows-1252"));
        assertNull(entries.exception);
        assertEquals(Arrays.asList(PORTUGUESE_NAMES), files(entries));

        zip = new RawZip(Charset.forName("Cp850"));
        for (String name : PORTUGUESE_NAMES) {
            zip.addLocal(name, "content");
        }
        entries = parse("Carved-1.zip", zip.build(), false, namesContext("windows-1252"));
        assertEquals(Arrays.asList(PORTUGUESE_NAMES), files(entries));
    }

    /** Writes the records of a zip one by one, to make files that the libraries do not write. */
    private static class RawZip {

        private final Charset charset;
        private final ByteArrayOutputStream local = new ByteArrayOutputStream();
        private final ByteArrayOutputStream central = new ByteArrayOutputStream();
        private int centralEntries;

        RawZip(Charset charset) {
            this.charset = charset;
        }

        private static ByteBuffer buffer(int size) {
            return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        }

        private static int crc(byte[] data) {
            CRC32 crc = new CRC32();
            crc.update(data);
            return (int) crc.getValue();
        }

        /** @return the position of the entry in the file */
        int addLocal(String name, String content) {
            int offset = local.size();
            byte[] raw = name.getBytes(charset), data = content.getBytes(StandardCharsets.UTF_8);
            ByteBuffer header = buffer(30).putInt(0x04034b50).putShort((short) 20).putShort((short) 0).putShort((short) 0).putShort((short) 0x1883)
                    .putShort((short) 0x5022).putInt(crc(data)).putInt(data.length).putInt(data.length).putShort((short) raw.length).putShort((short) 0);
            local.writeBytes(header.array());
            local.writeBytes(raw);
            local.writeBytes(data);
            return offset;
        }

        void addCentral(String name, String content, int offset) {
            byte[] raw = name.getBytes(charset), data = content.getBytes(StandardCharsets.UTF_8);
            ByteBuffer header = buffer(46).putInt(0x02014b50).putShort((short) 20).putShort((short) 20).putShort((short) 0).putShort((short) 0)
                    .putShort((short) 0x1883).putShort((short) 0x5022).putInt(crc(data)).putInt(data.length).putInt(data.length).putShort((short) raw.length)
                    .putShort((short) 0).putShort((short) 0).putShort((short) 0).putShort((short) 0).putInt(0).putInt(offset);
            central.writeBytes(header.array());
            central.writeBytes(raw);
            centralEntries++;
        }

        byte[] build() {
            ByteArrayOutputStream zip = new ByteArrayOutputStream();
            zip.writeBytes(local.toByteArray());
            if (centralEntries > 0) {
                zip.writeBytes(central.toByteArray());
                zip.writeBytes(buffer(22).putInt(0x06054b50).putShort((short) 0).putShort((short) 0).putShort((short) centralEntries).putShort((short) centralEntries)
                        .putInt(central.size()).putInt(local.size()).putShort((short) 0).array());
            }
            return zip.toByteArray();
        }
    }

    /**
     * What the two lists of entries of a zip do not agree about is reported in the
     * archive, and no entry is left out: a tool that follows only one of the lists
     * does not show the others.
     */
    @Test
    public void testEntriesOfOneListOnly() throws Exception {
        RawZip zip = new RawZip(StandardCharsets.UTF_8);
        int first = zip.addLocal("first.txt", "first content");
        zip.addLocal("hidden.txt", "hidden content");
        zip.addCentral("first.txt", "first content", first);
        // a second name for the first entry
        zip.addCentral("alias.txt", "first content", first);
        byte[] content = zip.build();

        // without the central directory
        Entries entries = parse("lists.zip", content, false);
        assertNull(entries.exception);
        assertEquals(Arrays.asList("first.txt", "hidden.txt"), entries.names());
        assertNull(entries.metadata.get(Zip.LOCAL_HEADER_ONLY_ENTRIES));

        for (Entries withDirectory : new Entries[] { parse("lists.zip", content, true), parseItem("lists.zip", content) }) {
            assertNull(withDirectory.exception);
            assertEquals(Arrays.asList("first.txt", "hidden.txt", "alias.txt"), withDirectory.names());
            assertEquals("hidden content", withDirectory.get("hidden.txt").content);
            assertEquals("first content", withDirectory.get("alias.txt").content);
            assertEquals(Arrays.asList("hidden.txt"), Arrays.asList(withDirectory.metadata.getValues(Zip.LOCAL_HEADER_ONLY_ENTRIES)));
            assertEquals(Arrays.asList("alias.txt"), Arrays.asList(withDirectory.metadata.getValues(Zip.CENTRAL_DIRECTORY_ONLY_ENTRIES)));
            assertNull(withDirectory.metadata.get(Zip.DUPLICATE_ENTRY_NAMES));
        }

        // a zip as the tools write it has nothing to report
        entries = parseFile("test_zipUnixDates.zip");
        for (Property property : new Property[] { Zip.LOCAL_HEADER_ONLY_ENTRIES, Zip.CENTRAL_DIRECTORY_ONLY_ENTRIES, Zip.DUPLICATE_ENTRY_NAMES }) {
            assertNull(property.getName(), entries.metadata.get(property));
        }
    }

    /** The same entry with one name in its header and another in the central directory is sent once. */
    @Test
    public void testEntryWithTwoNames() throws Exception {
        Entries entries = parseFile("test_zipEntryNames.zip");
        assertEquals(10, entries.list.size());
        assertEquals(Arrays.asList("ação_unicode_extra.txt"), Arrays.asList(entries.metadata.getValues(Zip.LOCAL_HEADER_ONLY_ENTRIES)));
        assertEquals(Arrays.asList("upath_raw.txt"), Arrays.asList(entries.metadata.getValues(Zip.CENTRAL_DIRECTORY_ONLY_ENTRIES)));
    }

    @Test
    public void testDuplicateNames() throws Exception {
        RawZip zip = new RawZip(StandardCharsets.UTF_8);
        zip.addCentral("same.txt", "one", zip.addLocal("same.txt", "one"));
        zip.addCentral("same.txt", "two", zip.addLocal("same.txt", "two"));
        zip.addCentral("other.txt", "three", zip.addLocal("other.txt", "three"));
        for (boolean asFile : new boolean[] { false, true }) {
            Entries entries = parse("duplicates.zip", zip.build(), asFile);
            assertNull(entries.exception);
            assertEquals(Arrays.asList("same.txt", "same.txt", "other.txt"), entries.names());
            assertEquals("one", entries.list.get(0).content);
            assertEquals("two", entries.list.get(1).content);
            assertEquals(Arrays.asList("same.txt"), Arrays.asList(entries.metadata.getValues(Zip.DUPLICATE_ENTRY_NAMES)));
            assertNull(entries.metadata.get(Zip.LOCAL_HEADER_ONLY_ENTRIES));
            assertNull(entries.metadata.get(Zip.CENTRAL_DIRECTORY_ONLY_ENTRIES));
        }
    }

    /**
     * The entries after a damaged header are read with the central directory, which
     * tells where they are.
     */
    @Test
    public void testEntriesAfterDamagedHeader() throws Exception {
        RawZip zip = new RawZip(StandardCharsets.UTF_8);
        zip.addCentral("first.txt", "first content", zip.addLocal("first.txt", "first content"));
        int second = zip.addLocal("second.txt", "second content");
        zip.addCentral("second.txt", "second content", second);
        zip.addCentral("third.txt", "third content", zip.addLocal("third.txt", "third content"));
        byte[] content = zip.build();
        content[second + 2] = 0;

        for (Entries withDirectory : new Entries[] { parse("damaged.zip", content, false), parse("damaged.zip", content, true), parseItem("damaged.zip", content) }) {
            assertEquals(Arrays.asList("first.txt", "second.txt", "third.txt"), withDirectory.names());
            assertEquals("second content", withDirectory.get("second.txt").content);
            assertEquals("third content", withDirectory.get("third.txt").content);
            // the damage is still reported
            assertTrue(withDirectory.exception != null || withDirectory.metadata.get(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING) != null);
        }
    }

    /** What only the central directory has: the comment and the permissions of an entry. */
    @Test
    public void testCentralDirectoryProperties() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(bytes)) {
            ZipArchiveEntry entry = new ZipArchiveEntry("script.sh");
            entry.setComment("the comment of the entry");
            entry.setUnixMode(0100755);
            out.putArchiveEntry(entry);
            out.write("content".getBytes(StandardCharsets.UTF_8));
            out.closeArchiveEntry();
        }
        byte[] content = bytes.toByteArray();
        for (Entries entries : new Entries[] { parse("comment.zip", content, true), parseItem("comment.zip", content) }) {
            assertNull(entries.exception);
            assertEquals("the comment of the entry", entries.get("script.sh").get(Zip.COMMENT));
            assertEquals(String.valueOf(0100755), entries.get("script.sh").get(Zip.UNIX_MODE));
            assertEquals("content", entries.get("script.sh").content);
        }
        // only the stream: the entry is read all the same
        Entries entries = parse("comment.zip", content, false);
        assertEquals("content", entries.get("script.sh").content);
        assertNull(entries.get("script.sh").get(Zip.COMMENT));
    }

    /**
     * 7-Zip writes the dates of the NTFS extra field, in UTC, only in the central
     * directory. Without it, the date of the header is the only one: a local time.
     */
    @Test
    public void testNtfsDates() throws Exception {
        byte[] content = read("test_zipNtfsDates.zip");
        List<String> names = Arrays.asList("a.txt", "dir", "dir/c.txt", "dir/sub", "dir/sub/d.txt", "emptydir");
        for (Entries entries : new Entries[] { parseFile("test_zipNtfsDates.zip"), parseItem("test_zipNtfsDates.zip", content) }) {
            assertNull(entries.exception);
            assertEquals(names, entries.names());
            for (Entry entry : entries.list) {
                assertEquals(entry.name, MODIFIED, entry.get(TikaCoreProperties.MODIFIED));
                assertEquals(entry.name, MODIFIED, entry.get(ExtraProperties.ACCESSED));
                assertNotNull(entry.name, entry.get(TikaCoreProperties.CREATED));
            }
        }
        Entries entries = parse("test_zipNtfsDates.zip");
        assertEquals(names, entries.names());
        assertNotNull(entries.get("a.txt").get(TikaCoreProperties.MODIFIED));
        assertNull(entries.get("a.txt").get(TikaCoreProperties.CREATED));
    }

    /** A folder that has no entry of its own has no dates, and one that comes after its files has its own. */
    @Test
    public void testFolderDates() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(bytes)) {
            for (String name : new String[] { "late/file.txt", "late/", "none/file.txt" }) {
                ZipArchiveEntry entry = new ZipArchiveEntry(name);
                entry.setTime(name.equals("late/") ? 1500000000000L : 1600000000000L);
                out.putArchiveEntry(entry);
                if (!entry.isDirectory()) {
                    out.write("content".getBytes(StandardCharsets.UTF_8));
                }
                out.closeArchiveEntry();
            }
        }
        byte[] content = bytes.toByteArray();
        Entries entries = parse("folders.zip", content, true);
        assertEquals(Arrays.asList("late", "late/file.txt", "none", "none/file.txt"), entries.names());
        assertNotNull(entries.get("late").get(TikaCoreProperties.MODIFIED));
        assertFalse(entries.get("late").get(TikaCoreProperties.MODIFIED).equals(entries.get("late/file.txt").get(TikaCoreProperties.MODIFIED)));
        assertNull(entries.get("none").get(TikaCoreProperties.MODIFIED));
        assertTrue(entries.get("late").folder);

        // without the central directory the folder is created before its entry is read
        entries = parse("folders.zip", content, false);
        assertEquals(Arrays.asList("late", "late/file.txt", "none", "none/file.txt"), entries.names());
        assertNull(entries.get("late").get(TikaCoreProperties.MODIFIED));
    }

    @Test
    public void test7zFoldersAndDates() throws Exception {
        Entries entries = parseFile("test_7zDates.7z");
        assertNull(entries.exception);
        assertEquals(Arrays.asList("dir", "dir/sub", "emptydir", "a.txt", "dir/c.txt", "dir/sub/d.txt"), entries.names());
        assertEquals("delta content\n", entries.get("dir/sub/d.txt").content);
        assertEquals("dir/sub", entries.get("dir/sub/d.txt").parent);
        assertTrue(entries.get("emptydir").folder);
        for (Entry entry : entries.list) {
            assertEquals(entry.name, MODIFIED, entry.get(TikaCoreProperties.MODIFIED));
            assertEquals(entry.name, MODIFIED, entry.get(ExtraProperties.ACCESSED));
            assertNotNull(entry.name, entry.get(TikaCoreProperties.CREATED));
        }
    }

    /** The dates of a 7z entry are optional. */
    @Test
    public void test7zWithoutDates() throws Exception {
        Entries entries = parseFile("test_7zNoModifiedDate.7z");
        assertNull(entries.exception);
        assertEquals(Arrays.asList("dir", "dir/sub", "a.txt", "b.txt", "dir/c.txt", "dir/sub/d.txt"), entries.names());
        assertEquals("delta content\n", entries.get("dir/sub/d.txt").content);
        for (Entry entry : entries.list) {
            assertNull(entry.name, entry.get(TikaCoreProperties.MODIFIED));
            assertNull(entry.name, entry.get(TikaCoreProperties.CREATED));
            assertNull(entry.name, entry.get(ExtraProperties.ACCESSED));
        }
    }
}
