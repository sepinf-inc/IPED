package iped.viewers.api;

import java.awt.image.BufferedImage;
import java.io.Closeable;
import java.util.List;

import iped.io.IStreamSource;

/**
 * Plays audio and video read directly from the stream of an item, without a
 * temporary file. It plays one at a time.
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
     * An audio stream of a file. What is not known is null or 0.
     */
    record AudioTrack(String language, String title, String codec, int channels, int sampleRate) {
    }

    /**
     * What is known about a file.
     *
     * @param duration
     *            in seconds, NaN if it is not known. It may change while it is
     *            played, if the file does not tell it.
     * @param width
     *            of the video as it must be shown, 0 if there is none.
     * @param height
     *            of the video as it must be shown, 0 if there is none.
     * @param frameRate
     *            in frames per second, 0 if it is not known.
     * @param videoCodec
     *            null if there is no video.
     * @param audioTrack
     *            index of the one being played, -1 if none.
     */
    record Info(double duration, int width, int height, double frameRate, String format, String videoCodec,
            List<AudioTrack> audioTracks, int audioTrack) {

        public boolean hasVideo() {
            return videoCodec != null;
        }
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
         * A frame must be shown now.
         *
         * @param time
         *            of the frame, in seconds.
         * @return an image given by a previous call that is not used anymore, for the
         *         player to use it again, or null.
         */
        BufferedImage frame(BufferedImage image, double time);

        /**
         * @param time
         *            being played, in seconds.
         * @param waiting
         *            if it should be playing, but waits for the file to be read.
         */
        void status(State state, double time, boolean waiting);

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
     *            if it must be played at once, else its first frame is shown.
     */
    void open(IStreamSource source, String name, double time, boolean play);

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
     * @param exact
     *            if the frame at that time is wanted, else one near it, which is
     *            faster to show, e.g. while the user drags the position.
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
     * Tells how the frames are shown. Kept for the next files.
     *
     * @param width
     *            most pixels wanted of a row: bigger frames are reduced.
     * @param height
     *            most rows wanted.
     * @param rotation
     *            in clockwise quarter turns, besides that of the file.
     */
    void setView(int width, int height, int rotation, boolean gray, boolean blur);

    /**
     * Ends the player, which can't be used after it.
     */
    @Override
    void close();
}
