package iped.viewers.mplayer;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How MPlayer is started for a file. The first time it is as for any other. If
 * MPlayer tells that it can't show the file like that, or shows nothing, or
 * crashes, it is started again in another way, chosen by what it told:
 * <ul>
 * <li>With a list of codecs that has those of its FFmpeg that its own list lacks
 * (VP9 and Opus in MP4 are some), and the kinds of pictures it does not expect
 * from the others.
 * <li>Without frame threads, for the decoders that crash with them (DV is one),
 * and if the packets of the video are not its frames.
 * <li>With the next video stream, if the first one is empty or it is the cover
 * of the file, and with the next audio stream, if the first one can't be
 * decoded.
 * <li>Showing also what is before the first key frame, or if there is none.
 * <li>With one thread and reading as far as needed, for slides with audio.
 * <li>With a decoder of H.264 that holds more frames than the stream declares,
 * if they are too few to show all its frames.
 * </ul>
 * So the usual files, which need nothing of this, do not pay for it.
 * <p>
 * MPEG transport streams are read with an option of their own from the first
 * time, to go on after damaged parts.
 * <p>
 * Always just the demuxers of FFmpeg are used (which also tell the right
 * duration of MPEG-TS and MPEG-PS files and seek in them), without the protocols
 * they could use to open other files and addresses.
 */
final class StartOptions {

    /**
     * Video codecs of MPlayer whose decoder in FFmpeg begins several frames at the
     * same time, from the first ones. MPlayer gives them its own buffers for the
     * pictures, and it crashes at random if two threads ask for one: the frame
     * threads must be off. And VP9, as its packets may have a second frame that is
     * not shown, which MPlayer does not know: with frame threads it tells some
     * frames with the time of the one before or after them.
     */
    private static final Set<String> ONE_FRAME = Set.of("ffvp9", "ffdv", "ffdnxhd", "ffhuffyuv", "ffffvhuff", "ffhymt",
            "ffutvideo", "fflagarith", "fffraps", "ffjpeg2000", "ffsheer", "ffaic", "ffdxv", "ffhap", "ffv210",
            "ffv410", "ffzlib", "ffmszh", "fftiff", "ffvble", "ffylc", "ffcanopushqx", "ffcanopusll", "ffpxlt",
            "ffxtor", "ffmdec", "ffmagicyuv", "ffnotchlc", "ffspeedhq");

    /**
     * Codecs of the pictures that go with audio or video, as covers, by their names
     * in FFmpeg. In MPlayer they have "ff" before them.
     */
    private static final Set<String> COVERS = Set.of("mjpeg", "png", "bmp", "gif", "tiff", "webp");

    /**
     * What it tells of each stream before the first one is played, e.g. "[lavf]
     * stream 0: video (mjpeg), -vid 0".
     */
    private static final Pattern VIDEO_STREAM = Pattern
            .compile("\\[lavf\\] stream \\d{1,9}: video \\((\\w+)\\), -vid (\\d{1,9})\\b.*");

    /**
     * Most video streams, and most audio streams, tried until one is played. A file
     * may have 256 of them, and MPlayer is started for each one.
     */
    private static final int MAX_STREAMS = 8;

    /**
     * Frames per second that MPlayer tells for a stream with just a cover.
     */
    private static final String COVER_RATE = "ID_VIDEO_FPS=90000.";

    private static final String AUDIO_ID = "ID_AUDIO_ID=";
    private static final String VIDEO_ID = "ID_VIDEO_ID=";
    private static final String VIDEO_RATE = "ID_VIDEO_FPS=";
    private static final String VIDEO_CODEC = "ID_VIDEO_CODEC=";
    private static final String NO_WIDTH = "ID_VIDEO_WIDTH=0";

    /**
     * Decoders of uncompressed videos that are not used, as MPlayer has others for
     * the same ones. The first four turn the pictures, but FFmpeg already tells
     * those that are stored upside down. The other two take the colors from wrong
     * places.
     */
    private static final String WRONG_DECODERS = "-rawbgr32flip,-rawbgr24flip,-rawbgr16flip,-rawbgr15flip,"
            + "-raw422P,-raw444P,";

    /**
     * What MPlayer tells if its list of codecs lacks the one of the video.
     */
    private static final String UNKNOWN_VIDEO = "Cannot find codec matching selected -vo and video format";
    private static final String UNKNOWN_AUDIO = "Cannot find codec for audio format";

    /**
     * What it tells before that if the list has it, but the stream can't be decoded.
     */
    private static final String FAILED_AUDIO = "ADecoder init failed";

    /**
     * What it tells if a decoder gives a kind of picture that is not in the list.
     */
    private static final String UNKNOWN_PICTURE = "Unexpected decoder output format";

    /**
     * What it tells if the output of the video could not be used: some decoders ask
     * for it from several threads when they start, and OpenGL works in one.
     */
    private static final String OUTPUT_NOT_USED = "Could not initialize video filters (-vf) or video output (-vo)";

    /**
     * How far FFmpeg looks for the next packet of an MPEG transport stream after a
     * damaged part, in bytes: usually it takes one of 64 KB for the end of the file.
     * Its other demuxers, and those of other versions, may not know the option.
     */
    private static final String FAR_PACKETS = ",resync_size=" + (256 << 20);
    private static final String UNKNOWN_OPTION = "Unknown option resync_size";

    private final int threads;
    private final File codecs;

    private boolean farPackets;
    // If the frame threads are off, if they must be with this file, and if it was
    // already tried after a failure
    private boolean oneFrame;
    private boolean oneFrameNeeded;
    private boolean oneFrameTried;
    private boolean waitKeyFrame = true;
    private boolean moreCodecs;
    private boolean slides;
    private int heldFrames;
    // Numbers of the video and audio streams, or -1 for the first ones, and how
    // many were tried
    private int video = -1;
    private int videosTried = 1;
    private int audio = -1;
    private int audiosTried = 1;
    private boolean audioChosen;
    // If the other ways were tried, and none showed anything
    private boolean allTried;

    // Told by MPlayer about the file: the numbers of its streams, of those that are
    // covers, and the codec of the video chosen
    private final TreeSet<Integer> videos = new TreeSet<>();
    private final TreeSet<Integer> covers = new TreeSet<>();
    private final TreeSet<Integer> audios = new TreeSet<>();
    private String codec = "";
    // If the audio could not be decoded since it was started
    private boolean audioFailed;

    /**
     * @param threads
     *            of the decoder.
     * @param codecs
     *            the list with more codecs, or null.
     */
    StartOptions(int threads, File codecs) {
        this.threads = threads;
        this.codecs = codecs;
    }

    /**
     * @return the arguments to start MPlayer.
     */
    List<String> getArgs() {
        List<String> args = new ArrayList<>(List.of("-demuxer", "lavf", "-lavfdopts",
                "o=protocol_whitelist=none" + (farPackets ? FAR_PACKETS : ""),
                // With the low delay flag FFmpeg does not use frame threads, just slice ones
                "-lavdopts", "threads=" + getThreads() + (waitKeyFrame ? ":wait_keyframe" : "") + getDecoderOptions(),
                "-vc", WRONG_DECODERS));
        if (slides) {
            args.add("-ni");
        }
        if (moreCodecs) {
            args.add("-codecs-file");
            args.add(codecs.getPath());
        }
        if (video >= 0) {
            args.add("-vid");
            args.add(String.valueOf(video));
        }
        if (audio >= 0) {
            args.add("-aid");
            args.add(String.valueOf(audio));
        }
        audioFailed = false;
        return args;
    }

    private String getDecoderOptions() {
        List<String> options = new ArrayList<>();
        if (oneFrame) {
            options.add("flags=+low_delay");
        }
        if (heldFrames > 0) {
            options.add("has_b_frames=" + heldFrames);
        }
        return options.isEmpty() ? "" : ":o=" + String.join(",", options);
    }

    private int getThreads() {
        return slides ? 1 : threads;
    }

    /**
     * @return if there is less than a picture per second, and MPlayer reads as far
     *         as needed for the next one.
     */
    boolean isSlides() {
        return slides;
    }

    /**
     * @return the number of frames that the decoder begins at the same time, each
     *         one in a thread: it gives the first one after it has them all.
     */
    int getFrameThreads() {
        return oneFrame ? 1 : getThreads();
    }

    /**
     * The file is an MPEG transport stream: goes on after its damaged parts.
     */
    void setFarPackets() {
        farPackets = true;
    }

    /**
     * Sets what the header of the file tells about its decoder.
     *
     * @return if MPlayer must be started again for it.
     */
    boolean setHeader(VideoHeaderReader.Header header) {
        boolean changed = heldFrames != header.heldFrames();
        heldFrames = header.heldFrames();
        return header.oneFrame() && needOneFrame() || changed;
    }

    /**
     * @return the number of the video stream chosen, or -1 if it is the first one.
     */
    int getVideo() {
        return video;
    }

    /**
     * @return the number of the audio stream chosen, or -1 if it is the first one.
     */
    int getAudio() {
        return audio;
    }

    /**
     * The user chose an audio stream: no other is played instead of it.
     */
    void setAudioChosen() {
        audioChosen = true;
    }

    /**
     * @param line
     *            told by MPlayer.
     * @return if it must be started again, with other options.
     */
    boolean mustRestart(String line) {
        if (line.startsWith("ID_")) {
            if (line.startsWith(VIDEO_ID)) {
                add(videos, line.substring(VIDEO_ID.length()).trim());
            } else if (line.startsWith(AUDIO_ID)) {
                add(audios, line.substring(AUDIO_ID.length()).trim());
            } else if (line.startsWith(VIDEO_CODEC)) {
                codec = line.substring(VIDEO_CODEC.length()).trim();
                return ONE_FRAME.contains(codec) && needOneFrame();
            } else if (line.startsWith(COVER_RATE)) {
                // Some audio files have several covers: the first one is shown then
                return COVERS.contains(codec.replaceFirst("^ff", "")) && chooseNextVideo(covers);
            } else if (line.startsWith(VIDEO_RATE)) {
                return !slides && !audios.isEmpty() && isLessThanOne(line.substring(VIDEO_RATE.length()).trim())
                        && setSlides();
            } else if (line.equals(NO_WIDTH)) {
                return chooseNextVideo(Set.of());
            }
            return false;
        }
        Matcher stream = VIDEO_STREAM.matcher(line);
        if (stream.matches()) {
            if (COVERS.contains(stream.group(1))) {
                covers.add(Integer.valueOf(stream.group(2)));
            }
            return false;
        }
        if (line.startsWith(UNKNOWN_VIDEO)) {
            return addCodecs() || chooseNextVideo(Set.of());
        }
        if (line.contains(OUTPUT_NOT_USED)) {
            return onCrash();
        }
        if (line.contains(UNKNOWN_OPTION) && farPackets) {
            // Its demuxer is another one
            farPackets = false;
            return true;
        }
        if (line.startsWith(FAILED_AUDIO)) {
            audioFailed = true;
            return false;
        }
        if (line.startsWith(UNKNOWN_AUDIO)) {
            return !audioFailed && addCodecs() || chooseNextAudio();
        }
        return line.startsWith(UNKNOWN_PICTURE) && addCodecs();
    }

    /**
     * @return if a line, besides those with information, may be a reason to start
     *         MPlayer again.
     */
    static boolean isReason(String line) {
        return line.startsWith(UNKNOWN_VIDEO) || line.startsWith(UNKNOWN_AUDIO) || line.startsWith(UNKNOWN_PICTURE)
                || line.contains(OUTPUT_NOT_USED);
    }

    private static boolean isLessThanOne(String rate) {
        try {
            double value = Double.parseDouble(rate);
            return value > 0 && value < 1;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private boolean setSlides() {
        slides = true;
        return true;
    }

    private static void add(TreeSet<Integer> streams, String id) {
        try {
            streams.add(Integer.valueOf(id));
        } catch (NumberFormatException e) {
            // Not used
        }
    }

    /**
     * No picture was shown, and MPlayer did not tell why.
     *
     * @param hasAudio
     *            if it plays the audio.
     * @return if it must be started again, with other options.
     */
    boolean onNothingShown(boolean hasAudio) {
        if (allTried) {
            return false;
        }
        boolean changed = waitKeyFrame;
        waitKeyFrame = false;
        changed |= addCodecs();
        if (changed || chooseNextVideo(Set.of())) {
            return true;
        }
        // As usual again: maybe its video just begins later than its audio
        allTried = true;
        waitKeyFrame = true;
        video = -1;
        return hasAudio;
    }

    /**
     * @return if there are other options for a file of which nothing was shown.
     */
    boolean hasAnotherWay() {
        return !allTried && (waitKeyFrame || !moreCodecs && codecs != null
                || getNext(videos, Set.of(), video, videosTried) >= 0);
    }

    /**
     * MPlayer crashed, or could not use its output for the video.
     *
     * @return if other options may avoid it. They are tried just once.
     */
    boolean onCrash() {
        if (oneFrameTried) {
            return false;
        }
        oneFrameTried = true;
        return removeFrameThreads();
    }

    /**
     * The video is shown in another way, as it failed: if it did also without frame
     * threads they were not the reason.
     */
    void onOutputChanged() {
        oneFrame = oneFrameNeeded;
    }

    private boolean needOneFrame() {
        oneFrameNeeded = true;
        return removeFrameThreads();
    }

    private boolean removeFrameThreads() {
        boolean changed = !oneFrame && getThreads() > 1;
        oneFrame = true;
        return changed;
    }

    private boolean addCodecs() {
        if (moreCodecs || codecs == null) {
            return false;
        }
        moreCodecs = true;
        return true;
    }

    /**
     * @param others
     *            streams that are not to be chosen.
     */
    private boolean chooseNextVideo(Set<Integer> others) {
        int next = getNext(videos, others, video, videosTried);
        if (next < 0) {
            return false;
        }
        video = next;
        videosTried++;
        return true;
    }

    private boolean chooseNextAudio() {
        int next = audioChosen ? -1 : getNext(audios, Set.of(), audio, audiosTried);
        if (next < 0) {
            return false;
        }
        audio = next;
        audiosTried++;
        return true;
    }

    /**
     * @param others
     *            streams that are not to be chosen.
     * @param chosen
     *            -1 for the first one.
     * @return the number of the stream after the one chosen, or -1.
     */
    private static int getNext(TreeSet<Integer> streams, Set<Integer> others, int chosen, int tried) {
        if (streams.isEmpty() || tried >= MAX_STREAMS) {
            return -1;
        }
        Integer next = streams.higher(chosen >= 0 ? chosen : streams.first());
        while (next != null && others.contains(next)) {
            next = streams.higher(next);
        }
        return next == null ? -1 : next;
    }

    @Override
    public String toString() {
        return "threads=" + getThreads() + " oneFrame=" + oneFrame + " waitKeyFrame=" + waitKeyFrame + " moreCodecs="
                + moreCodecs + " video=" + video + " audio=" + audio + " slides=" + slides + " heldFrames="
                + heldFrames;
    }
}
