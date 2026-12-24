package iped.viewers.mplayer;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Takes out of what MPlayer prints the lines that the file being played could
 * have written.
 * <p>
 * MPlayer prints the titles and tags of a file as they are, with their line
 * breaks, among its own messages: a file could answer in the place of MPlayer,
 * e.g. that it can't be played, or make it be started again and again. But it
 * can't know the address given to MPlayer to read it, which MPlayer tells just
 * after them, nor the name of a property that does not exist, which is asked to
 * know when MPlayer finished trying to open the file. So, until one of them is
 * told, just the lines that are expected before are taken.
 * <p>
 * Between the names of the tracks and the tags, MPlayer opens the decoder of the
 * video. Those of uncompressed videos configure the video output just then, and
 * it is not told again. To know that it was not told by the file, a filter with
 * a number that it can't know is given to MPlayer, which tells the filters that
 * it opens before the decoder.
 * <p>
 * It also limits the lines taken: a file may have millions of them in its tags,
 * and a damaged one makes the decoders print thousands of errors per second.
 */
final class OutputFilter {

    /**
     * What MPlayer tells of the streams of a file before its address.
     */
    private static final Pattern STREAM = Pattern
            .compile("ID_(VIDEO|AUDIO)_ID=\\d{1,9}|ID_(VID|AID)_\\d{1,9}_(ROTATE|LANG|NAME)=.*|ID_VIDEO_CODEC=\\w+");

    /**
     * Most lines taken while a file is opened: of its streams, of which there are up
     * to 256 of a kind, and other ones.
     */
    private static final int MAX_STREAM_LINES = 2000;
    private static final int MAX_LINES = 500;

    /**
     * Most lines taken per second of those that the player does not wait for.
     */
    private static final int MAX_RATE = 200;
    private static final long SECOND = 1_000_000_000;

    /**
     * What is told about any file, and seems to be the reason if one can't be
     * played: by FFmpeg about MP4 files, as it does not know from where they are
     * read, and on Linux by the library of the infrared remote controls.
     */
    private static final String[] USUAL_NOTICES = { "Protocol name not provided, cannot determine if input is local",
            "do_connect: could not connect to socket" };

    private static final String FILTER = "Opening video filter: ";
    private static final String TAGS = "Clip info:";
    private static final String OUTPUT = "VO: [";

    private static final SecureRandom RANDOM = new SecureRandom();

    // A format that does not exist: those that do have a letter in the first byte
    private final String mark = String.format("0x%08x", 1 + RANDOM.nextInt(0x0FFFFFFF));

    // What MPlayer tells when it opened the file, and when the unknown property is
    // asked
    private String opened;
    private String unknown;

    private boolean opening;
    // The decoder of the video is being opened: nothing comes from the file
    private boolean decoder;
    // How the output was configured then
    private String configured;
    // The tags are being told
    private boolean tags;
    // What came after the last beginning of the tags and seems to be about streams
    private final List<String> doubtful = new ArrayList<>();
    // The error about the unknown property comes next
    private boolean error;
    // It was asked, and the file was not told to be opened
    private boolean asked;
    private int streamLines;
    private int otherLines;
    // Not taken, unless MPlayer opened the file and did not tell it as expected
    private final List<String> held = new ArrayList<>();
    // The first line that tells that the video output does not work. If it is from
    // MPlayer, the video is not shown
    private String outputFailure;

    private long second = System.nanoTime();
    private int rate;

    /**
     * @return arguments of MPlayer: a filter that refuses a format that no video
     * has.
     */
    List<String> getArgs() {
        return List.of("-vf-pre", "noformat=" + mark);
    }

    /**
     * A file is given to MPlayer.
     *
     * @return a command to be sent just after it, which does not end a pause.
     */
    synchronized String open(String address) {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        String property = "iped_" + HexFormat.of().formatHex(bytes);
        opened = "ID_FILENAME=" + address;
        unknown = "Failed to get value of property '" + property + "'.";
        opening = true;
        tags = error = asked = decoder = false;
        streamLines = otherLines = 0;
        held.clear();
        doubtful.clear();
        outputFailure = null;
        configured = null;
        return "pausing_keep_force get_property " + property;
    }

    /**
     * @param line
     *            printed by MPlayer.
     * @return the lines to be taken now: usually it, or none.
     */
    synchronized List<String> take(String line) {
        // It may come after the beginning of a message of a decoder
        if (unknown != null && line.endsWith(unknown)) {
            error = true;
            asked = opening;
            return List.of();
        }
        String text = MPlayerClient.withoutPrefix(line);
        if (error && text.startsWith("ANS_ERROR")) {
            error = false;
            return List.of();
        }
        for (String notice : USUAL_NOTICES) {
            if (text.contains(notice)) {
                return List.of();
            }
        }
        return opening ? takeOpening(line, text) : takePlaying(line, text);
    }

    private List<String> takeOpening(String line, String text) {
        if (line.endsWith(opened)) {
            opening = false;
            held.clear();
            return configured == null ? List.of(line) : List.of(configured, line);
        }
        if (text.startsWith(FILTER) && text.contains(mark)) {
            // Whatever the names of the chapters and tracks were
            decoder = true;
            tags = false;
            streamLines = otherLines = 0;
            return takeDoubtful();
        }
        if (asked && text.startsWith("ANS_")) {
            // The answer to what the player asked after it
            opening = false;
            List<String> taken = new ArrayList<>();
            if (!text.startsWith("ANS_ERROR")) {
                taken.addAll(held);
            } else if (outputFailure != null) {
                taken.add(outputFailure);
            }
            held.clear();
            outputFailure = null;
            taken.add(line);
            return taken;
        }
        if (text.startsWith(TAGS)) {
            tags = true;
            decoder = false;
            return takeDoubtful();
        }
        if (decoder && text.contains(OUTPUT)) {
            configured = line;
        }
        if (OpenGlOutput.isFailure(text)) {
            if (outputFailure == null) {
                outputFailure = line;
            }
        } else if (STREAM.matcher(text).matches() || StartOptions.isReason(text)) {
            if (tags) {
                if (doubtful.size() < MAX_STREAM_LINES) {
                    doubtful.add(line);
                }
                return List.of();
            }
            return ++streamLines <= MAX_STREAM_LINES ? List.of(line) : List.of();
        } else if (isExpected(text)) {
            if (held.size() < MAX_LINES) {
                held.add(line);
            }
        } else if (!tags && ++otherLines <= MAX_LINES) {
            return List.of(line);
        }
        return List.of();
    }

    /**
     * What seemed to be in the tags came before them: their beginning was written in
     * a name of the file, of a chapter or a track, not told by MPlayer.
     */
    private List<String> takeDoubtful() {
        List<String> taken = List.copyOf(doubtful);
        doubtful.clear();
        return taken;
    }

    private List<String> takePlaying(String line, String text) {
        if (outputFailure != null) {
            String failure = outputFailure;
            if (text.startsWith("Video: no video")) {
                outputFailure = null;
                return List.of(failure, line);
            }
            if (text.startsWith("Starting playback")) {
                outputFailure = null;
            }
        }
        return isExpected(text) || text.startsWith(MPlayerClient.PICTURE) || OpenGlOutput.isFailure(text) || isAllowed()
                ? List.of(line)
                : List.of();
    }

    /**
     * @return if a line has something that the player waits for.
     */
    private static boolean isExpected(String text) {
        return text.startsWith("ANS_") || text.startsWith("ID_") || text.startsWith("EOF code:")
                || text.startsWith("Starting playback") || text.startsWith("Video: no ")
                || text.startsWith("Audio: no ") || text.startsWith("Could not open/initialize audio device")
                || text.contains(OUTPUT)
                || text.startsWith(MPlayerClient.NO_PICTURES_AHEAD) || text.contains(MPlayerClient.PICTURE)
                || StartOptions.isReason(text);
    }

    private boolean isAllowed() {
        long now = System.nanoTime();
        if (now - second > SECOND) {
            second = now;
            rate = 0;
        }
        return ++rate <= MAX_RATE;
    }
}
