package iped.viewers.mplayer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * Shows the video with OpenGL and a program for the graphics card
 * ({@link VideoShader}), which does all that is not decoding: the colors, also
 * of HDR videos, the rotation, the zoom, the gray and the blur. Nothing is
 * converted by the processor, and all of it can be changed at any time, also
 * paused, without another frame.
 * <p>
 * MPlayer reads the program from a file, and reads it again each time that one
 * of its color settings is set. So the settings have no effect on the colors.
 * They are set to show black, which is what is seen if MPlayer could not read
 * or use the program: never a clear picture when it must be blurred.
 */
final class OpenGlOutput extends VideoOutput {

    private static final Logger LOGGER = LoggerFactory.getLogger(OpenGlOutput.class);

    /**
     * The output, which refuses software renderers and does not wait for the
     * screen, not to make the search of a frame slow. The textures have the size of
     * the picture, and the formats that are not YUV are not taken: MPlayer does not
     * read the program again for them.
     */
    private static final String OUTPUT = "gl_nosw:swapinterval=0:yuv=2:rectangle=2:nomanyfmts:noycbcr:customprog=";

    /**
     * The formats that are not YUV that it still takes (the last one is XYZ of 12
     * bits, which has no name): MPlayer converts them.
     */
    private static final String FILTERS = "noformat=rgb24,noformat=rgb32,noformat=0x58595a0c";

    /**
     * Draws the picture in all the window, whatever its shape: the program finds
     * what is seen in each pixel of it.
     */
    private static final List<String> SIZE = List.of("-nokeepaspect");

    private static final List<String> BLACK = List.of("-contrast", "-100", "-brightness", "-100", "-saturation",
            "-100");

    /**
     * Makes MPlayer read the program again, draw the picture again, and answer when
     * it did. It is drawn twice: if a frame was waiting for its time, as in videos
     * with few frames per second, the first time MPlayer erases it and shows black.
     */
    private static final String UPDATE = "pausing_keep_force gamma 0 1\npausing_keep_force panscan 1 1\n"
            + "pausing_keep_force panscan 1 1\npausing_keep_force get_property panscan";
    private static final String UPDATED = "ANS_panscan=";

    /**
     * Most time to wait for an answer, in milliseconds.
     */
    private static final long LOST_ANSWER_TIME = 5000;

    /**
     * Told when the output could not be used with a video. Some decoders use it from
     * several threads when they start, just in this moment, and OpenGL works in one:
     * if the last one that tries is not the right one, MPlayer gives up. It happens
     * with some lossless formats, as FFV1.
     */
    private static final String NOT_USED = "Could not initialize video filters (-vf) or video output (-vo)";

    /**
     * What MPlayer tells when OpenGL does not work, or does not have what is needed.
     */
    private static final String[] FAILURES = { "[gl] Could not read customprog",
            "[gl] Error compiling fragment program", "[gl] fragment program functions missing",
            "[gl] Missing GPU program function", "Error opening/initializing the selected video_out" };

    // If it works in this computer. It is not tried again after a failure
    private static volatile boolean failed;
    private static volatile boolean verified;

    private final ProgramFile program;
    // The filter that blurs: until it is known that the program works
    private final boolean blurFilter;
    // If MPlayer configured the output, and so reads the program
    private boolean configured;
    // When the last update was sent, 0 if it was answered, and if another is needed
    private long updateSentAt;
    private boolean changed;
    // If one was answered
    private boolean updated;
    // How the picture is seen with the last update sent, and with the last one
    // answered
    private View sent;
    private View shown;
    // Since when it should be gray or blurred and is not, or 0
    private long exposedAt;

    /**
     * @return null if it does not work in this computer.
     */
    static OpenGlOutput create(long windowId, View view, Picture picture, VideoColors colors, Player player) {
        if (failed) {
            return null;
        }
        try {
            return new OpenGlOutput(windowId, view, picture, colors, player);
        } catch (IOException e) {
            LOGGER.warn("Could not write the program that shows the video", e);
            return null;
        }
    }

    private OpenGlOutput(long windowId, View view, Picture picture, VideoColors colors, Player player)
            throws IOException {
        super(windowId, view, picture, colors, player);
        this.blurFilter = view.blur() && !verified;
        sent = shown = view;
        program = new ProgramFile();
        writeProgram();
    }

    @Override
    List<String> getArgs() {
        List<String> args = new ArrayList<>(List.of("-wid", String.valueOf(windowId), "-vo",
                OUTPUT + program.getName(), "-vf", blurFilter ? FILTERS + "," + FilterOutput.BLUR : FILTERS));
        args.addAll(SIZE);
        args.addAll(BLACK);
        return args;
    }

    /**
     * Writes the program, black while the pictures are not known.
     */
    private void writeProgram() throws IOException {
        program.write(picture == null ? VideoShader.BLACK
                : VideoShader.write(picture, getColors(), view));
    }

    @Override
    boolean isExact() {
        return true;
    }

    @Override
    boolean setView(View wanted) {
        if (blurFilter && !wanted.blur()) {
            return false;
        }
        if (!wanted.equals(view)) {
            view = wanted;
            update();
            checkExposed();
        }
        return true;
    }

    /**
     * MPlayer takes the updates between two frames: while it waits for the file, or
     * searches another frame, the last one is seen as it was.
     */
    private void checkExposed() {
        if (!configured || getProtection(view) <= getProtection(shown)) {
            exposedAt = 0;
        } else if (exposedAt == 0) {
            exposedAt = System.currentTimeMillis();
        }
    }

    private static int getProtection(View view) {
        return view.blur() ? 2 : view.gray() ? 1 : 0;
    }

    @Override
    boolean isExposedSince(long time) {
        return exposedAt != 0 && exposedAt <= time;
    }

    @Override
    void setColors(VideoColors value) {
        if (!value.equals(colors)) {
            super.setColors(value);
            update();
        }
    }

    /**
     * Shows the picture with the program as it must be now. If the last one was not
     * read yet, it is done after it.
     */
    private void update() {
        long now = System.currentTimeMillis();
        if (updateSentAt != 0 && now - updateSentAt < LOST_ANSWER_TIME) {
            changed = true;
            return;
        }
        changed = false;
        try {
            writeProgram();
        } catch (IOException e) {
            fail(e.toString());
            return;
        }
        if (configured) {
            player.send(UPDATE);
            updateSentAt = now;
            sent = view;
        }
    }

    @Override
    void configured() {
        configured = true;
        update();
        checkExposed();
    }

    @Override
    boolean onLine(String line) {
        if (line.startsWith(UPDATED)) {
            updateSentAt = 0;
            updated = true;
            verified = true;
            shown = sent;
            if (changed) {
                update();
            }
            checkExposed();
            return true;
        }
        if (line.contains("Could not find matching colorspace")) {
            converted = true;
        }
        if (line.contains(NOT_USED)) {
            LOGGER.info("Video not shown with OpenGL: {}", line);
            player.outputFailed(line);
            return true;
        }
        if (isFailure(line)) {
            fail(line);
            return true;
        }
        return super.onLine(line);
    }

    /**
     * @return if MPlayer tells that the output does not work.
     */
    static boolean isFailure(String line) {
        if (line.contains(NOT_USED)) {
            return true;
        }
        for (String failure : FAILURES) {
            if (line.contains(failure)) {
                return true;
            }
        }
        return false;
    }

    private void fail(String reason) {
        // If it worked before, it may be because of this video
        if (!failed && !verified) {
            LOGGER.warn("Videos will not be shown with OpenGL: {}", reason);
            failed = true;
        }
        player.outputFailed(reason);
    }

    @Override
    boolean crashed() {
        if (updated) {
            // It worked: something else
            return false;
        }
        if (!verified) {
            LOGGER.warn("Videos will not be shown with OpenGL: MPlayer ended when it was used");
            failed = true;
        }
        return true;
    }

    @Override
    void close() {
        program.delete();
    }

    /**
     * For tests: as if it was not used yet.
     */
    static void reset(boolean works) {
        failed = !works;
        verified = false;
    }
}
