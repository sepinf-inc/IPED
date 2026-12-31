package iped.viewers.mplayer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.io.IStreamSource;
import iped.viewers.api.MediaPlayer;
import iped.viewers.mplayer.VideoShader.Picture;
import iped.viewers.mplayer.VideoShader.View;

/**
 * Gets a frame of a video with all its pixels. The MPlayer that shows it can't
 * give it, so another one searches it, in the same way, and gives it instead
 * of showing it ({@link FrameOutput}).
 */
final class FrameCopy implements MediaPlayer.Listener {

    private static final Logger LOGGER = LoggerFactory.getLogger(FrameCopy.class);

    /**
     * Most time to wait, in milliseconds: later nobody expects the image anymore.
     */
    private static final long TIMEOUT = 10000;

    /**
     * Greatest difference between the times of the frame asked and of the one found,
     * in seconds.
     */
    private static final double SAME_TIME = 0.0015;

    private final double time;
    private final double startTime;
    private final boolean exact;
    private final Consumer<MediaPlayer.Frame> consumer;
    private final MPlayerClient player;
    private final long startedAt = System.currentTimeMillis();
    private final AtomicBoolean told = new AtomicBoolean();
    // Of the MPlayer that is running: it may be started again. Null when it is over
    private volatile FrameOutput output;
    private volatile boolean found;

    /**
     * @param time
     *            of the frame, in seconds from the start time.
     * @param startTime
     *            that MPlayer told, in seconds.
     * @param shown
     *            the output that shows it.
     * @param consumer
     *            called once, from another thread, with null if it could not be got.
     */
    FrameCopy(MPlayerSetup setup, MPlayerClient.Launcher launcher, double time, double startTime, View view,
            VideoOutput shown, Consumer<MediaPlayer.Frame> consumer) {
        this.time = time;
        this.startTime = startTime;
        this.consumer = consumer;
        exact = shown.isExact();
        Picture picture = shown.picture;
        VideoColors colors = shown.getColors();
        player = new MPlayerClient(setup, this, launcher) {
            @Override
            VideoOutput createOutput(long windowId, VideoOutput.Player outputPlayer) {
                try {
                    output = new FrameOutput(view, picture, colors, outputPlayer, FrameCopy.this::ended);
                    return output;
                } catch (IOException e) {
                    failed(e.toString());
                    throw new UncheckedIOException(e);
                }
            }
        };
        player.startTimeout = TIMEOUT;
    }

    void start(IStreamSource source, String name) {
        // The window is not used
        player.open(source, name, time, false, () -> 1);
    }

    /**
     * The frame is not wanted anymore.
     */
    void cancel() {
        player.close();
        tell(null);
    }

    private void tell(MediaPlayer.Frame frame) {
        if (told.compareAndSet(false, true)) {
            LOGGER.debug("Frame at {} s {} after {} ms", time, frame != null ? "copied" : "not copied",
                    System.currentTimeMillis() - startedAt);
            try {
                consumer.accept(frame);
            } catch (RuntimeException | OutOfMemoryError e) {
                LOGGER.warn("Frame at {} s not used", time, e);
            }
            // It has the frame
            output = null;
        }
    }

    @Override
    public void opened(MediaPlayer.Info info) {
    }

    @Override
    public void status(MediaPlayer.State state, double at, boolean waiting) {
        FrameOutput current = output;
        if (found || told.get()) {
            return;
        }
        if (current != null && current.isFound() && Math.abs(at - time) < SAME_TIME
                && current.getStartTime() == startTime) {
            // It is given when MPlayer ended: then all of it was read
            found = true;
            boolean lost = current.isReadEnded();
            player.close();
            if (lost) {
                // Not even it: something before it could not be read
                tell(null);
            }
        } else if (current != null && (current.isFound() || current.isLost()) || state == MediaPlayer.State.ENDED
                || System.currentTimeMillis() - startedAt > TIMEOUT) {
            LOGGER.info("Frame at {} s not found: {} at {} s", time, state, at);
            player.close();
            tell(null);
        }
    }

    @Override
    public void hidePicture(boolean hide) {
        // Nothing is shown
    }

    @Override
    public void failed(String message) {
        LOGGER.info("Frame at {} s not found: {}", time, message);
        player.close();
        tell(null);
    }

    private void ended(FrameOutput last) {
        if (found && last == output) {
            tell(last.getFrame(exact));
        }
    }
}
