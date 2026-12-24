package iped.viewers.mplayer;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * Gets the frames that MPlayer shows, with all their pixels, instead of showing
 * them in a window: it writes them to a pipe.
 */
final class FrameOutput extends VideoOutput {

    private static final Logger LOGGER = LoggerFactory.getLogger(FrameOutput.class);

    /**
     * What precedes the frames, e.g. "YUV4MPEG2 W848 H480 F30:1 Ip A427:424". Each
     * one is a line "FRAME" and its planes.
     */
    private static final Pattern HEADER = Pattern.compile("YUV4MPEG2 W(\\d+) H(\\d+) .*");

    private static final int MAX_SIZE = 1 << 29;

    private static final String START_TIME = "ID_START_TIME=";

    /**
     * MPlayer can't write pictures with an odd width: one more column and row.
     */
    private static final String EVEN = "expand=-1:-1:0:0:0:0:2";

    /**
     * What MPlayer tells, with its filters at this level, when it converts the
     * pictures to write them: from which format.
     */
    private static final List<String> LEVEL = List.of("-msglevel", "vfilter=7");
    private static final Pattern CONVERSION = Pattern.compile("SwScale: scaling \\d+x\\d+ (.+) to \\d+x\\d+ ");

    private final Consumer<FrameOutput> ended;
    private final FramePipe pipe;
    // The one of the screen, null if it is not known
    private final Picture shownPicture;
    // Used by the thread that reads the pipe, and by others when it ended
    private int width;
    private int height;
    private byte[] last;

    // Told by MPlayer, 0 if it was not
    private double startTime;

    // If the frames written are gray ones, converted
    private boolean grayConverted;

    // If MPlayer plays the file, if a frame is still searched, and if one was
    // written
    private boolean started;
    private boolean searching;
    private volatile boolean written;

    // If nothing more is read
    private volatile boolean readEnded;

    /**
     * @param ended
     *            called when MPlayer will write nothing more, from another thread.
     */
    FrameOutput(View view, Picture picture, VideoColors colors, Player player, Consumer<FrameOutput> ended)
            throws IOException {
        super(0, view, picture, colors, player);
        this.ended = ended;
        shownPicture = picture;
        pipe = new FramePipe();
        Thread thread = new Thread(this::read, "MPlayer-frames");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    List<String> getArgs() {
        // The audio is not disabled: MPlayer may tell another start time without it
        List<String> args = new ArrayList<>(List.of("-vo", "yuv4mpeg:file=" + pipe.getPath(), "-ao", "null"));
        args.addAll(LEVEL);
        if (isOdd()) {
            args.addAll(List.of("-vf", EVEN));
        }
        return args;
    }

    private boolean isOdd() {
        return shownPicture != null && (shownPicture.width() % 2 != 0 || shownPicture.height() % 2 != 0);
    }

    @Override
    void configured() {
        if (isOdd() && picture.width() == shownPicture.width() + shownPicture.width() % 2
                && picture.height() == shownPicture.height() + shownPicture.height() % 2) {
            // Without what the filter added at its right and bottom
            picture = new Picture(shownPicture.width(), shownPicture.height(), shownPicture.shape(), picture.bits(),
                    picture.flipped());
        }
    }

    private void read() {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(pipe.open()))) {
            byte[] spare = null;
            String line;
            while ((line = readLine(in)) != null) {
                Matcher header = HEADER.matcher(line);
                if (header.matches()) {
                    width = Integer.parseInt(header.group(1));
                    height = Integer.parseInt(header.group(2));
                    last = null;
                    spare = null;
                    if (width % 2 != 0 || height % 2 != 0 || width * (long) height > MAX_SIZE) {
                        throw new IOException("Unexpected size: " + line);
                    }
                } else if (line.equals("FRAME") && width > 0) {
                    byte[] frame = spare != null ? spare : new byte[width * height / 2 * 3];
                    in.readFully(frame);
                    spare = last;
                    last = frame;
                    written = true;
                } else {
                    throw new IOException("Unexpected data");
                }
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            LOGGER.debug("Frames of MPlayer not read: {}", e.toString());
        } finally {
            pipe.delete();
            readEnded = true;
            ended.accept(this);
        }
    }

    private static String readLine(DataInputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        int c;
        while ((c = in.read()) != '\n') {
            if (c < 0) {
                return null;
            }
            line.append((char) c);
            if (line.length() > 200) {
                throw new IOException("Unexpected data");
            }
        }
        return line.toString();
    }

    @Override
    boolean setView(View wanted) {
        // Used when it ended
        return true;
    }

    @Override
    void setColors(VideoColors value) {
        // Those of the frame shown are already known: what is read to copy it may not
        // be the item itself, e.g. if its header was repaired
    }

    @Override
    boolean onLine(String line) {
        if (line.startsWith(START_TIME)) {
            try {
                startTime = Double.parseDouble(line.substring(START_TIME.length()).trim());
            } catch (NumberFormatException e) {
                startTime = Double.NaN;
            }
        }
        Matcher conversion = CONVERSION.matcher(line);
        if (conversion.find()) {
            // If those shown were also converted, they are the same
            grayConverted = colors != CONVERTED && isGray(conversion.group(1));
        }
        return super.onLine(line);
    }

    @Override
    void started() {
        started = true;
    }

    @Override
    void searching(boolean value) {
        searching = value;
    }

    /**
     * @return if the last frame written is the one wanted: the one searched, or the
     *         first one of the file, for which no search is needed.
     */
    boolean isFound() {
        return started && !searching && written;
    }

    /**
     * @return if MPlayer shows the frame wanted, but no frame could be read.
     */
    boolean isLost() {
        return started && !searching && !written && readEnded;
    }

    /**
     * @return if nothing more is read of what MPlayer writes, as it ended or it was
     *         not what was expected.
     */
    boolean isReadEnded() {
        return readEnded;
    }

    /**
     * @return the time from which the others are told, in seconds.
     */
    double getStartTime() {
        return Math.max(0, startTime);
    }

    /**
     * @param exact
     *            see {@link VideoOutput#isExact()}, of the output that shows it.
     * @return the last frame written, or null. To be called when it ended.
     */
    FrameImage getFrame(boolean exact) {
        if (last == null || picture == null) {
            return null;
        }
        if (grayConverted) {
            restoreGray();
        }
        return new FrameImage(last, width, height, picture, getColors(), view.rotation(), view.gray(), exact);
    }

    /**
     * MPlayer takes gray pictures as those that have all the values, and writes them
     * with the usual ones of videos, from 16 to 235. They are not converted to be
     * shown, so this gives them the values that they had.
     */
    private void restoreGray() {
        for (int i = 0; i < width * height; i++) {
            last[i] = (byte) Math.max(0, Math.min(255, Math.round(((last[i] & 0xFF) - 16) * 255 / 219f)));
        }
        grayConverted = false;
    }

    @Override
    void close() {
        pipe.giveUp();
    }
}
