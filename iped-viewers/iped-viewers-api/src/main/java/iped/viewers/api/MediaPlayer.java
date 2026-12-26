package iped.viewers.api;

import java.awt.image.BufferedImage;
import java.io.Closeable;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import iped.io.IStreamSource;

/**
 * Plays audio and video read from the stream of an item. It plays one file at
 * a time. The video is drawn by the player in a native window given by the
 * caller.
 * <p>
 * The methods do not block, so they can be called from the event dispatch
 * thread. What happens is told to the {@link Listener}.
 */
public interface MediaPlayer extends Closeable {

    /**
     * Lowest and highest speeds, and the highest one at which the audio is heard.
     */
    double MIN_SPEED = 0.25;
    double MAX_SPEED = 16;
    double MAX_AUDIO_SPEED = 4;

    enum State {
        PAUSED, PLAYING, ENDED
    }

    /**
     * An audio stream of a file. What is not known is null.
     *
     * @param id
     *            of the stream for the player.
     */
    record AudioTrack(int id, String language, String title, String codec) {
    }

    /**
     * What is known about a file.
     *
     * @param duration
     *            in seconds, NaN if it is not known.
     * @param width
     *            of the video as it is shown, turned as the file tells, 0 if there
     *            is none or it is not known.
     * @param height
     *            of the video as it is shown, 0 if there is none or it is not known.
     * @param frameRate
     *            in frames per second, 0 if it is not known.
     * @param videoCodec
     *            null if there is no video.
     * @param audioTrack
     *            index of the one being played, -1 if none: if there are some, they
     *            can't be played.
     * @param seekable
     *            if a position can be played without reading what is before it.
     */
    record Info(double duration, int width, int height, double frameRate, String format, String videoCodec,
            List<AudioTrack> audioTracks, int audioTrack, boolean seekable) {

        public boolean hasVideo() {
            return videoCodec != null;
        }

        /**
         * @return if there is a video, but none of its pictures could be decoded: just
         *         the audio is played.
         */
        public boolean isVideoLost() {
            return videoCodec == null && width > 0;
        }
    }

    /**
     * A frame copied from a video.
     */
    interface Frame {

        /**
         * @return it with all its pixels: turned and without colors, as it was shown,
         *         but not enlarged.
         */
        BufferedImage getImage();

        /**
         * @param screen
         *            what is on the screen where the video is.
         * @param zoom
         *            with which it is shown, see {@link MediaPlayer#setZoom}.
         * @return if this is the frame that is seen there: a player may find another
         *         one, as the times of the frames of some files are wrong.
         */
        boolean isSeen(BufferedImage screen, double zoom, double centerX, double centerY);
    }

    /**
     * Told what happens, from threads of the player. Its methods must be fast.
     */
    interface Listener {

        /**
         * The file was opened, or something else is now known about it.
         */
        void opened(Info info);

        /**
         * @param time
         *            being played, in seconds.
         * @param waiting
         *            if it should be playing, but it is still starting.
         */
        void status(State state, double time, boolean waiting);

        /**
         * Some parts of the file can't be read: it is played without them, so what is
         * seen and heard may not be all that it has.
         *
         * @param message
         *            that tells how much, as far as it was read. It is told again when
         *            it changes. Null if all of it can be read after all.
         */
        default void unreadable(String message) {
        }

        /**
         * The picture on the screen must not be seen, or can be seen again: it was asked
         * to be gray or blurred, and the player could not do it yet, e.g. as it waits
         * for the file. Called from any thread.
         */
        void hidePicture(boolean hide);

        /**
         * The file can't be played, or not anymore.
         */
        void failed(String message);
    }

    /**
     * Starts what is needed to play, so that the first file starts sooner.
     */
    void prepare();

    /**
     * Opens a file, in place of the current one.
     *
     * @param name
     *            of the file, which helps detecting its format.
     * @param time
     *            where to start, in seconds.
     * @param play
     *            if it must be played at once, else it is paused at its first
     *            frame.
     * @param window
     *            gives the id of the native window where the video is drawn (a
     *            HWND on Windows, an X11 window elsewhere), 0 if it does not exist
     *            anymore; or null to play just the audio.
     */
    void open(IStreamSource source, String name, double time, boolean play, LongSupplier window);

    /**
     * Closes the current file, if there is one.
     */
    void stop();

    /**
     * Plays, from the start if it ended.
     */
    void play();

    void pause();

    /**
     * Goes to a time.
     *
     * @param exact
     *            if the frame shown at that time is wanted, else one near it, which
     *            is faster to show: one of many positions asked while the user drags
     *            the position, which may be skipped.
     */
    void seek(double time, boolean exact);

    /**
     * Shows the next or the previous frame, and pauses.
     */
    void step(boolean forward);

    /**
     * @param speed
     *            1 is the normal one. Kept for the next files.
     */
    void setSpeed(double speed);

    /**
     * @param volume
     *            from 0 to 1, or more to amplify the audio. Kept for the next
     *            files.
     */
    void setVolume(double volume);

    /**
     * @param loop
     *            if it must start again when it ends. Kept for the next files.
     */
    void setLoop(boolean loop);

    /**
     * @param track
     *            index in {@link Info#audioTracks()}.
     */
    void setAudioTrack(int track);

    /**
     * Tells how the video is shown. Kept for the next files.
     *
     * @param rotation
     *            in clockwise quarter turns, besides that of the file.
     */
    void setView(int rotation, boolean gray, boolean blur);

    /**
     * Enlarges the video in its window, if the player can. Not kept for the next
     * files.
     *
     * @param zoom
     *            1 to show it all.
     * @param centerX
     *            point of the picture, as it is shown, at the center of the window,
     *            from 0 to 1.
     * @param centerY
     *            see centerX.
     */
    default void setZoom(double zoom, double centerX, double centerY) {
    }

    /**
     * Gives the frame shown while it is paused.
     *
     * @param consumer
     *            called later, from another thread, with null if the player can't
     *            give it.
     */
    default void copyFrame(Consumer<Frame> consumer) {
        consumer.accept(null);
    }

    /**
     * Ends the player, which can't be used after it.
     */
    @Override
    void close();
}
