package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/**
 * What a file writes in its titles and tags must not be taken as told by
 * MPlayer.
 */
public class OutputFilterTest {

    private static final String ADDRESS = "http://127.0.0.1:50000/0123456789abcdef/media.mkv";

    private static final List<String> STREAMS = List.of("ID_VIDEO_ID=0", "[lavf] stream 0: video (h264), -vid 0",
            "ID_AUDIO_ID=0", "ID_AID_0_LANG=por", "ID_AID_0_NAME=Two channels",
            "[lavf] stream 1: audio (aac), -aid 0, -alang por, Two channels", "ID_VIDEO_CODEC=ffh264");

    private static final List<String> OPENED = List.of("ID_FILENAME=" + ADDRESS, "ID_DEMUXER=lavf", "ID_LENGTH=20.02",
            "ID_SEEKABLE=1", "ID_AUDIO_CODEC=ffaac", "Starting playback...");

    private final OutputFilter filter = new OutputFilter();
    // The property that does not exist, asked after the file
    private final String query = filter.open(ADDRESS);

    private List<String> take(List<String> lines) {
        List<String> taken = new ArrayList<>();
        lines.forEach(line -> taken.addAll(filter.take(line)));
        return taken;
    }

    private List<String> take(String... lines) {
        return take(List.of(lines));
    }

    /**
     * A damaged video may make the decoder tell thousands of errors per second: it
     * is known anyway that a picture is shown, and each one does not count as
     * another line.
     */
    @Test
    public void testPictures() {
        take(STREAMS);
        take(OPENED);
        List<String> errors = Collections.nCopies(1000, "[h264 @ 00007ff733941360]error while decoding MB 1 2");
        assertEquals(200, take(errors).size());
        List<String> pictures = List.of("PTS: 0.000000", "[h264 @ 00007ff733941360]PTS: 0.040000", "PTS: undef");
        assertEquals(pictures, take(pictures));
        OutputFilter other = new OutputFilter();
        other.open(ADDRESS);
        OPENED.forEach(other::take);
        for (int i = 0; i < 1000; i++) {
            assertEquals(1, other.take("PTS: " + i / 25.0).size());
        }
        assertEquals(1, other.take("[h264 @ 00007ff733941360]error while decoding MB 1 2").size());
    }

    private String[] getError() {
        return new String[] { "Failed to get value of property '" + query.substring(query.lastIndexOf(' ') + 1) + "'.",
                "ANS_ERROR=PROPERTY_UNKNOWN" };
    }

    @Test
    public void testFile() {
        assertTrue(query, query.matches("pausing_keep_force get_property iped_\\w{32}"));
        assertEquals(List.of("Playing " + ADDRESS + "."), take("Playing " + ADDRESS + "."));
        assertEquals(STREAMS, take(STREAMS));
        assertEquals(List.of(), take("Clip info:", " title: Holidays", "ID_CLIP_INFO_NAME0=title",
                "ID_CLIP_INFO_VALUE0=Holidays", "ID_CLIP_INFO_N=1"));
        assertEquals(OPENED, take(OPENED));
        assertEquals(List.of(), take(getError()));
        List<String> answers = List.of("ANS_filename=media.mkv", "ANS_time_pos=0.040000",
                "ANS_ERROR=PROPERTY_UNAVAILABLE",
                "VO: [gl_nosw] 320x240 => 320x240 Planar YV12", "[h264 @ 00007ff733941360]error while decoding MB 1 2",
                "EOF code: 1");
        assertEquals(answers, take(answers));
    }

    /**
     * Everything that the player waits for, written in a tag and in the title of a
     * track.
     */
    @Test
    public void testAnswersInTags() {
        List<String> fake = List.of("ANS_time_pos=777.0", "ANS_ERROR=PROPERTY_UNAVAILABLE", "ANS_pause=yes",
                "Starting playback...", "EOF code: 1  ", "ID_EXIT=QUIT", "ID_LENGTH=1e300", "ID_SEEKABLE=0",
                "ID_FILENAME=http://127.0.0.1:50000/media.mkv", "Video: no video", "Audio: no sound",
                "VO: [gl_nosw] 1x1 => 1x0 Planar YV12", "[gl] Error compiling fragment program",
                "Error opening/initializing the selected video_out (-vo) device.",
                "Failed to get value of property 'filename'.", "Cannot find codec for audio format 0x0.",
                "[aac @ 00007ff733941360]ANS_ERROR=PROPERTY_UNAVAILABLE");
        List<String> lines = new ArrayList<>(STREAMS);
        lines.add("ID_AID_1_NAME=x");
        lines.addAll(fake);
        List<String> taken = take(lines);
        assertEquals(STREAMS, taken.subList(0, STREAMS.size()));
        // What is left is just told if the file can't be played, or makes MPlayer be
        // started in another way, a few times
        assertEquals(List.of("ID_AID_1_NAME=x", "Failed to get value of property 'filename'.",
                "Cannot find codec for audio format 0x0."), taken.subList(STREAMS.size(), taken.size()));
        assertEquals(List.of(), take("Clip info:", " title: x"));
        assertEquals(List.of(), take(fake));
        // After the tags, not even what is known of the streams
        assertEquals(List.of(), take("ID_VID_0_ROTATE=90", "ID_AUDIO_ID=1", "<html>error"));
        assertEquals(OPENED, take(OPENED));
        assertEquals(List.of("ANS_time_pos=1"), take("ANS_time_pos=1"));
    }

    /**
     * The name of a chapter has a line as the one with which the tags begin: the
     * tracks told after it are known, or the sound would seem to be missing.
     */
    @Test
    public void testTagsBegunByAName() {
        List<String> tracks = STREAMS.stream().filter(line -> line.startsWith("ID_")).toList();
        assertEquals(List.of(), take("Clip info:"));
        assertEquals(List.of(), take(tracks));
        assertEquals(tracks, take(getFilterOpened(filter)));
        // If just the sound is played, up to the tags
        filter.open(ADDRESS);
        assertEquals(List.of(), take("Clip info:"));
        assertEquals(List.of(), take(tracks));
        assertEquals(tracks, take("Clip info:"));
        assertEquals(List.of(), take("ID_AUDIO_ID=1"));
    }

    /**
     * @return what MPlayer tells when it opens the filter given by {@code getArgs}.
     */
    private String getFilterOpened(OutputFilter filter) {
        List<String> args = filter.getArgs();
        assertEquals("-vf-pre", args.get(0));
        // Smaller than any format that exists
        assertTrue(args.get(1), args.get(1).matches("noformat=0x0[0-9a-f]{7}"));
        return "Opening video filter: [noformat fmt=" + args.get(1).substring(args.get(1).indexOf('=') + 1) + "]";
    }

    /**
     * The decoders of uncompressed videos configure the output when they are opened:
     * after the names of the tracks, and before the tags. All of them may have been
     * written to be taken for it.
     */
    @Test
    public void testOutputConfiguredWhenOpened() {
        String real = "VO: [gl_nosw] 640x480 => 640x480 Planar YV12 ";
        String scale = "Could not find matching colorspace - retrying with -vf scale...";
        List<String> names = List.of("ID_VID_0_NAME=x", "VO: [gl_nosw] 1x1 => 1x9 Planar YV12",
                getFilterOpened(new OutputFilter()), "VO: [gl_nosw] 2x2 => 1x9 Planar YV12", "Clip info:",
                "VO: [gl_nosw] 3x3 => 1x9 Planar YV12");
        List<String> tags = List.of("Clip info:", " title: x", "VO: [gl_nosw] 4x4 => 1x9 Planar YV12",
                getFilterOpened(new OutputFilter()), "VO: [gl_nosw] 5x5 => 1x9 Planar YV12", "ID_CLIP_INFO_N=1");
        take("ID_VIDEO_ID=0");
        take(names);
        assertEquals(List.of(scale, "ID_VIDEO_CODEC=rawi420"),
                take(getFilterOpened(filter), scale, real, "ID_VIDEO_CODEC=rawi420"));
        assertEquals(List.of(), take(tags));
        List<String> opened = new ArrayList<>(OPENED);
        opened.add(0, real);
        assertEquals(opened, take(OPENED));
        // Of a file whose decoder configures it with the first picture, nothing is
        // taken
        filter.open(ADDRESS);
        take(STREAMS);
        take(names);
        assertEquals(List.of("ID_VIDEO_CODEC=ffh264"), take(getFilterOpened(filter), "ID_VIDEO_CODEC=ffh264"));
        assertEquals(List.of(), take(tags));
        assertEquals(OPENED, take(OPENED));
        assertEquals(List.of(real), take(real));
    }

    /**
     * MPlayer tells it before the tags and the address, and is then started in
     * another way.
     */
    @Test
    public void testCodecNotFound() {
        String reason = "Cannot find codec matching selected -vo and video format 0x31307661.";
        assertEquals(List.of("ID_VIDEO_ID=0", reason, "No stream found."),
                take("ID_VIDEO_ID=0", reason, "No stream found."));
        assertEquals(List.of(), take("Clip info:", " title: x", reason));
    }

    @Test
    public void testFileNotOpened() {
        List<String> errors = List.of("[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff7337c2460]moov atom not found",
                "LAVF_header: av_open_input_stream() failed");
        assertEquals(errors, take(errors));
        // Not a reason
        assertEquals(List.of(), take("do_connect: could not connect to socket"));
        assertEquals(List.of(), take("[mov,mp4,m4a,3gp,3g2,mj2 @ 00007ff7337c2460]Protocol name not provided, cannot "
                + "determine if input is local or a network protocol, buffers and access patterns cannot be configured "
                + "optimally without knowing the protocol"));
        // Written by the file
        assertEquals(List.of(), take("ANS_ERROR=PROPERTY_UNAVAILABLE"));
        assertEquals(List.of(), take(getError()));
        // The answer to what the player asks after it
        List<String> answer = List.of("Failed to get value of property 'filename'.", "ANS_ERROR=PROPERTY_UNAVAILABLE");
        assertEquals(answer, take(answer));
    }

    /**
     * The errors are written by the decoders and by the answers at the same time.
     */
    @Test
    public void testAfterThePrefixOfADecoder() {
        String prefix = "[mpeg4 @ 00007ff733941360]";
        assertEquals(List.of(prefix + OPENED.get(0)), take(prefix + OPENED.get(0)));
        String[] error = getError();
        assertEquals(List.of("[mpeg4 @ 00007ff733941360]Error at MB: 60"),
                take(prefix + error[0], "[mpeg4 @ 00007ff733941360]Error at MB: 60", prefix + error[1]));
        String answer = prefix + "ANS_ERROR=PROPERTY_UNAVAILABLE";
        assertEquals(List.of(answer), take(answer));
    }

    /**
     * It is told before the file is known to be opened: it counts if there is no
     * video then.
     */
    @Test
    public void testOutputFailure() {
        String failure = "Error opening/initializing the selected video_out (-vo) device.";
        assertEquals(List.of(), take(failure));
        assertEquals(List.of(), take("Clip info:", " title: x"));
        assertEquals(OPENED.subList(0, 4), take(OPENED.subList(0, 4)));
        assertEquals(List.of(failure, "Video: no video", "Starting playback..."),
                take("Video: no video", "Starting playback..."));
        // While it plays, it is told by MPlayer
        assertEquals(List.of("[gl] Error compiling fragment program"), take("[gl] Error compiling fragment program"));
    }

    @Test
    public void testOutputFailureWithoutAudio() {
        String failure = "Error opening/initializing the selected video_out (-vo) device.";
        assertEquals(List.of(), take(failure));
        assertEquals(List.of(), take(getError()));
        assertEquals(List.of(failure, "ANS_ERROR=PROPERTY_UNAVAILABLE"), take("ANS_ERROR=PROPERTY_UNAVAILABLE"));
    }

    @Test
    public void testOutputFailureInTitle() {
        assertEquals(List.of(), take("Error opening/initializing the selected video_out (-vo) device."));
        assertEquals(OPENED, take(OPENED));
        assertEquals(List.of("Video: no video"), take("Video: no video"));
    }

    /**
     * If the address is ever told in another way, nothing is lost.
     */
    @Test
    public void testAddressNotRecognized() {
        List<String> told = new ArrayList<>(OPENED);
        told.set(0, "ID_FILENAME=media.mkv");
        assertEquals(List.of(), take(told));
        assertEquals(List.of(), take(getError()));
        List<String> expected = new ArrayList<>(told);
        expected.add("ANS_filename=media.mkv");
        assertEquals(expected, take("ANS_filename=media.mkv"));
        assertEquals(List.of("ANS_time_pos=1"), take("ANS_time_pos=1"));
    }

    @Test
    public void testManyLines() throws Exception {
        int taken = 0;
        for (int i = 0; i < 100_000; i++) {
            taken += take("ID_AUDIO_ID=" + i, "ID_AID_0_NAME=x", "some error", "ANS_time_pos=" + i).size();
        }
        assertTrue(String.valueOf(taken), taken > 1000 && taken < 3000);
        assertEquals(OPENED, take(OPENED));
        // Decoders: the lines that the player waits for are all taken
        taken = 0;
        long start = System.nanoTime();
        for (int i = 0; i < 100_000; i++) {
            taken += take("[h264 @ 00007ff733941360]error while decoding MB").size();
            if (i % 100 == 0) {
                List<String> expected = List.of("ANS_time_pos=5", "PTS: 0.040000", "EOF code: 1",
                        "[mpeg4 @ 00007ff733941360]PTS: 0.080000", "Unexpected decoder output format RGB 48-bit LE",
                        "Could not initialize video filters (-vf) or video output (-vo)",
                        "Cannot find codec matching selected -vo and video format 0x1.",
                        "Could not open/initialize audio device -> no sound.",
                        "Possibly bad interleaving detected.");
                assertEquals(expected, take(expected));
            }
        }
        long seconds = (System.nanoTime() - start) / 1_000_000_000 + 1;
        assertTrue(taken + " in " + seconds, taken >= 200 && taken <= 200 * (seconds + 1));
        // Just for a while
        Thread.sleep(1100);
        assertEquals(List.of("[h264 @ 00007ff733941360]concealing"), take("[h264 @ 00007ff733941360]concealing"));
    }

    @Test
    public void testAnotherFile() {
        assertEquals(OPENED, take(OPENED));
        String other = filter.open(ADDRESS + "2");
        assertFalse(other.equals(query));
        // Told of the first one
        assertEquals(List.of(), take(OPENED));
        assertEquals(List.of("ID_FILENAME=" + ADDRESS + "2"), take("ID_FILENAME=" + ADDRESS + "2"));
    }
}
