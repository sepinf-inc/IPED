package iped.parsers.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.XMPDM;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.ToXMLContentHandler;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.xml.sax.ContentHandler;

import iped.data.IItemReader;
import iped.io.SeekableInputStream;
import iped.utils.SeekableFileInputStream;

public class MP4ParserTest {

    private static final int MEDIA_DATA = 8 << 20;

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    static byte[] getBytes(String name) throws IOException {
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(name)) {
            return in.readAllBytes();
        }
    }

    private File getFile(byte[] video) throws IOException {
        File file = temporary.newFile();
        Files.write(file.toPath(), video);
        return file;
    }

    /**
     * @return all that the parser extracts: the metadata, the text and the embedded
     *         documents, e.g. the subtitles.
     */
    private static Map<String, String> parse(Parser parser, TikaInputStream stream, Metadata metadata,
            ParseContext context) throws Exception {
        Map<String, String> result = new TreeMap<>();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata embedded, ParseContext parseContext) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream document, ContentHandler handler, Metadata embedded,
                    ParseContext parseContext, boolean outputHtml) throws IOException {
                result.put("embedded " + embedded.get(TikaCoreProperties.RESOURCE_NAME_KEY),
                        new String(document.readAllBytes(), StandardCharsets.UTF_8));
            }
        });
        ToXMLContentHandler handler = new ToXMLContentHandler();
        parser.parse(stream, handler, metadata, context);
        result.put("text", handler.toString());
        for (String name : metadata.names()) {
            result.put("metadata " + name, Arrays.toString(metadata.getValues(name)));
        }
        // Without the stack traces of the errors found in the video
        result.replaceAll((name, value) -> value.replaceAll("\\n\\tat .*", ""));
        return result;
    }

    private static Map<String, String> parse(Parser parser, File file) throws Exception {
        try (TikaInputStream stream = TikaInputStream.get(file.toPath())) {
            Map<String, String> result = parse(parser, stream, new Metadata(), new ParseContext());
            if (parser instanceof MP4Parser) {
                // Not read from the stream given, whose skip reads
                assertEquals(0, stream.getPosition());
            }
            return result;
        }
    }

    private static Map<String, String> parseWithTika(File file) throws Exception {
        return parse(new org.apache.tika.parser.mp4.MP4Parser(), file);
    }

    /**
     * Parses the file as an item that is not a file, e.g. in a disk image.
     *
     * @param read
     *            to receive how many bytes were read from the item.
     */
    private static Map<String, String> parseItem(File file, long[] read) throws Exception {
        Metadata metadata = new Metadata();
        try (CountingStream itemStream = new CountingStream(file);
                TikaInputStream stream = TikaInputStream.get(new CountingStream(file))) {
            IItemReader item = mock(IItemReader.class);
            when(item.getMetadata()).thenReturn(metadata);
            when(item.getSeekableInputStream()).thenReturn(itemStream);
            ParseContext context = new ParseContext();
            context.set(IItemReader.class, item);
            Map<String, String> result = parse(new MP4Parser(), stream, metadata, context);
            assertEquals(0, stream.getPosition());
            assertFalse(stream.hasFile());
            assertEquals(1, itemStream.closed);
            read[0] = itemStream.read;
            return result;
        }
    }

    // Counts the bytes read from a file, and how many times it is closed
    static class CountingStream extends SeekableInputStream {
        private final SeekableFileInputStream in;
        long read;
        int closed;

        CountingStream(File file) throws IOException {
            in = new SeekableFileInputStream(file);
        }

        @Override
        public void seek(long pos) throws IOException {
            in.seek(pos);
        }

        @Override
        public long position() throws IOException {
            return in.position();
        }

        @Override
        public long size() throws IOException {
            return in.size();
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) {
                read++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) {
                read += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            return in.skip(n);
        }

        @Override
        public void close() throws IOException {
            closed++;
            in.close();
        }
    }

    private static String getType(byte[] video, int box) {
        return new String(video, box + 4, 4, StandardCharsets.ISO_8859_1);
    }

    /**
     * @return the video with 8 MB of media data before its index (moov), as
     *         cameras write them, instead of small fragments after it.
     */
    static byte[] withBigMediaData(byte[] video) {
        return withBigMediaData(video, false);
    }

    private static byte[] withBigMediaData(byte[] video, boolean size64) {
        ByteBuffer in = ByteBuffer.wrap(video);
        int ftyp = in.getInt(0);
        int moov = in.getInt(ftyp);
        assertEquals("ftyp", getType(video, 0));
        assertEquals("moov", getType(video, ftyp));
        ByteBuffer out = ByteBuffer.allocate(ftyp + MEDIA_DATA + moov);
        out.put(video, 0, ftyp);
        out.putInt(size64 ? 1 : MEDIA_DATA).put("mdat".getBytes(StandardCharsets.ISO_8859_1));
        if (size64) {
            out.putLong(MEDIA_DATA);
        }
        out.position(ftyp + MEDIA_DATA);
        out.put(video, ftyp, moov);
        return out.array();
    }

    /**
     * @return the video with 8 MB more at the end of its first media data, which
     *         stays where it is, as the index says.
     */
    private static byte[] withLongerMediaData(byte[] video) {
        ByteBuffer in = ByteBuffer.wrap(video);
        int box = 0;
        while (!"mdat".equals(getType(video, box))) {
            box += in.getInt(box);
        }
        int size = in.getInt(box);
        ByteBuffer out = ByteBuffer.allocate(video.length + MEDIA_DATA);
        out.put(video, 0, box + size);
        out.putInt(box, size + MEDIA_DATA);
        out.position(box + size + MEDIA_DATA);
        out.put(video, box + size, video.length - box - size);
        return out.array();
    }

    /**
     * A video with 8 MB of media data, as a file and as an item that is not a file:
     * the same is extracted as by the parser of Tika, reading less than 1 MB.
     */
    private Map<String, String> check(byte[] video) throws Exception {
        File file = getFile(video);
        Map<String, String> expected = parseWithTika(file);
        assertEquals(expected, parse(new MP4Parser(), file));

        long[] read = new long[1];
        Map<String, String> item = parseItem(file, read);
        // Tika looks for subtitles only in files, or in small videos in memory
        expected.keySet().removeIf(key -> key.startsWith("embedded "));
        assertEquals(expected, item);
        assertTrue(read[0] + " of " + video.length, read[0] > 0 && read[0] < 1 << 20);
        return expected;
    }

    @Test
    public void testMediaData() throws Exception {
        byte[] video = getBytes("test-files/test_videoMp4.mp4");
        Map<String, String> result = check(withBigMediaData(video));
        assertEquals("[video/mp4]", result.get("metadata " + HttpHeaders.CONTENT_TYPE));
        assertNotNull(result.get("metadata " + XMPDM.DURATION.getName()));

        // The size of the media data in 64 bits
        assertEquals(result, check(withBigMediaData(video, true)));
    }

    /**
     * The parser of Tika is used as it is for a stream that is neither a file nor
     * the one of the item, as one embedded in it: its metadata is not that of the
     * item, which is not read.
     */
    @Test
    public void testStream() throws Exception {
        byte[] video = withBigMediaData(getBytes("test-files/test_videoMp4.mp4"));
        File file = getFile(video);
        Map<String, String> expected = parseWithTika(file);

        try (TikaInputStream stream = TikaInputStream.get(new ByteArrayInputStream(video))) {
            assertEquals(expected, parse(new MP4Parser(), stream, new Metadata(), new ParseContext()));
        }

        try (CountingStream itemStream = new CountingStream(file);
                TikaInputStream stream = TikaInputStream.get(new ByteArrayInputStream(video))) {
            IItemReader item = mock(IItemReader.class);
            when(item.getMetadata()).thenReturn(new Metadata());
            when(item.getSeekableInputStream()).thenReturn(itemStream);
            ParseContext context = new ParseContext();
            context.set(IItemReader.class, item);
            assertEquals(expected, parse(new MP4Parser(), stream, new Metadata(), context));
            assertEquals(0, itemStream.read);
        }
    }

    /**
     * The subtitles are in the media data, but they are extracted from files, once.
     */
    @Test
    public void testSubtitles() throws Exception {
        byte[] video = getBytes("test-files/test_videoMp4Subtitles.mp4");
        for (byte[] bytes : new byte[][] { video, withLongerMediaData(video) }) {
            File file = getFile(bytes);
            Map<String, String> result = parse(new MP4Parser(), file);
            assertEquals(parseWithTika(file), result);
            String subtitles = null;
            for (String key : result.keySet()) {
                if (key.startsWith("embedded ")) {
                    assertEquals(null, subtitles);
                    subtitles = result.get(key);
                }
            }
            assertNotNull(result.toString(), subtitles);
            assertTrue(subtitles, subtitles.contains("First subtitle, with acentua\u00e7\u00e3o"));
            assertTrue(subtitles, subtitles.contains("Second subtitle"));
        }
        check(withLongerMediaData(video));

        // Turned off in the configuration
        MP4Parser parser = new MP4Parser();
        parser.setExtractSubtitles(false);
        assertFalse(parse(parser, getFile(video)).keySet().stream().anyMatch(key -> key.startsWith("embedded ")));
    }

    /**
     * The small boxes of media data of a fragmented video are read, but only once.
     */
    @Test
    public void testFragments() throws Exception {
        byte[] video = getBytes("test-files/test_videoMp4.mp4");
        File file = getFile(video);
        Map<String, String> expected = parseWithTika(file);
        assertEquals(expected, parse(new MP4Parser(), file));
        long[] read = new long[1];
        assertEquals(expected, parseItem(file, read));
        assertTrue(read[0] + " of " + video.length, read[0] <= video.length);
    }

    /**
     * A video cut in its media data, before its index, or in the index.
     */
    @Test
    public void testCutVideo() throws Exception {
        byte[] video = withBigMediaData(getBytes("test-files/test_videoMp4.mp4"));
        for (int length : new int[] { MEDIA_DATA / 2, video.length - 300 }) {
            Map<String, String> result = check(Arrays.copyOf(video, length));
            assertTrue(result.toString(), result.containsKey("metadata tk:exception:warn"));
        }
        for (int length : new int[] { 0, 4, 20, 40 }) {
            File file = getFile(Arrays.copyOf(video, length));
            Map<String, String> expected = parseWithTika(file);
            assertEquals(expected, parse(new MP4Parser(), file));
            assertEquals(expected, parseItem(file, new long[1]));
        }
    }
}
