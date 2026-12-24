package iped.viewers.mplayer;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * How an MPlayer process shows the video in the window given to it: the
 * arguments to start it, and what is asked to it to change that while it plays.
 * <p>
 * It is used from the thread of the player.
 */
abstract class VideoOutput {

    /**
     * What it needs of the player.
     */
    interface Player {

        /**
         * Sends a command to MPlayer.
         */
        void send(String command);

        /**
         * Sends a command that changes how the next frames are shown and, if it is
         * paused, shows the current one again. It has no prefix.
         */
        void sendAndShowAgain(String command);

        /**
         * Something is known about the pictures of the video, or it changed.
         */
        void pictureKnown(Picture picture);

        /**
         * It does not work, at least with this video: MPlayer must be started again,
         * with the filters.
         */
        void outputFailed(String reason);
    }

    /**
     * E.g. "VO: [gl_nosw] 1440x1080 => 1920x1080 Planar 420P 10-bit little-endian
     * [flip]", also after the beginning of a message of a decoder.
     */
    private static final Pattern CONFIGURED = Pattern
            .compile("VO: \\[(\\w+)\\] (\\d+)x(\\d+) => (\\d+)x(\\d+) (.*)$");

    private static final Pattern BITS = Pattern.compile("(\\d+)-bit");

    /**
     * The names that MPlayer gives to the gray formats, e.g. "Planar Y800" and
     * "Planar Y16 little-endian".
     */
    private static final Pattern GRAY = Pattern.compile("Planar Y\\d.*");

    /**
     * Colors of the pictures that MPlayer converts from RGB.
     */
    static final VideoColors CONVERTED = new VideoColors(VideoColors.UNSPECIFIED, VideoColors.UNSPECIFIED,
            VideoColors.BT601, VideoColors.LIMITED);

    final long windowId;
    final Player player;
    View view;
    // Null until it is known
    Picture picture;
    // What the file and the decoder tell
    VideoColors colors;
    // Name of the decoder
    private String codec = "";
    // If MPlayer converts the pictures
    boolean converted;
    private boolean gray;

    VideoOutput(long windowId, View view, Picture picture, VideoColors colors, Player player) {
        this.windowId = windowId;
        this.view = view;
        this.picture = picture;
        this.colors = colors;
        this.player = player;
    }

    /**
     * @param filters
     *            if the video must be shown with the filters: with OpenGL it failed.
     * @param picture
     *            what is known of the pictures, if the video was shown before, or
     *            null.
     */
    static VideoOutput create(MPlayerSetup setup, boolean filters, long windowId, View view, Picture picture,
            VideoColors colors, Player player) {
        // The one asked by the user can't be known to work with the program
        VideoOutput output = filters || setup.getExtraArgs().contains("-vo") ? null
                : OpenGlOutput.create(windowId, view, picture, colors, player);
        return output != null ? output : new FilterOutput(setup.isWindows(), windowId, view, picture, colors, player);
    }

    /**
     * @return the arguments of MPlayer to show the video.
     */
    abstract List<String> getArgs();

    /**
     * Changes how the video is shown.
     *
     * @return false if MPlayer must be started again for it.
     */
    abstract boolean setView(View view);

    /**
     * Tells how the colors of the video are coded, when it is known.
     */
    void setColors(VideoColors value) {
        colors = value;
    }

    /**
     * @return how the colors of the pictures given to the output are coded.
     */
    VideoColors getColors() {
        if (converted && !VideoColors.isYuv(codec)) {
            return CONVERTED;
        }
        VideoColors known = VideoColors.ofCodec(codec).or(colors);
        return gray ? known.ofGray(codec) : known;
    }

    /**
     * @param format
     *            name of a format of MPlayer.
     */
    static boolean isGray(String format) {
        return GRAY.matcher(format).matches();
    }

    /**
     * @return if the picture is drawn just as {@link VideoShader} tells.
     */
    boolean isExact() {
        return false;
    }

    /**
     * MPlayer started playing.
     */
    void started() {
    }

    /**
     * The player begins to search a frame, or found it: it is the last one shown.
     * For the first one of the file there may be no search.
     */
    void searching(boolean value) {
    }

    /**
     * @param time
     *            in milliseconds.
     * @return if the picture on the screen should be gray or blurred since then, and
     *         MPlayer did not do it yet.
     */
    boolean isExposedSince(long time) {
        return false;
    }

    /**
     * Takes a line told by MPlayer.
     *
     * @return true if it is just about the output, else it may also be about
     *         something else.
     */
    boolean onLine(String line) {
        if (line.startsWith("ID_VIDEO_CODEC=")) {
            codec = line.substring(line.indexOf('=') + 1).trim();
        }
        Matcher matcher = line.contains("VO: [") ? CONFIGURED.matcher(line) : null;
        if (matcher == null || !matcher.find()) {
            return false;
        }
        try {
            String format = matcher.group(6);
            gray = isGray(format);
            Matcher bits = BITS.matcher(format);
            picture = new Picture(Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)),
                    Double.parseDouble(matcher.group(4)) / Double.parseDouble(matcher.group(5)),
                    format.startsWith("Planar") && bits.find() ? Integer.parseInt(bits.group(1)) : 8,
                    format.contains("[flip]"));
        } catch (NumberFormatException e) {
            return false;
        }
        configured();
        player.pictureKnown(picture);
        return true;
    }

    /**
     * MPlayer configures the output for a picture, now known.
     */
    void configured() {
    }

    /**
     * MPlayer ended without being asked to.
     *
     * @return true if it may be because of the output, so that another one must be
     *         tried.
     */
    boolean crashed() {
        return false;
    }

    /**
     * MPlayer ended, or is ending.
     */
    void close() {
    }
}
