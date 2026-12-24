package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.List;

import org.junit.Test;

public class StartOptionsTest {

    private static final File CODECS = new File("codecs.conf");
    private static final List<String> USUAL = List.of("-demuxer", "lavf", "-lavfdopts", "o=protocol_whitelist=none",
            "-lavdopts", "threads=8:wait_keyframe", "-vc",
            "-rawbgr32flip,-rawbgr24flip,-rawbgr16flip,-rawbgr15flip,-raw422P,-raw444P,");

    private final StartOptions options = new StartOptions(8, CODECS);
    private List<String> args = options.getArgs();

    /**
     * Tells lines of MPlayer that change nothing.
     */
    private void tell(String... lines) {
        for (String line : lines) {
            assertFalse(line, options.mustRestart(line));
        }
    }

    /**
     * Tells a line after which MPlayer is started again.
     */
    private void tellAndRestart(String line) {
        assertTrue(line, options.mustRestart(line));
        args = options.getArgs();
    }

    private String arg(String option) {
        int index = args.indexOf(option);
        return index < 0 ? null : args.get(index + 1);
    }

    @Test
    public void testUsualFile() {
        assertEquals(USUAL, args);
        tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=1", "ID_VIDEO_CODEC=ffh264", "ID_VIDEO_WIDTH=1920",
                "ID_VIDEO_FPS=29.970", "ID_VIDEO_FPS=nan", "Starting playback...");
        assertEquals(8, options.getFrameThreads());
        assertEquals(-1, options.getVideo());
        assertEquals(USUAL, options.getArgs());
    }

    @Test
    public void testMoreCodecs() {
        for (String line : List.of("Cannot find codec matching selected -vo and video format 0x39307076.",
                "Cannot find codec for audio format 0x7375704F.", "Unexpected decoder output format RGB 48-bit LE")) {
            StartOptions other = new StartOptions(8, CODECS);
            other.getArgs();
            assertTrue(line, other.mustRestart(line));
            List<String> more = other.getArgs();
            assertEquals(CODECS.getPath(), more.get(more.indexOf("-codecs-file") + 1));
            // It is not in that list either
            assertFalse(line, other.mustRestart(line));
            // Without the list there is nothing to try
            StartOptions without = new StartOptions(8, null);
            without.getArgs();
            assertFalse(line, without.mustRestart(line));
        }
    }

    /**
     * If the codec of the first video stream is not known, another one may be.
     */
    @Test
    public void testNextVideoOfKnownCodec() {
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=2");
        tellAndRestart("Cannot find codec matching selected -vo and video format 0x1.");
        assertEquals(null, arg("-vid"));
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=2");
        tellAndRestart("Cannot find codec matching selected -vo and video format 0x1.");
        assertEquals("2", arg("-vid"));
        assertEquals(2, options.getVideo());
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=2", "Cannot find codec matching selected -vo and video format 0x2.");
    }

    /**
     * Files of some cameras have audio streams with other data before the real one.
     */
    @Test
    public void testNextAudio() {
        tell("ID_AUDIO_ID=0", "ID_AUDIO_ID=1", "ID_AUDIO_ID=2", "ADecoder init failed :(");
        // It knows the codec, so the other list would not help
        tellAndRestart("Cannot find codec for audio format 0x2000.");
        assertEquals("1", arg("-aid"));
        assertEquals(1, options.getAudio());
        assertEquals(null, arg("-codecs-file"));
        // This one is not known, neither with the other list
        tellAndRestart("Cannot find codec for audio format 0x2001.");
        assertEquals("1", arg("-aid"));
        assertEquals(CODECS.getPath(), arg("-codecs-file"));
        tellAndRestart("Cannot find codec for audio format 0x2001.");
        assertEquals("2", arg("-aid"));
        // It was the last one
        tell("ADecoder init failed :(", "Cannot find codec for audio format 0x2002.");
        assertEquals(-1, options.getVideo());
    }

    @Test
    public void testManyAudios() {
        for (int i = 0; i < 250; i++) {
            tell("ID_AUDIO_ID=" + i);
        }
        int starts = 1;
        while (!options.mustRestart("ADecoder init failed :(")
                && options.mustRestart("Cannot find codec for audio format 0x2000.")) {
            options.getArgs();
            starts++;
        }
        assertEquals(8, starts);
    }

    @Test
    public void testAudioChosen() {
        tell("ID_AUDIO_ID=0", "ID_AUDIO_ID=1");
        options.setAudioChosen();
        tellAndRestart("Cannot find codec for audio format 0x2000.");
        tell("Cannot find codec for audio format 0x2000.");
        assertEquals(null, arg("-aid"));
    }

    @Test
    public void testEmptyVideo() {
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=1");
        tellAndRestart("ID_VIDEO_WIDTH=0");
        assertEquals("1", arg("-vid"));
        // The only video of a file may not tell its size
        StartOptions other = new StartOptions(8, CODECS);
        other.getArgs();
        assertFalse(other.mustRestart("ID_VIDEO_ID=0"));
        assertFalse(other.mustRestart("ID_VIDEO_WIDTH=0"));
    }

    /**
     * A file with hundreds of them that can't be shown must not start MPlayer
     * hundreds of times.
     */
    @Test
    public void testManyVideos() {
        for (int i = 0; i < 250; i++) {
            tell("ID_VIDEO_ID=" + i);
        }
        int starts = 1;
        while (options.onNothingShown(true)) {
            options.getArgs();
            starts++;
        }
        // 8 streams, the first one also with other options and once more at the end
        assertEquals(10, starts);
        assertFalse(options.hasAnotherWay());
    }

    @Test
    public void testCover() {
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=2", "ID_AUDIO_ID=1", "ID_VIDEO_CODEC=ffmjpeg", "ID_VIDEO_WIDTH=600");
        tellAndRestart("ID_VIDEO_FPS=90000.000");
        assertEquals("2", arg("-vid"));
        // A file with just audio and its cover, and a video that tells its time base
        StartOptions other = new StartOptions(8, CODECS);
        other.getArgs();
        assertFalse(other.mustRestart("ID_VIDEO_ID=0"));
        assertFalse(other.mustRestart("ID_VIDEO_CODEC=ffpng"));
        assertFalse(other.mustRestart("ID_VIDEO_FPS=90000.000"));
        assertFalse(other.mustRestart("ID_VIDEO_ID=1"));
        assertFalse(other.mustRestart("ID_VIDEO_CODEC=ffh264"));
        assertFalse(other.mustRestart("ID_VIDEO_FPS=90000.000"));
    }

    /**
     * The first one is shown of the pictures of an audio file, but a video after
     * them is what matters.
     */
    @Test
    public void testSeveralCovers() {
        String[] streams = { "[lavf] stream 0: audio (mp3float), -aid 0", "[lavf] stream 1: video (mjpeg), -vid 0",
                "[lavf] stream 2: video (png), -vid 1, Back cover", "[lavf] stream 3: video (bmp), -vid 2",
                "ID_AUDIO_ID=0", "ID_VIDEO_ID=0", "ID_VIDEO_ID=1", "ID_VIDEO_ID=2", "ID_VIDEO_CODEC=ffmjpeg",
                "ID_VIDEO_WIDTH=600" };
        tell(streams);
        tell("ID_VIDEO_FPS=90000.000");
        StartOptions other = new StartOptions(8, CODECS);
        for (String line : streams) {
            assertFalse(other.mustRestart(line));
        }
        assertFalse(other.mustRestart("[lavf] stream 4: video (h264), -vid 3"));
        assertFalse(other.mustRestart("ID_VIDEO_ID=3"));
        assertTrue(other.mustRestart("ID_VIDEO_FPS=90000.000"));
        assertEquals(3, other.getVideo());
    }

    @Test
    public void testDecoderWithoutFrameThreads() {
        tellAndRestart("ID_VIDEO_CODEC=ffdv");
        assertEquals("threads=8:wait_keyframe:o=flags=+low_delay", arg("-lavdopts"));
        assertEquals(1, options.getFrameThreads());
        tell("ID_VIDEO_CODEC=ffdv");
        // The decoder needs it whatever shows the video
        options.onOutputChanged();
        assertEquals(1, options.getFrameThreads());
        // It crashes anyway: there is nothing else to try
        assertFalse(options.onCrash());
        // There are none with one thread
        StartOptions one = new StartOptions(1, CODECS);
        one.getArgs();
        assertFalse(one.mustRestart("ID_VIDEO_CODEC=ffdv"));
        assertFalse(one.onCrash());
        // Its times would be wrong
        assertTrue(new StartOptions(8, CODECS).mustRestart("ID_VIDEO_CODEC=ffvp9"));
        assertFalse(new StartOptions(8, CODECS).mustRestart("ID_VIDEO_CODEC=ffvp8"));
    }

    @Test
    public void testCrash() {
        tell("ID_VIDEO_CODEC=ffh264");
        assertTrue(options.onCrash());
        args = options.getArgs();
        assertEquals("threads=8:wait_keyframe:o=flags=+low_delay", arg("-lavdopts"));
        tell("ID_VIDEO_CODEC=ffh264");
        assertFalse(options.onCrash());
        // It was not because of them
        options.onOutputChanged();
        assertEquals(USUAL, options.getArgs());
        tell("ID_VIDEO_CODEC=ffh264");
        assertFalse(options.onCrash());
        assertEquals(USUAL, options.getArgs());
    }

    /**
     * OpenGL works in one thread, and the decoder of FFV1 uses it from others.
     */
    @Test
    public void testOutputNotUsed() {
        String line = "FATAL: Could not initialize video filters (-vf) or video output (-vo).";
        tell("ID_VIDEO_CODEC=ffffv1");
        tellAndRestart(line);
        assertEquals("threads=8:wait_keyframe:o=flags=+low_delay", arg("-lavdopts"));
        // Then it is for the output
        tell(line);
    }

    @Test
    public void testSlides() {
        // Without audio they are shown at their times anyway
        tell("ID_VIDEO_ID=0", "ID_VIDEO_FPS=0.200");
        args = options.getArgs();
        tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=1", "ID_VIDEO_CODEC=ffh264", "ID_VIDEO_FPS=0.000", "ID_VIDEO_FPS=1.000");
        tellAndRestart("ID_VIDEO_FPS=0.200");
        assertEquals("threads=1:wait_keyframe", arg("-lavdopts"));
        assertTrue(args.contains("-ni"));
        assertEquals(1, options.getFrameThreads());
        tell("ID_VIDEO_ID=0", "ID_AUDIO_ID=1", "ID_VIDEO_FPS=0.200");
    }

    @Test
    public void testTransportStream() {
        options.setFarPackets();
        args = options.getArgs();
        assertEquals("o=protocol_whitelist=none,resync_size=268435456", arg("-lavfdopts"));
        // It just looked as one
        tellAndRestart("Unknown option resync_size");
        assertEquals(USUAL, args);
        tell("Unknown option resync_size");
    }

    private static VideoHeaderReader.Header header(int heldFrames, boolean oneFrame) {
        return new VideoHeaderReader.Header(VideoColors.UNKNOWN, heldFrames, oneFrame, Double.NaN);
    }

    /**
     * What the header tells is told by MPlayer too, but later.
     */
    @Test
    public void testOneFrameToldByHeader() {
        assertTrue(options.setHeader(header(0, true)));
        assertFalse(options.setHeader(header(0, true)));
        args = options.getArgs();
        assertEquals("threads=8:wait_keyframe:o=flags=+low_delay", arg("-lavdopts"));
        assertEquals(1, options.getFrameThreads());
        tell("ID_VIDEO_CODEC=ffvp9");
        options.onOutputChanged();
        assertEquals(1, options.getFrameThreads());
        // MPlayer told it before
        StartOptions other = new StartOptions(8, CODECS);
        other.getArgs();
        assertTrue(other.mustRestart("ID_VIDEO_CODEC=ffvp9"));
        assertFalse(other.setHeader(header(0, true)));
        assertTrue(other.setHeader(header(1, true)));
        // Both at once
        assertTrue(new StartOptions(8, CODECS).setHeader(header(1, true)));
        // There are none with one thread
        assertFalse(new StartOptions(1, CODECS).setHeader(header(0, true)));
    }

    @Test
    public void testHeldFrames() {
        assertFalse(options.setHeader(header(0, false)));
        assertTrue(options.setHeader(header(2, false)));
        assertFalse(options.setHeader(header(2, false)));
        args = options.getArgs();
        assertEquals("threads=8:wait_keyframe:o=has_b_frames=2", arg("-lavdopts"));
        tellAndRestart("ID_VIDEO_CODEC=ffdv");
        assertEquals("threads=8:wait_keyframe:o=flags=+low_delay,has_b_frames=2", arg("-lavdopts"));
    }

    @Test
    public void testNothingShown() {
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=1");
        assertTrue(options.hasAnotherWay());
        assertTrue(options.onNothingShown(true));
        args = options.getArgs();
        assertEquals("threads=8", arg("-lavdopts"));
        assertEquals(CODECS.getPath(), arg("-codecs-file"));
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=1");
        assertTrue(options.hasAnotherWay());
        assertTrue(options.onNothingShown(true));
        args = options.getArgs();
        assertEquals("1", arg("-vid"));
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=1");
        assertFalse(options.hasAnotherWay());
        // As usual again, for its audio and what may come later
        assertTrue(options.onNothingShown(true));
        args = options.getArgs();
        assertEquals("threads=8:wait_keyframe", arg("-lavdopts"));
        assertEquals(null, arg("-vid"));
        tell("ID_VIDEO_ID=0", "ID_VIDEO_ID=1");
        assertFalse(options.hasAnotherWay());
        assertFalse(options.onNothingShown(true));
    }

    @Test
    public void testNothingShownWithoutAudio() {
        tell("ID_VIDEO_ID=0");
        assertTrue(options.onNothingShown(false));
        options.getArgs();
        assertFalse(options.onNothingShown(false));
        assertFalse(options.onNothingShown(false));
    }
}
