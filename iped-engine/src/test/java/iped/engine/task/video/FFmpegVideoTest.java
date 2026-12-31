package iped.engine.task.video;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.imageio.ImageIO;

import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.config.VideoThumbsConfig;
import iped.engine.task.video.FFmpegApi.AVFrame;
import iped.utils.ChildProcessArgs;
import iped.utils.ImageUtil;
import iped.utils.SeekableFileInputStream;
import iped.utils.UTF8Properties;

/**
 * Tests the extraction of video frames with the FFmpeg libraries, in this
 * process and in helper processes. The test video is 64x48, 10 frames per
 * second, 4 seconds long, with one color per second (red, lime, blue and
 * white), B-frames and a keyframe at the start of each color. It must be shown
 * rotated by 90 degrees counterclockwise.
 */
public class FFmpegVideoTest {

    private static final int[][] COLORS = { { 255, 0, 0 }, { 0, 255, 0 }, { 0, 0, 255 }, { 255, 255, 255 } };

    private static final int TS_PACKET = 188;

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @BeforeClass
    public static void checkLibs() {
        Assume.assumeTrue("FFmpeg libraries not available", FFmpegLibs.isAvailable());
    }

    @AfterClass
    public static void stopHelpers() {
        FFmpegHelper.shutdown();
    }

    // A name with spaces, quotes and non-ASCII characters, if the platform
    // supports them
    private File getVideo() throws IOException {
        String name = "it's a v\u00eddeo \u65e5\u672c.mp4";
        if (!System.getProperty("os.name").startsWith("Windows") && !ChildProcessArgs.canPassOnCommandLine(name)) {
            name = "it's a video.mp4";
        }
        File video = new File(temporary.getRoot(), name);
        try (InputStream in = getClass().getResourceAsStream("/video/colors.mp4")) {
            Files.copy(in, video.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return video;
    }

    private File getResource(String name) throws IOException {
        File video = new File(temporary.getRoot(), name);
        try (InputStream in = getClass().getResourceAsStream("/video/" + name)) {
            Files.copy(in, video.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return video;
    }

    /**
     * A raw H.264 stream, without timestamps: 64x48, 25 frames per second, 8
     * seconds, one color per second with a keyframe at its start, B-frames.
     */
    private File getRawVideo() throws IOException {
        return getResource("colors.264");
    }

    private File getText() throws IOException {
        File text = temporary.newFile("text.mp4");
        Files.write(text.toPath(), "not a video".getBytes(StandardCharsets.US_ASCII));
        return text;
    }

    private static void checkFrames(List<BufferedImage> frames, int width, int height) {
        // The centers of the slices are at 0.5, 1.5, 2.5 and 3.5 seconds
        checkFrames(frames, width, height, COLORS);
    }

    private static void checkFrames(List<BufferedImage> frames, int width, int height, int[][] colors) {
        assertEquals(colors.length, frames.size());
        for (int i = 0; i < frames.size(); i++) {
            BufferedImage image = frames.get(i);
            assertEquals(width, image.getWidth());
            assertEquals(height, image.getHeight());
            int rgb = image.getRGB(width / 2, height / 2);
            int[] color = { (rgb >> 16) & 0xff, (rgb >> 8) & 0xff, rgb & 0xff };
            for (int c = 0; c < 3; c++) {
                assertEquals("frame " + i, colors[i][c], color[c], 24);
            }
        }
    }

    /**
     * Checks the frames of the raw stream, taken by their numbers: the keyframes at
     * the centers of the slices, at frames 25, 75, 125 and 175, which start the
     * second, fourth, sixth and eighth colors (lime, white, cyan and gray). Only
     * those are decoded, after seeking to them.
     */
    private static void checkRawFrames(FFmpegVideo.ExtractResult result, List<BufferedImage> frames) {
        assertFalse(result.timeout);
        assertNull(result.error);
        assertEquals("full+frames+keys", result.range);
        assertEquals(200, result.duration, 0);
        checkFrames(frames, 32, 24,
                new int[][] { { 0, 255, 0 }, { 255, 255, 255 }, { 0, 255, 255 }, { 128, 128, 128 } });
        assertEquals(4, result.seeks);
        assertEquals(4, result.decoded);
    }

    private static FFmpegVideo.ExtractResult extract(FFmpegVideo video, int numThumbs, int width, int height,
            int timeout, List<BufferedImage> frames) throws IOException {
        return extract(video, numThumbs, width, height, timeout, 1, frames);
    }

    private static FFmpegVideo.ExtractResult extract(FFmpegVideo video, int numThumbs, int width, int height,
            int timeout, int threads, List<BufferedImage> frames) throws IOException {
        return video.extract(numThumbs, width, height, timeout, threads, (w, h, rows) -> {
            BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR);
            byte[] pixels = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
            for (int y = 0; y < h; y++) {
                rows.getRow(y, pixels, y * w * 3, w * 3);
            }
            frames.add(image);
        });
    }

    @Test
    public void testInfo() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getVideo(), 15000)) {
            assertNotNull(video);
            FFmpegVideo.Info info = video.getInfo();
            assertEquals(4000, info.durationMs);
            assertEquals(64, info.width);
            assertEquals(48, info.height);
            // Clockwise
            assertEquals(270, info.rotation);
            assertEquals(10f, info.fps, 0);
            assertEquals(1808, info.bitRate);
            assertEquals("mpeg4", info.format);
            assertEquals("MPEG-4 part 2", info.codec);
            assertEquals("V\u00eddeo de a\u00e7\u00e3o \u65e5\u672c", info.tags.get("title"));
            assertEquals("IPED test", info.tags.get("comment"));
        }
    }

    @Test
    public void testNotVideo() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getText(), 15000)) {
            if (video != null) {
                assertEquals(0, video.getInfo().width);
                List<BufferedImage> frames = new ArrayList<>();
                extract(video, 4, 24, 32, 45000, frames);
                assertTrue(frames.isEmpty());
            }
        }
    }

    @Test
    public void testExtract() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getVideo(), 15000)) {
            List<BufferedImage> frames = new ArrayList<>();
            // The frames are rotated, so 24x32 keeps their aspect ratio
            FFmpegVideo.ExtractResult result = extract(video, 4, 24, 32, 45000, frames);
            assertFalse(result.timeout);
            assertNull(result.error);
            assertEquals("full", result.range);
            assertEquals(0, result.start, 0);
            // To the end of the last frame shown, although the last packet read
            // is a B-frame shown before it
            assertEquals(4, result.duration, 1e-9);
            checkFrames(frames, 24, 32);
            // A keyframe in each slice, taken instead of the frame at its center,
            // except in the first one, where the frame at 0 is not taken: frames
            // are decoded up to its center
            assertTrue(String.valueOf(result.decoded), result.decoded <= 10);
        }
    }

    // Reads bytes as the client of a helper would read a video that is not a file
    private static FFmpegLibs.Reader reader(byte[] bytes, int[] reads) {
        return new FFmpegLibs.Reader() {

            @Override
            public long size() {
                return bytes.length;
            }

            @Override
            public int read(long position, byte[] buffer, int length) {
                reads[0]++;
                if (position >= bytes.length) {
                    return -1;
                }
                int n = (int) Math.min(length, bytes.length - position);
                System.arraycopy(bytes, (int) position, buffer, 0, n);
                return n;
            }
        };
    }

    @Test
    public void testExtractStream() throws IOException {
        byte[] bytes = Files.readAllBytes(getVideo().toPath());
        int[] reads = { 0 };
        try (FFmpegVideo video = FFmpegVideo.open(reader(bytes, reads), "colors.mp4", 15000)) {
            assertNotNull(video);
            assertEquals(4000, video.getInfo().durationMs);
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = extract(video, 4, 24, 32, 45000, frames);
            assertNull(result.error);
            checkFrames(frames, 24, 32);
        }
        assertTrue(reads[0] > 0);
    }

    @Test
    public void testExtractRaw() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getRawVideo(), 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            checkRawFrames(extract(video, 4, 32, 24, 45000, frames), frames);
        }
    }

    /**
     * Several threads may conceal the errors of a damaged video in another way each
     * time, and how many are given depends on what else is being processed: a small
     * one has just one, so its thumbs are always the same.
     */
    @Test
    public void testThreadsOfSmallVideo() throws IOException {
        for (String name : new String[] { "colors.mp4", "colors.264", "colors.h263", "colors_tones.mp4" }) {
            try (FFmpegVideo video = FFmpegVideo.open(getResource(name), 15000)) {
                List<BufferedImage> frames = new ArrayList<>();
                extract(video, 4, 32, 24, 45000, 8, frames);
                assertEquals(name, 4, frames.size());
                assertEquals(name, 1, video.getDecoderThreads());
            }
        }
        // By the work, not by how long the video is
        assertEquals(1, FFmpegVideo.limitThreads(20, 1920, 1080, 8));
        assertEquals(8, FFmpegVideo.limitThreads(1000, 1920, 1080, 8));
        assertEquals(8, FFmpegVideo.limitThreads(20, 7680, 4320, 8));
    }

    @Test
    public void testExtractRawStream() throws IOException {
        byte[] bytes = Files.readAllBytes(getRawVideo().toPath());
        int[] reads = { 0 };
        try (FFmpegVideo video = FFmpegVideo.open(reader(bytes, reads), "colors.264", 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            checkRawFrames(extract(video, 4, 32, 24, 45000, frames), frames);
        }
        assertTrue(reads[0] > 0);
    }

    /**
     * Uncompressed 8-bit colors in AVI, 32x24, 10 frames per second, 4 seconds, one
     * color per second: the palette comes only with the first packet, so the
     * decoder gets it again after seeking, or its frames are black.
     */
    /**
     * The raw stream of {@link #getRawVideo()}, tagged as having linear light, as
     * the ProRes RAW decoder tags its frames since FFmpeg 9: they are converted to
     * the transfer function of screens, which makes the gray brighter.
     */
    /**
     * FFmpeg knows MNG pictures just by the name of the file.
     */
    @Test
    public void testExtractMng() throws IOException {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(64, 48, BufferedImage.TYPE_3BYTE_BGR), "png", png);
        byte[] mng = png.toByteArray();
        mng[0] = (byte) 0x8a;
        mng[1] = 'M';
        try (FFmpegVideo video = FFmpegVideo.open(reader(mng, new int[1]), "picture.mng", 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            extract(video, 4, 32, 24, 45000, frames);
            assertEquals(1, frames.size());
        }
        assertNull(FFmpegVideo.open(reader(mng, new int[1]), "picture", 15000));
    }

    @Test
    public void testExtractLinear() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getResource("colors_linear.264"), 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, frames);
            assertNull(result.error);
            checkFrames(frames, 32, 24,
                    new int[][] { { 0, 255, 0 }, { 255, 255, 255 }, { 0, 255, 255 }, { 192, 192, 192 } });
        }
    }

    @Test
    public void testExtractPalette() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getResource("colors_pal8.avi"), 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, frames);
            assertNull(result.error);
            assertTrue(String.valueOf(result.seeks), result.seeks > 0);
            checkFrames(frames, 32, 24);
        }
    }

    /**
     * A raw H.263 stream, 128x96, 25 frames per second, 4 seconds, one color per
     * second with a keyframe at its start: all its packets are flagged as
     * keyframes, so the decoder checks the first frame after seeking, which is not
     * one, and all the frames are decoded from the start.
     */
    @Test
    public void testExtractDoubtfulKeyframes() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getResource("colors.h263"), 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, frames);
            assertNull(result.error);
            assertTrue(result.range, result.range.contains("+badkeys+sequential"));
            checkFrames(frames, 32, 24);
        }
    }

    /**
     * @return a reader of an MPEG transport stream of more than 32 MB, whose packets
     *         are far apart, with null packets between them.
     */
    private static FFmpegLibs.Reader padded(byte[] stream) {
        int step = (int) (2 * FFmpegVideo.TAIL_SCAN_MIN_LENGTH / stream.length);
        byte[] none = new byte[TS_PACKET];
        Arrays.fill(none, (byte) 0xff);
        none[0] = 0x47;
        none[1] = 0x1f;
        none[3] = 0x10;
        return new FFmpegLibs.Reader() {

            @Override
            public long size() {
                return (long) stream.length * step;
            }

            @Override
            public int read(long position, byte[] buffer, int length) {
                int n = (int) Math.min(length, size() - position);
                for (int i = 0; i < n; i++) {
                    long packet = (position + i) / TS_PACKET;
                    int at = (int) ((position + i) % TS_PACKET);
                    buffer[i] = packet % step == 0 ? stream[(int) (packet / step) * TS_PACKET + at] : none[at];
                }
                return n > 0 ? n : -1;
            }
        };
    }

    /**
     * An MPEG transport stream, which has no index, with keyframes further apart than
     * the slices: MPEG-4, 64x48, 5 frames per second, 24 seconds, one color each 6
     * seconds, keyframes at 0, 11.6 and 23.2 seconds. Each slice gets a frame of its
     * own, also if it is not known where the keyframes are, as in big files.
     */
    @Test
    public void testExtractDistantKeyframes() throws IOException {
        byte[] stream = Files.readAllBytes(getResource("colors_distant_keyframes.ts").toPath());
        FFmpegLibs.Reader big = padded(stream);
        assertTrue(big.size() > FFmpegVideo.TAIL_SCAN_MIN_LENGTH);
        for (FFmpegLibs.Reader reader : new FFmpegLibs.Reader[] { reader(stream, new int[1]), big }) {
            for (int thumbs : new int[] { 8, 16 }) {
                try (FFmpegVideo video = FFmpegVideo.open(reader, "colors.ts", 15000)) {
                    List<BufferedImage> frames = new ArrayList<>();
                    FFmpegVideo.ExtractResult result = extract(video, thumbs, 32, 24, 45000, frames);
                    assertTrue(result.toString(), result.range.startsWith(reader == big ? "tail" : "full"));
                    int[][] colors = new int[thumbs][];
                    for (int i = 0; i < thumbs; i++) {
                        colors[i] = COLORS[i * COLORS.length / thumbs];
                    }
                    checkFrames(frames, 32, 24, colors);
                }
            }
        }
    }

    /**
     * A big MPEG transport stream with 10 minutes between two recordings, which is
     * only known by reading it there: MPEG-4, 64x48, 5 frames per second, 3 seconds
     * of red and 3 of lime, then 3 of blue and 3 of white. No slice is of the time
     * without frames.
     */
    @Test
    public void testExtractAroundGap() throws IOException {
        byte[] stream = Files.readAllBytes(getResource("colors_gap.ts").toPath());
        FFmpegLibs.Reader big = padded(stream);
        for (FFmpegLibs.Reader reader : new FFmpegLibs.Reader[] { reader(stream, new int[1]), big }) {
            try (FFmpegVideo video = FFmpegVideo.open(reader, "colors.ts", 15000)) {
                List<BufferedImage> frames = new ArrayList<>();
                FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, frames);
                assertTrue(result.toString(), result.range.startsWith(reader == big ? "tail" : "full"));
                assertTrue(result.toString(), result.range.contains("+gaps"));
                checkFrames(frames, 32, 24);
            }
        }
    }

    /**
     * Changes the timestamp of a packet of an MPEG transport stream with just video, in
     * which each one has its presentation time.
     *
     * @param packet
     *            its number, from 0.
     */
    static void setTime(byte[] stream, int packet, double seconds) {
        for (int i = 0; i + 188 <= stream.length; i += 188) {
            // A table has no start code
            int start = i + 4 + ((stream[i + 3] & 0x20) != 0 ? 1 + (stream[i + 4] & 0xff) : 0);
            if ((stream[i + 1] & 0x40) != 0 && start + 14 <= i + 188 && stream[start] == 0 && stream[start + 1] == 0
                    && stream[start + 2] == 1 && packet-- == 0) {
                long pts = Math.round(seconds * 90000);
                stream[start + 9] = (byte) (stream[start + 9] & 0xf0 | (pts >> 29) & 0xe | 1);
                stream[start + 10] = (byte) (pts >> 22);
                stream[start + 11] = (byte) (pts >> 14 | 1);
                stream[start + 12] = (byte) (pts >> 7);
                stream[start + 13] = (byte) (pts << 1 | 1);
                return;
            }
        }
        throw new IllegalArgumentException("No such packet");
    }

    /**
     * Some damaged timestamps in the middle of a big stream, where its time is first
     * looked for, are not taken as a gap, which would leave a part of the video out.
     */
    @Test
    public void testExtractWithWrongTimes() throws IOException {
        for (double wrong : new double[] { 2, 23 }) {
            byte[] stream = Files.readAllBytes(getResource("colors_distant_keyframes.ts").toPath());
            // The packets of the video that start after the middle, of 120
            int middle = 0;
            for (int i = 0; i < stream.length / 2; i += TS_PACKET) {
                middle += (stream[i + 1] & 0x5f) == 0x41 ? 1 : 0;
            }
            assertTrue("packet " + middle, middle > 30 && middle < 90);
            for (int i = 0; i < 2; i++) {
                setTime(stream, middle + i, 1.4 + wrong);
            }
            try (FFmpegVideo video = FFmpegVideo.open(padded(stream), "colors.ts", 15000)) {
                List<BufferedImage> frames = new ArrayList<>();
                FFmpegVideo.ExtractResult result = extract(video, 8, 32, 24, 45000, frames);
                assertTrue(result.toString(), result.range.startsWith("tail"));
                assertFalse(result.toString(), result.range.contains("+gaps"));
                assertTrue(frames.size() + " frames", frames.size() >= 5);
            }
        }
    }

    /**
     * A truncated video, which ends long before the duration stored in it: it is read
     * again for what may have been discarded, which takes too long. What was already
     * found is used.
     */
    @Test
    public void testNoTimeToReadAgain() throws IOException {
        byte[] all = Files.readAllBytes(getResource("colors_onekey_hevc.mkv").toPath());
        byte[] bytes = Arrays.copyOf(all, all.length * 45 / 100);
        FFmpegLibs.Reader reader = reader(bytes, new int[1]);
        int timeout = 2000;
        List<BufferedImage> expected = new ArrayList<>();
        try (FFmpegVideo video = FFmpegVideo.open(reader, "video.mkv", 15000)) {
            FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, expected);
            assertTrue(result.toString(), result.duration < video.getInfo().durationMs / 2000.0);
            assertEquals(4, expected.size());
        }
        // While it is opened again, or later
        for (int slowPosition : new int[] { 0, bytes.length / 2 }) {
            int[] opened = { 0 };
            boolean[] slept = { false };
            FFmpegLibs.Reader slow = new FFmpegLibs.Reader() {

                @Override
                public long size() {
                    return bytes.length;
                }

                @Override
                public int read(long position, byte[] buffer, int length) throws IOException {
                    opened[0] += position == 0 ? 1 : 0;
                    if (opened[0] == 2 && position >= slowPosition && !slept[0]) {
                        slept[0] = true;
                        try {
                            Thread.sleep(timeout + 200);
                        } catch (InterruptedException e) {
                            throw new IOException(e);
                        }
                    }
                    return reader.read(position, buffer, Math.min(length, 2000));
                }
            };
            try (FFmpegVideo video = FFmpegVideo.open(slow, "video.mkv", 15000)) {
                List<BufferedImage> frames = new ArrayList<>();
                FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, timeout, frames);
                assertTrue(slept[0]);
                assertFalse(result.toString(), result.timeout);
                assertEquals(result.toString(), expected.size(), frames.size());
                for (int i = 0; i < frames.size(); i++) {
                    assertEquals(expected.get(i).getRGB(16, 12), frames.get(i).getRGB(16, 12));
                }
            }
        }
    }

    /**
     * MPEG-4, 64x48, 10 frames per second, 8 seconds, with a keyframe every 2
     * seconds that starts 0.3 seconds of black, followed by red, lime, blue and
     * white. The keyframes in the slices, taken after seeking, are black: the
     * frames 1.5 seconds later are taken, lime and white.
     */
    @Test
    public void testExtractAfterBlack() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getResource("colors_black.mp4"), 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = extract(video, 2, 32, 24, 45000, frames);
            assertNull(result.error);
            checkFrames(frames, 32, 24, new int[][] { { 0, 255, 0 }, { 255, 255, 255 } });
        }
    }

    /**
     * H.264, 64x48, 10 frames per second, 8 seconds, red, lime, blue and white for
     * 2 seconds each, with a single keyframe: the frames at the centers of the
     * slices are decoded from it, many per thumb, so the decoding is dense, with
     * frame threads when the decoder may have several. The same frames with one
     * thread and with several.
     */
    @Test
    public void testExtractDense() throws IOException {
        List<List<BufferedImage>> runs = new ArrayList<>();
        for (int threads : new int[] { 1, 4 }) {
            try (FFmpegVideo video = FFmpegVideo.open(getResource("colors_onekey.mp4"), 15000)) {
                assertNotNull(video);
                List<BufferedImage> frames = new ArrayList<>();
                FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, threads, frames);
                assertNull(result.error);
                assertTrue(result.range, result.range.contains("+dense"));
                checkFrames(frames, 32, 24, COLORS);
                runs.add(frames);
            }
        }
        for (int i = 0; i < runs.get(0).size(); i++) {
            byte[] one = ((DataBufferByte) runs.get(0).get(i).getRaster().getDataBuffer()).getData();
            byte[] several = ((DataBufferByte) runs.get(1).get(i).getRaster().getDataBuffer()).getData();
            assertArrayEquals("frame " + i, one, several);
        }
    }

    /**
     * MPEG-2 video, 64x48, 25 frames per second, else as colors_onekey.mp4: its
     * decoder cannot have frame threads, so the decoding is not dense.
     */
    @Test
    public void testExtractNotDense() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getResource("colors_onekey_mpeg2.mp4"), 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, 4, frames);
            assertNull(result.error);
            assertFalse(result.range, result.range.contains("+dense"));
            checkFrames(frames, 32, 24, COLORS);
        }
    }

    /**
     * HEVC, else as colors_onekey.mp4, in Matroska (parameter sets in a
     * configuration record) and raw (after start codes): the slice threads decode
     * the frames of the videos with wavefronts in parallel, so their decoding is
     * not dense, unlike that of the others.
     */
    @Test
    public void testExtractHevcWavefronts() throws IOException {
        for (String name : new String[] { "colors_onekey_hevc.mkv", "colors_onekey_hevc_wpp.mkv",
                "colors_onekey_hevc.hevc", "colors_onekey_hevc_wpp.hevc" }) {
            try (FFmpegVideo video = FFmpegVideo.open(getResource(name), 15000)) {
                assertNotNull(name, video);
                List<BufferedImage> frames = new ArrayList<>();
                FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, 4, frames);
                assertNull(name, result.error);
                assertEquals(name + ": " + result.range, !name.contains("_wpp"), result.range.contains("+dense"));
                checkFrames(frames, 32, 24, COLORS);
            }
        }
    }

    @Test
    public void testExtractTimeout() throws IOException {
        try (FFmpegVideo video = FFmpegVideo.open(getVideo(), 15000)) {
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = extract(video, 4, 24, 32, -1, frames);
            assertTrue(result.timeout);
            assertTrue(frames.isEmpty());
        }
    }

    /**
     * An uncompressed AVI file, 32x24, 2 frames per second, 4 seconds, stored
     * bottom-up as most are: its frames have a negative line size, which the
     * filters keep when the thumbs have the size of the video. The top half has one
     * color per second (red, lime, blue and white), the bottom half is black.
     */
    @Test
    public void testExtractBottomUp() throws IOException {
        File file = getResource("colors_bottomup.avi");
        try (FFmpegVideo video = FFmpegVideo.open(file, 15000)) {
            assertNotNull(video);
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = extract(video, 4, 32, 24, 45000, frames);
            assertNull(result.error);
            checkHalves(frames);
        }
        FFmpegHelper helper = FFmpegHelper.acquire();
        boolean reusable = false;
        try {
            assertNotNull(helper.open(file, 15000));
            List<BufferedImage> frames = new ArrayList<>();
            assertNull(helper.extract(4, 32, 24, 45000, frames::add).error);
            checkHalves(frames);
            reusable = true;
        } finally {
            FFmpegHelper.release(helper, reusable);
        }
    }

    private static void checkHalves(List<BufferedImage> frames) {
        assertEquals(COLORS.length, frames.size());
        int[] black = { 0, 0, 0 };
        for (int i = 0; i < frames.size(); i++) {
            BufferedImage image = frames.get(i);
            assertEquals(32, image.getWidth());
            assertEquals(24, image.getHeight());
            for (int y = 0; y < 24; y += 23) {
                int rgb = image.getRGB(16, y);
                int[] expected = y < 12 ? COLORS[i] : black;
                for (int c = 0; c < 3; c++) {
                    assertEquals("frame " + i + ", row " + y, expected[c], (rgb >> (16 - 8 * c)) & 0xff, 24);
                }
            }
        }
    }

    @Test
    public void testHelper() throws IOException {
        FFmpegHelper helper = FFmpegHelper.acquire();
        boolean reusable = false;
        try {
            FFmpegVideo.Info info = helper.open(getVideo(), 15000);
            assertEquals(4000, info.durationMs);
            assertEquals("V\u00eddeo de a\u00e7\u00e3o \u65e5\u672c", info.tags.get("title"));
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = helper.extract(4, 24, 32, 45000, frames::add);
            assertFalse(result.timeout);
            checkFrames(frames, 24, 32);
            assertNull(helper.open(getText(), 15000));
            reusable = true;
        } finally {
            FFmpegHelper.release(helper, reusable);
        }
    }

    @Test
    public void testHelperStream() throws IOException {
        byte[] bytes = Files.readAllBytes(getVideo().toPath());
        int[] reads = { 0 };
        FFmpegHelper helper = FFmpegHelper.acquire();
        boolean reusable = false;
        try {
            // Read through the pipe of the helper
            FFmpegVideo.Info info = helper.open(reader(bytes, reads), "colors.mp4", 15000);
            assertEquals(4000, info.durationMs);
            List<BufferedImage> frames = new ArrayList<>();
            FFmpegVideo.ExtractResult result = helper.extract(4, 24, 32, 45000, frames::add);
            assertNull(result.error);
            checkFrames(frames, 24, 32);
            assertTrue(reads[0] > 0);
            // Then a file
            assertNull(helper.open(getText(), 15000));
            reusable = true;
        } finally {
            FFmpegHelper.release(helper, reusable);
        }
    }

    /**
     * An MLV file whose date does not exist ended the process on Windows.
     */
    @Test
    public void testInvalidDate() throws IOException {
        ByteBuffer mlv = ByteBuffer.allocate(88).order(ByteOrder.LITTLE_ENDIAN);
        mlv.put("MLVI".getBytes(StandardCharsets.US_ASCII)).putInt(52);
        mlv.put("v2.0".getBytes(StandardCharsets.US_ASCII));
        // One frame of H.264 video, at 25 frames per second
        mlv.putShort(32, (short) 5).putInt(36, 1).putInt(44, 25).putInt(48, 1);
        mlv.position(52).put("RTCI".getBytes(StandardCharsets.US_ASCII)).putInt(36).putLong(0);
        while (mlv.hasRemaining()) {
            mlv.putShort((short) 40000);
        }
        long crashed = FFmpegHelper.getCrashedCount();
        FFmpegHelper helper = FFmpegHelper.acquire();
        boolean reusable = false;
        try {
            if (helper.open(reader(mlv.array(), new int[1]), "date.mlv", 15000) != null) {
                helper.close();
            }
            reusable = true;
        } finally {
            FFmpegHelper.release(helper, reusable);
        }
        assertEquals(crashed, FFmpegHelper.getCrashedCount());
    }

    @Test
    public void testHelperCrash() throws IOException {
        FFmpegHelper helper = FFmpegHelper.acquire();
        try {
            assertNotNull(helper.open(getVideo(), 15000));
            helper.kill();
            helper.extract(4, 24, 32, 45000, frame -> {
            });
            fail("The helper was killed");
        } catch (FFmpegHelper.HelperCrashException e) {
            // expected
        } finally {
            FFmpegHelper.release(helper, false);
        }
        // Another one is started
        helper = FFmpegHelper.acquire();
        try {
            assertNotNull(helper.open(getVideo(), 15000));
            List<BufferedImage> frames = new ArrayList<>();
            helper.extract(4, 24, 32, 45000, frames::add);
            checkFrames(frames, 24, 32);
        } finally {
            FFmpegHelper.release(helper, true);
        }
    }

    // Waits until the watchdog kills the helper, then fails as a read from its
    // process would
    private static Object waitKilled(FFmpegHelper helper) throws IOException {
        long end = System.currentTimeMillis() + 30000;
        while (!helper.isKilled() && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }
        throw new EOFException();
    }

    @Test
    public void testWatchdog() throws IOException {
        FFmpegHelper helper = FFmpegHelper.acquire();
        try {
            // The watchdog of an exchange that ended fires late, also while the
            // next exchange runs: nothing is killed
            Object ended = helper.withDeadline(60000, helper::currentExchange);
            assertNotNull(ended);
            assertFalse(helper.killIfRunning(ended));
            helper.withDeadline(60000, () -> {
                assertFalse(helper.killIfRunning(ended));
                return null;
            });
            assertFalse(helper.isKilled());
            assertNull(helper.open(getText(), 15000));

            // It fires while the exchange runs, which still gets its answer: the
            // helper is killed and never used again
            Object answer = helper.withDeadline(60000, () -> {
                assertTrue(helper.killIfRunning(helper.currentExchange()));
                return "answer";
            });
            assertEquals("answer", answer);
            assertTrue(helper.isKilled());
            try {
                helper.withDeadline(60000, () -> null);
                fail("The helper was killed");
            } catch (FFmpegHelper.HelperTimeoutException e) {
                // expected
            }
        } finally {
            FFmpegHelper.release(helper, true);
        }

        // Not given back to the pool. A real deadline: the exchange ends with a
        // timeout
        FFmpegHelper other = FFmpegHelper.acquire();
        assertNotSame(helper, other);
        try {
            other.withDeadline(100, () -> waitKilled(other));
            fail("The helper was killed");
        } catch (FFmpegHelper.HelperTimeoutException e) {
            assertTrue(other.isKilled());
        } finally {
            FFmpegHelper.release(other, true);
        }
    }

    @Test
    public void testCreateThumbs() throws Exception {
        UTF8Properties properties = new UTF8Properties();
        properties.setProperty("Layout", "32,2,2");
        VideoThumbsConfig config = new VideoThumbsConfig();
        config.processProperties(properties);
        VideoThumbsOutputConfig output = new VideoThumbsOutputConfig(null, config, 2);
        File grid = temporary.newFile("grid.jpg");
        output.setOutFile(grid);
        List<VideoThumbsOutputConfig> outputs = List.of(output);

        VideoThumbsMaker maker = new VideoThumbsMaker();
        maker.setKeepFrames(true);
        try (VideoProcessResult result = maker.createThumbs(getVideo(), outputs)) {
            assertTrue(result.isSuccess());
            assertEquals(4000, result.getVideoDuration());
            // As shown, rotated
            assertEquals(new Dimension(48, 64), result.getDimension());
            assertEquals(270, result.getRotation());
            BufferedImage image = ImageIO.read(grid);
            assertNotNull(image);
            assertEquals(result.getPreview().getWidth(), image.getWidth());
            assertEquals("Frames=2x2", result.getPreviewComment());
            // Written to the file of the output, not kept
            assertNull(result.getPreviewJpeg());
            // The frames for subitems, as JPEG images in the size of the cells
            List<BufferedImage> frames = new ArrayList<>();
            for (byte[] frame : result.getFrames()) {
                frames.add(ImageIO.read(new ByteArrayInputStream(frame)));
            }
            checkFrames(frames, 24, 32);
        }

        // An output without a file, as the task does: the preview stays in memory
        output.setOutFile(null);
        try (VideoProcessResult result = maker.createThumbs(getVideo(), outputs)) {
            assertTrue(result.isSuccess());
            Object[] read = ImageUtil.readJpegWithMetaData(new ByteArrayInputStream(result.getPreviewJpeg()));
            assertEquals(result.getPreview().getWidth(), ((BufferedImage) read[0]).getWidth());
            assertEquals("Frames=2x2", read[1]);
        }

        // A video that is not a file, read through the helper
        try (SeekableFileInputStream in = new SeekableFileInputStream(getVideo());
                VideoProcessResult result = maker.createThumbs(in, in.size(), "colors.mp4", outputs)) {
            assertTrue(result.isSuccess());
            assertEquals(4000, result.getVideoDuration());
            assertEquals(4, result.getFrames().size());
            assertNotNull(result.getPreviewJpeg());
        }

        try (VideoProcessResult result = maker.createThumbs(getText(), outputs)) {
            assertFalse(result.isSuccess());
            assertTrue(result.getFrames().isEmpty());
        }
    }

    @Test
    public void testProtocolStrings() throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        // The last one has half of an emoji
        String[] values = { null, "", "a=b", "line\nbreak \u65e5\u672c", "cut \ud83d.mp4" };
        for (String value : values) {
            FFmpegServer.writeString(out, value);
        }
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        String[] read = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            read[i] = FFmpegServer.readString(in);
        }
        assertArrayEquals(values, read);
    }

    /**
     * A file whose name was cut in the middle of an emoji, which only Windows accepts.
     */
    @Test
    public void testNameWithHalfEmoji() throws IOException {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        File video = new File(temporary.getRoot(), "cut \ud83d.mp4");
        try (InputStream in = getClass().getResourceAsStream("/video/colors.mp4");
                FileOutputStream out = new FileOutputStream(video)) {
            in.transferTo(out);
        }
        FFmpegHelper helper = FFmpegHelper.acquire();
        try {
            assertNotNull(helper.open(video, 15000));
            helper.close();
        } finally {
            FFmpegHelper.release(helper, false);
        }
    }

    /**
     * As those that the decoder gives for some damaged AV1 videos: without the data of
     * their colors, which the filters would read.
     */
    @Test
    public void testFrameWithoutData() {
        AVFrame frame = FFmpegApi.av_frame_alloc();
        try {
            // YUV 4:2:0
            frame.segment().set(ValueLayout.JAVA_INT, FFmpegHeaders.AVFrame_format, 0);
            assertFalse(FFmpegVideo.isWhole(frame));
            assertThrows(IOException.class, () -> FFmpegVideo.prepareFrame(frame));
        } finally {
            FFmpegApi.av_frame_free(frame);
        }
    }

    /**
     * An evidence so slow that the video is not opened in time: that is told, not just
     * that there are no thumbs.
     */
    @Test
    public void testTimeoutOpening() throws Exception {
        UTF8Properties properties = new UTF8Properties();
        properties.setProperty("Layout", "32,2,2");
        VideoThumbsConfig config = new VideoThumbsConfig();
        config.processProperties(properties);
        List<VideoThumbsOutputConfig> outputs = List.of(new VideoThumbsOutputConfig(null, config, 2));
        byte[] video = Files.readAllBytes(getResource("colors.mp4").toPath());
        VideoThumbsMaker maker = new VideoThumbsMaker();
        maker.setTimeoutInfo(300);
        for (boolean slow : new boolean[] { true, false }) {
            try (SeekableFileInputStream in = new SeekableFileInputStream(new SeekableInMemoryByteChannel(video)) {
                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (slow) {
                        try {
                            Thread.sleep(400);
                        } catch (InterruptedException e) {
                            throw new IOException(e);
                        }
                    }
                    return super.read(b, off, len);
                }
            }) {
                maker.setTimeoutInfo(slow ? 300 : 15000);
                VideoProcessResult result = maker.createThumbs(in, video.length, "colors.mp4", outputs);
                assertEquals(!slow, result.isSuccess());
                assertEquals(slow, result.isTimeout());
            }
        }
    }

    /**
     * Raw DV: FFmpeg tells the rate of its timestamps, 60000, as the average one.
     */
    @Test
    public void testFrameRateOfRawDv() throws Exception {
        // PAL frames without a picture: just the headers of their 12 sequences
        byte[] dv = new byte[4 * 144000];
        for (int start = 0; start < dv.length; start += 80) {
            int block = start / 80 % 150;
            int sequence = start % 144000 / 12000;
            // 1 header, 2 subcode, 3 VAUX, and 9 times 1 of audio and 15 of video
            int inPart = (block - 6) % 16;
            int section = block == 0 ? 0 : block < 3 ? 1 : block < 6 ? 2 : inPart == 0 ? 3 : 4;
            int number = section < 2 ? Math.max(0, block - 1) : section == 2 ? block - 3
                    : section == 3 ? (block - 6) / 16 : (block - 6) / 16 * 15 + inPart - 1;
            dv[start] = (byte) (new int[] { 0x1f, 0x3f, 0x56, 0x76, 0x96 }[section]);
            dv[start + 1] = (byte) (sequence << 4 | 0x07);
            dv[start + 2] = (byte) number;
            Arrays.fill(dv, start + 3, start + 80, (byte) 0xff);
            if (section == 0) {
                // 50 fields per second
                dv[start + 3] = (byte) 0xbf;
                Arrays.fill(dv, start + 4, start + 8, (byte) 0x78);
            }
        }
        File file = temporary.newFile("raw.dv");
        Files.write(file.toPath(), dv);
        try (FFmpegVideo video = FFmpegVideo.open(file, 15000)) {
            assertNotNull("not opened", video);
            assertEquals(25, video.getInfo().fps, 0.01);
        }
    }
}
