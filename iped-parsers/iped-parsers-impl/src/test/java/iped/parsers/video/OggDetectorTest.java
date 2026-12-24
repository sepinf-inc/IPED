package iped.parsers.video;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.apache.commons.io.IOUtils;
import org.apache.tika.config.loader.TikaJsonConfig;
import org.apache.tika.config.loader.TikaLoader;
import org.apache.tika.detect.CompositeDetector;
import org.apache.tika.detect.Detector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.junit.Test;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

public class OggDetectorTest {

    private static final File PARSER_CONFIG = new File("../../iped-app/resources/config/conf/ParserConfig.json");

    private static byte[] getBytes(String name) throws IOException {
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(name)) {
            return IOUtils.toByteArray(in);
        }
    }

    // A stream that is not a file, as an item in a disk image, which counts the
    // bytes read from it
    private static TikaInputStream getStream(byte[] bytes, long[] read) {
        InputStream counting = new FilterInputStream(new ByteArrayInputStream(bytes)) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                read[0] += Math.max(n, 0);
                return n;
            }
        };
        return TikaInputStream.get(new BufferedInputStream(counting));
    }

    /**
     * Checks that the type of an Ogg file is the one the detector of Tika finds,
     * without a temporary file, and that the stream is read again from its start.
     *
     * @return the bytes read from the stream.
     */
    private static long check(byte[] bytes, String type, Detector detector) throws IOException {
        long[] read = { 0 };
        try (TikaInputStream tis = getStream(bytes, read)) {
            // That one reads the whole stream, copying it to a temporary file above 1 MB
            assertEquals(type, new org.apache.tika.detect.ogg.OggDetector()
                    .detect(tis, new Metadata(), new ParseContext()).toString());
            assertEquals(bytes.length, read[0]);
            assertEquals(bytes.length > 1 << 20, tis.hasFile());
        }
        read[0] = 0;
        try (TikaInputStream tis = getStream(bytes, read)) {
            assertEquals(type, detector.detect(tis, new Metadata(), new ParseContext()).toString());
            assertFalse(tis.hasFile());
            assertArrayEquals(Arrays.copyOf(bytes, 64), IOUtils.toByteArray(tis, 64));
        }
        return read[0];
    }

    @Test
    public void testTypes() throws IOException {
        OggDetector detector = new OggDetector();
        check(getBytes("test-files/test_audioOpus.opus"), "audio/opus", detector);
        check(getBytes("test-files/test_audioVorbis.ogg"), "audio/vorbis", detector);
        // Two audio streams of different kinds
        check(getBytes("test-files/test_audioOpusVorbis.ogg"), "audio/ogg", detector);
        // VP8, which it does not know, and Vorbis
        check(getBytes("test-files/test_videoVp8.ogv"), "application/ogg", detector);
    }

    @Test
    public void testLongFile() throws IOException {
        // A chained file of 2 MB, whose links are all Vorbis
        byte[] link = getBytes("test-files/test_audioVorbis.ogg");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (out.size() < 2 << 20) {
            out.write(link);
        }
        PrintStream err = System.err;
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        long read;
        try {
            System.setErr(new PrintStream(errors, true, StandardCharsets.UTF_8));
            read = check(out.toByteArray(), "audio/vorbis", new OggDetector());
        } finally {
            System.setErr(err);
        }
        // The start, up to 1 MB, and the bytes read again from it
        assertTrue(String.valueOf(read), read <= (1 << 20) + 64);
        // Cut at the end of a page, which the detector does not warn about
        assertEquals("", errors.toString(StandardCharsets.UTF_8));
    }

    @Test
    public void testNotOgg() throws IOException {
        byte[] bytes = "OggT is not an Ogg file".getBytes(StandardCharsets.US_ASCII);
        try (TikaInputStream tis = getStream(bytes, new long[1])) {
            assertEquals(MediaType.OCTET_STREAM,
                    new OggDetector().detect(tis, new Metadata(), new ParseContext()));
            assertArrayEquals(bytes, IOUtils.toByteArray(tis));
        }
        assertEquals(MediaType.OCTET_STREAM, new OggDetector().detect(null, new Metadata(), new ParseContext()));
    }

    /**
     * Checks the detectors of the configuration distributed with IPED,
     * ParserConfig.json: all but the Ogg one of Tika, which this one replaces.
     */
    @Test
    public void testConfiguration() throws Exception {
        ObjectMapper mapper = JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();
        ObjectNode config = mapper.createObjectNode();
        config.set("detectors", mapper.readTree(PARSER_CONFIG).get("detectors"));
        TikaJsonConfig jsonConfig = TikaJsonConfig.load(new ByteArrayInputStream(mapper.writeValueAsBytes(config)));
        Detector detector = TikaLoader.load(jsonConfig, OggDetectorTest.class.getClassLoader()).loadDetectors();

        List<Detector> detectors = ((CompositeDetector) detector).getDetectors();
        assertTrue(detectors.stream().anyMatch(d -> d instanceof OggDetector));
        assertTrue(detectors.stream().anyMatch(d -> d instanceof MP4Detector));
        assertTrue(detectors.stream().anyMatch(d -> d instanceof org.apache.tika.detect.mkv.MatroskaDetector));
        assertFalse(detectors.stream().anyMatch(d -> d instanceof org.apache.tika.detect.ogg.OggDetector));
        check(getBytes("test-files/test_audioOpus.opus"), "audio/opus", detector);
    }
}
