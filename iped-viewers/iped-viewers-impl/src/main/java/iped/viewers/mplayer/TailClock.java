package iped.viewers.mplayer;

/**
 * Where a video is while MPlayer goes on with just its sound, after the last
 * picture. MPlayer tells the time of the pictures, so it stands still then, but
 * it is playing: when it has no more pictures it only goes on while there is
 * sound, and it ends with it.
 * <p>
 * The time also stands still after a damaged part, without pictures nor sound.
 * To tell them apart, the time only goes on if MPlayer told that it found no
 * pictures in what comes next. And if the next picture is some seconds later, as
 * in slides, MPlayer tells its time as soon as the one before is shown: just
 * what passes after it was to be shown is counted.
 */
final class TailClock {

    /**
     * Time without pictures after which the time goes on, in milliseconds.
     */
    private static final long LEAST = 500;

    /**
     * Longest time counted between two answers of MPlayer, in milliseconds: if it
     * takes longer, the sound may have stopped too.
     */
    private static final long LONGEST_STEP = 300;

    // The time of the last picture told, in seconds, or NaN
    private double picture = Double.NaN;
    // How long until it is shown, in seconds of the file
    private double wait;
    // What passed after that, in seconds of the file and in milliseconds
    private double passed;
    private double millis;
    // When MPlayer answered last, if it was playing, else -1
    private long answeredAt = -1;
    private boolean alone;

    /**
     * MPlayer told that there are no pictures in the next part of the file. It tells
     * it just once, so it may have been about another part.
     */
    void setAlone() {
        alone = true;
    }

    /**
     * It plays from another place.
     *
     * @param time
     *            of the picture shown there, or NaN if it is not known.
     */
    void start(double time) {
        picture = time;
        wait = 0;
        passed = 0;
        millis = 0;
        answeredAt = -1;
    }

    /**
     * MPlayer told its time.
     *
     * @param playing
     *            if it plays with sound, so not if it is paused.
     * @param now
     *            in milliseconds.
     */
    void told(double time, boolean playing, double speed, long now) {
        if (time != picture) {
            // While it is paused, the picture told is the one shown. If it did not answer
            // for a while, it may have played meanwhile
            double later = playing ? time - picture : 0;
            if (answeredAt >= 0) {
                later -= (now - answeredAt) / 1000.0 * speed;
            }
            start(time);
            wait = later > 0 ? later : 0;
        } else if (playing && answeredAt >= 0 && now > answeredAt) {
            double step = Math.min(LONGEST_STEP, now - answeredAt);
            double seconds = step / 1000 * speed;
            double waited = Math.min(wait, seconds);
            wait -= waited;
            passed += seconds - waited;
            millis += step * (1 - waited / seconds);
        }
        answeredAt = playing ? now : -1;
    }

    /**
     * @return the time of the last picture, or NaN if none was told.
     */
    double getPicture() {
        return picture;
    }

    /**
     * @return the time played: that of the last picture, or later if just the sound
     *         goes on.
     */
    double getTime() {
        return alone && millis >= LEAST ? picture + passed : picture;
    }

    /**
     * MPlayer told that the file ended: finds if it was played to its end, or if it
     * just can't read what comes after a damaged part. Then it ends soon after the
     * last picture.
     *
     * @param end
     *            the time at which the file ends.
     */
    boolean isPlayedTo(double end, double speed) {
        double left = end - picture;
        // It tells the end when the last sound is decoded, a bit before it is heard
        return passed >= left / 2 && left - passed <= 1 + 0.5 * speed;
    }
}
