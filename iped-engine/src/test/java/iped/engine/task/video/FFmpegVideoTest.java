package iped.engine.task.video;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.config.VideoThumbsConfig;
import iped.utils.ChildProcessArgs;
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

    private File getText() throws IOException {
        File text = temporary.newFile("text.mp4");
        Files.write(text.toPath(), "not a video".getBytes(StandardCharsets.US_ASCII));
        return text;
    }

    private File getResource(String name) throws IOException {
        File video = new File(temporary.getRoot(), name);
        try (InputStream in = getClass().getResourceAsStream("/video/" + name)) {
            Files.copy(in, video.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return video;
    }

    private static void checkFrames(List<BufferedImage> frames, int width, int height) {
        assertEquals(4, frames.size());
        // The centers of the slices are at 0.5, 1.5, 2.5 and 3.5 seconds
        for (int i = 0; i < frames.size(); i++) {
            BufferedImage image = frames.get(i);
            assertEquals(width, image.getWidth());
            assertEquals(height, image.getHeight());
            int rgb = image.getRGB(width / 2, height / 2);
            int[] color = { (rgb >> 16) & 0xff, (rgb >> 8) & 0xff, rgb & 0xff };
            for (int c = 0; c < 3; c++) {
                assertEquals("frame " + i, COLORS[i][c], color[c], 24);
            }
        }
    }

    private static FFmpegVideo.ExtractResult extract(FFmpegVideo video, int numThumbs, int width, int height,
            int timeout, List<BufferedImage> frames) throws IOException {
        return video.extract(numThumbs, width, height, timeout, 1, (w, h, rows) -> {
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
            // The last packet read is not the last frame shown (B-frames)
            assertEquals(3.9, result.duration, 1e-9);
            checkFrames(frames, 24, 32);
            // A keyframe in each slice, taken instead of the frame at its center,
            // except in the first one, where the frame at 0 is not taken: frames
            // are decoded up to its center
            assertTrue(String.valueOf(result.decoded), result.decoded <= 10);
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
        VideoProcessResult result = maker.createThumbs(getVideo(), outputs);
        assertTrue(result.isSuccess());
        assertEquals(4000, result.getVideoDuration());
        // As shown, rotated
        assertEquals(new Dimension(48, 64), result.getDimension());
        assertEquals(270, result.getRotation());
        assertEquals(4, result.getFrames().size());
        BufferedImage image = ImageIO.read(grid);
        assertNotNull(image);
        assertEquals(result.getPreview().getWidth(), image.getWidth());
        assertEquals("Frames=2x2", result.getPreviewComment());

        result = maker.createThumbs(getText(), outputs);
        assertFalse(result.isSuccess());
    }

    @Test
    public void testProtocolStrings() throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        String[] values = { null, "", "a=b", "line\nbreak \u65e5\u672c" };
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
}
