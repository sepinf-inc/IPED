package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * Tests what the outputs ask to MPlayer.
 */
public class VideoOutputTest {

    private static final MPlayerSetup SETUP = new MPlayerSetup("mplayer", null, true, List.of());

    private static final String CONFIGURED = "VO: [gl_nosw] 1440x1080 => 1920x1080 Planar 420P 10-bit little-endian ";
    private static final Picture PICTURE = new Picture(1440, 1080, 16 / 9.0, 10, false);

    private static final View GRAY = new View(0, true, false, 1, 0.5, 0.5);
    private static final View BLUR = new View(0, false, true, 1, 0.5, 0.5);

    /**
     * Keeps what is asked.
     */
    private static final class FakePlayer implements VideoOutput.Player {
        final List<String> commands = new ArrayList<>();
        final List<Picture> pictures = new ArrayList<>();
        String failure;

        @Override
        public void send(String command) {
            commands.addAll(List.of(command.split("\n")));
        }

        @Override
        public void sendAndShowAgain(String command) {
            commands.add("again: " + command);
        }

        @Override
        public void pictureKnown(Picture picture) {
            pictures.add(picture);
        }

        @Override
        public void outputFailed(String reason) {
            failure = reason;
        }

        String take() {
            String text = String.join(", ", commands);
            commands.clear();
            return text;
        }
    }

    private static final String UPDATE = "pausing_keep_force gamma 0 1, pausing_keep_force panscan 1 1, "
            + "pausing_keep_force panscan 1 1, pausing_keep_force get_property panscan";

    private final FakePlayer player = new FakePlayer();
    private VideoOutput output;

    @Before
    public void reset() {
        OpenGlOutput.reset(true);
    }

    @After
    public void close() {
        if (output != null) {
            output.close();
        }
        OpenGlOutput.reset(true);
    }

    private VideoOutput create(View view, Picture picture, VideoColors colors) {
        output = VideoOutput.create(SETUP, false, 7, view, picture, colors, player);
        return output;
    }

    private static String get(List<String> args, String option) {
        return args.get(args.indexOf(option) + 1);
    }

    /**
     * @return the program that MPlayer would read, without its empty lines.
     */
    private String getProgram() throws IOException {
        String option = get(output.getArgs(), "-vo");
        String name = option.substring(option.indexOf("customprog=") + "customprog=".length());
        // Found from where MPlayer is started
        File file = new File(ProgramFile.getFolder(), name);
        assertEquals(ProgramFile.SIZE, file.length());
        return Files.readString(file.toPath(), StandardCharsets.US_ASCII).replaceAll("\n+", "\n");
    }

    private void assertProgram(Picture picture, VideoColors colors, View view) throws IOException {
        assertEquals(VideoShader.write(picture, colors, view), getProgram());
    }

    /**
     * Black until the pictures are known, and then as they are.
     */
    @Test
    public void testStart() throws Exception {
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        List<String> args = output.getArgs();
        assertEquals("7", get(args, "-wid"));
        assertTrue(get(args, "-vo"), get(args, "-vo").startsWith("gl_nosw:swapinterval=0:"));
        // Nothing is converted by the processor, but what is not YUV
        assertEquals("noformat=rgb24,noformat=rgb32,noformat=0x58595a0c", get(args, "-vf"));
        // Without the program it is black
        assertEquals("-100", get(args, "-contrast"));
        assertEquals("-100", get(args, "-brightness"));
        assertEquals("-100", get(args, "-saturation"));
        assertEquals(VideoShader.BLACK, getProgram());
        assertTrue(output.onLine(CONFIGURED));
        assertProgram(PICTURE, VideoColors.UNKNOWN, View.NORMAL);
        assertEquals(UPDATE, player.take());
        assertEquals(List.of(PICTURE), player.pictures);
        assertFalse(output.onLine("ANS_time_pos=1.0"));
        assertFalse(output.onLine("ID_VIDEO_CODEC=ffh264"));
        // Known from the first moment when it is started again
        output.close();
        create(GRAY, PICTURE, VideoColors.UNKNOWN);
        assertProgram(PICTURE, VideoColors.UNKNOWN, GRAY);
    }

    /**
     * All can be changed without starting MPlayer again. While the last change was
     * not applied, the next ones wait, and just the last of them is done.
     */
    @Test
    public void testChanges() throws Exception {
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        output.onLine(CONFIGURED);
        player.take();
        assertTrue(output.setView(GRAY));
        assertTrue(output.setView(BLUR));
        View zoom = new View(1, true, true, 4, 0.2, 0.3);
        assertTrue(output.setView(zoom));
        assertEquals("", player.take());
        assertProgram(PICTURE, VideoColors.UNKNOWN, View.NORMAL);
        assertTrue(output.onLine("ANS_panscan=1.000000"));
        assertEquals(UPDATE, player.take());
        assertProgram(PICTURE, VideoColors.UNKNOWN, zoom);
        output.onLine("ANS_panscan=1.000000");
        assertEquals("", player.take());
        // Nothing changes
        assertTrue(output.setView(zoom));
        assertEquals("", player.take());
        VideoColors hdr = new VideoColors(9, VideoColors.PQ, 9, 0);
        output.setColors(hdr);
        assertEquals(UPDATE, player.take());
        assertProgram(PICTURE, hdr, zoom);
    }

    /**
     * Changed before MPlayer shows anything: nothing is asked to it, it reads the
     * program when it starts.
     */
    @Test
    public void testChangedBeforeStart() throws Exception {
        create(View.NORMAL, PICTURE, VideoColors.UNKNOWN);
        output.setView(GRAY);
        output.setColors(new VideoColors(1, 1, 1, 1));
        assertEquals("", player.take());
        assertProgram(PICTURE, new VideoColors(1, 1, 1, 1), GRAY);
    }

    /**
     * Until the program is known to work, the first video that must be blurred is
     * also blurred by a filter.
     */
    @Test
    public void testFirstBlur() throws Exception {
        create(BLUR, null, VideoColors.UNKNOWN);
        assertTrue(get(output.getArgs(), "-vf").endsWith(",scale=64:-2,boxblur=1:1"));
        output.onLine("VO: [gl_nosw] 64x36 => 1920x1080 Planar YV12");
        assertProgram(new Picture(64, 36, 16 / 9.0, 8, false), VideoColors.UNKNOWN, BLUR);
        assertTrue(output.setView(new View(1, true, true, 1, 0.5, 0.5)));
        // Can't be undone without starting again
        assertFalse(output.setView(View.NORMAL));
        output.onLine("ANS_panscan=1.000000");
        output.close();
        create(BLUR, null, VideoColors.UNKNOWN);
        assertFalse(get(output.getArgs(), "-vf").contains("blur"));
        assertTrue(output.setView(View.NORMAL));
    }

    @Test
    public void testPictures() {
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        output.onLine("VO: [gl_nosw] 720x576 => 768x576 Planar YV12");
        // After the beginning of a message of a decoder
        output.onLine("[hevc @ 00007ff733941360]VO: [gl_nosw] 320x240 => 320x240 Planar 444P  [flip]");
        output.onLine("VO: [gl_nosw] 128x96 => 128x96 Planar 422P 16-bit little-endian");
        assertEquals(List.of(new Picture(720, 576, 4 / 3.0, 8, false), new Picture(320, 240, 4 / 3.0, 8, true),
                new Picture(128, 96, 4 / 3.0, 16, false)), player.pictures);
    }

    /**
     * What the decoder tells of the colors prevails, and those of the pictures that
     * MPlayer converts from RGB are known.
     */
    @Test
    public void testColors() throws Exception {
        VideoColors ofFile = new VideoColors(1, 1, 1, 0);
        create(View.NORMAL, null, ofFile);
        output.onLine("ID_VIDEO_CODEC=ffmjpeg");
        output.onLine("VO: [gl_nosw] 1440x1080 => 1920x1080 Planar YV12");
        Picture picture = new Picture(1440, 1080, 16 / 9.0, 8, false);
        assertProgram(picture, new VideoColors(1, 1, VideoColors.BT601, VideoColors.FULL), View.NORMAL);
        output.close();
        create(View.NORMAL, null, ofFile);
        output.onLine("ID_VIDEO_CODEC=ffqtrle");
        output.onLine("Could not find matching colorspace - retrying with -vf scale...");
        output.onLine("VO: [gl_nosw] 1440x1080 => 1920x1080 Planar 444P");
        assertProgram(picture, new VideoColors(2, 2, VideoColors.BT601, VideoColors.LIMITED), View.NORMAL);
    }

    /**
     * Uncompressed videos: MPlayer converts some to give them to the output, but
     * just those that are RGB get other colors.
     */
    @Test
    public void testColorsOfUncompressed() throws Exception {
        VideoColors ofFile = new VideoColors(1, 1, 1, 0);
        VideoColors converted = new VideoColors(2, 2, VideoColors.BT601, VideoColors.LIMITED);
        Map<String, VideoColors> colors = Map.of("rawuyvy", ofFile, "rawyuy2", ofFile, "rawnv12", ofFile, "rawbgr24",
                converted, "rawrgb32", converted);
        for (Map.Entry<String, VideoColors> codec : colors.entrySet()) {
            create(View.NORMAL, null, ofFile);
            output.onLine("Could not find matching colorspace - retrying with -vf scale...");
            output.onLine("ID_VIDEO_CODEC=" + codec.getKey());
            output.onLine("VO: [gl_nosw] 1280x720 => 1280x720 Planar 422P");
            assertProgram(new Picture(1280, 720, 16 / 9.0, 8, false), codec.getValue(), View.NORMAL);
            output.close();
        }
    }

    private void assertExposed(boolean exposed) {
        assertEquals(exposed, output.isExposedSince(System.currentTimeMillis()));
        // Not since long ago
        assertFalse(output.isExposedSince(System.currentTimeMillis() - 5000));
    }

    /**
     * The picture on the screen is known to be blurred or gray just when MPlayer
     * answered to the update that made it so.
     */
    @Test
    public void testExposed() throws Exception {
        String answer = "ANS_panscan=1.000000";
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        output.setView(BLUR);
        // Nothing is seen yet
        assertExposed(false);
        output.onLine(CONFIGURED);
        assertExposed(true);
        output.onLine(answer);
        assertExposed(false);
        // Less protected
        output.setView(GRAY);
        assertExposed(false);
        output.onLine(answer);
        output.setView(View.NORMAL);
        output.onLine(answer);
        // The first answer is about another update
        output.setView(new View(1, false, false, 1, 0.5, 0.5));
        assertExposed(false);
        output.setView(BLUR);
        assertExposed(true);
        output.onLine(answer);
        assertExposed(true);
        output.onLine(answer);
        assertExposed(false);
        output.setView(View.NORMAL);
        output.onLine(answer);
        output.setView(GRAY);
        assertExposed(true);
        // Since it was asked, though it is also turned later
        long asked = System.currentTimeMillis();
        Thread.sleep(20);
        output.setView(new View(1, true, false, 1, 0.5, 0.5));
        assertTrue(output.isExposedSince(asked));
        // Not wanted anymore
        output.setView(View.NORMAL);
        assertExposed(false);
        output.close();
        // Blurred since it started
        create(BLUR, null, VideoColors.UNKNOWN);
        output.onLine(CONFIGURED);
        assertExposed(false);
    }

    private int getRangeOfGray(String codec, String format, VideoColors ofFile) {
        create(View.NORMAL, null, ofFile);
        output.onLine("ID_VIDEO_CODEC=" + codec);
        output.onLine("VO: [gl_nosw] 640x480 => 640x480 " + format + " ");
        int range = output.getColors().range();
        output.close();
        return range;
    }

    /**
     * Gray pictures have all the values, but in the formats made for videos, or if
     * the file tells it.
     */
    @Test
    public void testGray() {
        VideoColors limited = new VideoColors(2, 2, 2, VideoColors.LIMITED);
        VideoColors full = new VideoColors(2, 2, 2, VideoColors.FULL);
        for (String format : List.of("Planar Y800", "Planar Y8", "Planar Y8 with alpha", "Planar Y16 little-endian")) {
            assertEquals(format, VideoColors.FULL, getRangeOfGray("rawy800", format, VideoColors.UNKNOWN));
            assertEquals(format, VideoColors.LIMITED, getRangeOfGray("rawy800", format, limited));
            assertEquals(format, VideoColors.LIMITED, getRangeOfGray("ffh264", format, VideoColors.UNKNOWN));
            assertEquals(format, VideoColors.FULL, getRangeOfGray("ffh264", format, full));
        }
        assertEquals(-1, getRangeOfGray("rawi420", "Planar YV12", VideoColors.UNKNOWN));
        assertEquals(-1, getRangeOfGray("rawyvu9", "Planar YVU9", VideoColors.UNKNOWN));
    }

    /**
     * Without OpenGL, or without programs, another output is used from then on.
     */
    @Test
    public void testFailures() {
        for (String line : new String[] { "[gl] fragment program functions missing!",
                "[gl] Error compiling fragment program, make sure your card supports",
                "Error opening/initializing the selected video_out (-vo) device." }) {
            OpenGlOutput.reset(true);
            player.failure = null;
            create(View.NORMAL, null, VideoColors.UNKNOWN);
            assertTrue(output instanceof OpenGlOutput);
            assertFalse(output.onLine("Error constructing the frame RPS."));
            assertEquals(null, player.failure);
            assertTrue(output.onLine(line));
            assertNotNull(player.failure);
            output.close();
            assertTrue(create(View.NORMAL, null, VideoColors.UNKNOWN) instanceof FilterOutput);
        }
    }

    /**
     * One file must not change how all the next ones are shown.
     */
    @Test
    public void testFailureAfterItWorked() {
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        output.onLine(CONFIGURED);
        output.onLine("ANS_panscan=1.000000");
        output.close();
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        assertTrue(output.onLine("[gl] Error compiling fragment program, make sure your card supports"));
        assertNotNull(player.failure);
        output.close();
        assertTrue(create(View.NORMAL, null, VideoColors.UNKNOWN) instanceof OpenGlOutput);
    }

    @Test
    public void testCrash() {
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        assertTrue(output.crashed());
        assertTrue(create(View.NORMAL, null, VideoColors.UNKNOWN) instanceof FilterOutput);
        assertFalse(output.crashed());
        // It worked: something else
        OpenGlOutput.reset(true);
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        output.onLine(CONFIGURED);
        output.onLine("ANS_panscan=1.000000");
        assertFalse(output.crashed());
        output.close();
        // It may be because of the output, but just with this video
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        assertTrue(output.crashed());
        output.close();
        assertTrue(create(View.NORMAL, null, VideoColors.UNKNOWN) instanceof OpenGlOutput);
    }

    /**
     * The threads of some decoders may make it fail with a video. It is still used
     * for the others.
     */
    @Test
    public void testNotUsed() {
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        output.onLine("[gl] Could not set GL context!");
        output.onLine("FATAL: Cannot initialize video driver.");
        assertEquals(null, player.failure);
        output.onLine("FATAL: Could not initialize video filters (-vf) or video output (-vo).");
        assertNotNull(player.failure);
        output.close();
        assertTrue(create(View.NORMAL, null, VideoColors.UNKNOWN) instanceof OpenGlOutput);
    }

    /**
     * The output asked by the user is used, with the filters.
     */
    @Test
    public void testOtherOutput() {
        MPlayerSetup setup = new MPlayerSetup("mplayer", null, true, List.of("-vo", "null"));
        output = VideoOutput.create(setup, false, 7, View.NORMAL, null, VideoColors.UNKNOWN, player);
        assertTrue(output instanceof FilterOutput);
        output = VideoOutput.create(SETUP, true, 7, View.NORMAL, null, VideoColors.UNKNOWN, player);
        assertTrue(output instanceof FilterOutput);
    }

    @Test
    public void testFilters() {
        OpenGlOutput.reset(false);
        create(View.NORMAL, null, VideoColors.UNKNOWN);
        assertEquals("direct3d,gl,", get(output.getArgs(), "-vo"));
        assertEquals("eq2", get(output.getArgs(), "-vf"));
        // The colors are removed when it starts, or then
        assertTrue(output.setView(GRAY));
        assertEquals("", player.take());
        output.started();
        assertEquals("again: saturation -100 1", player.take());
        assertTrue(output.setView(View.NORMAL));
        assertEquals("again: saturation 0 1", player.take());
        // Not needed for the zoom, which it does not have
        assertTrue(output.setView(new View(0, false, false, 2, 0.5, 0.5)));
        assertEquals("", player.take());
        // Needs to be started again
        assertFalse(output.setView(BLUR));
        assertFalse(output.setView(View.NORMAL.withRotation(1)));
        create(View.NORMAL.withRotation(1), null, VideoColors.UNKNOWN);
        assertEquals("rotate=1,eq2", get(output.getArgs(), "-vf"));
        output.onLine("VO: [direct3d] 1080x1440 => 1080x1920 Planar YV12");
        assertEquals(new Picture(1440, 1080, 16 / 9.0, 8, false), player.pictures.get(0));
        assertEquals("flip,mirror,eq2=1:1:0:0", FilterOutput.getFilters(GRAY.withRotation(2)));
        assertEquals("rotate=2,eq2,scale=64:-2,boxblur=1:1", FilterOutput.getFilters(BLUR.withRotation(-1)));
    }
}
