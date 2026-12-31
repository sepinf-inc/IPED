package iped.viewers.mplayer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.DoubleSummaryStatistics;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * Finds the frame shown at a time: the last one that starts at that time or
 * before it. MPlayer only seeks to key frames, and its absolute seeks go to the
 * one <b>after</b> the time asked. But its relative seeks backward go to the key
 * frame before, and from there the frame is reached a frame at a time.
 * <p>
 * It gives the commands to be sent and takes the answers to the queries of the
 * time that are among them, in order. MPlayer must be paused, with its audio
 * off: with it, it reads far ahead, and seeks backward start from there.
 * <p>
 * The number of frames up to a time is not known: the rate may vary or be wrong,
 * and after a key frame some frames may not be shown (those that need others
 * from before it, in many formats). So the time is asked after each frame, and
 * the frames seen are remembered. If the time is passed, the frame wanted is
 * known by then, and it is reached from the key frame again.
 * <p>
 * If the decoder can't show the first frames after a seek, MPlayer tells the
 * ones after them with their times, up to as many as the decoder holds, and then
 * the time jumps to the right one: e.g. in H.264 of cameras (AVCHD) and of TV,
 * and in HEVC. So a frame is only taken as the one wanted when it is known that
 * its time is right: it was shown long enough after the seek, or after such a
 * jump.
 * <p>
 * If there is just audio, it finds where to start to hear it from a time on. The
 * absolute seeks go to the next page or cluster of the file, up to some seconds
 * later in Ogg (as the voice notes of WhatsApp) and WebM: then it starts at the
 * one before the time, not to lose what is said from it on.
 * <p>
 * All the times are those told by MPlayer, in seconds.
 */
final class FrameSeek {

    static final String QUERY = "pausing_keep_force get_property time_pos";

    private static final String STEP = "frame_step";

    /**
     * Difference between times taken as equal: some formats round them to
     * milliseconds.
     */
    private static final double EPSILON = 0.0015;

    /**
     * Smaller than any difference between the times told.
     */
    private static final double TINY = 1e-6;

    /**
     * Most seeks to find a key frame before the time, and to come back to a frame
     * that was passed.
     */
    private static final int MAX_SEEKS = 12;

    /**
     * Most frames asked at once, and most time that they may take, in seconds, so
     * that another seek asked meanwhile does not wait long.
     */
    private static final int MAX_BATCH = 200;
    private static final double MAX_BATCH_TIME = 0.25;

    /**
     * Most frames remembered of a file.
     */
    private static final int MAX_FRAMES = 200000;

    /**
     * How far ahead a frame is reached without any seek, in seconds.
     */
    private static final double NEAR = 0.7;

    /**
     * How far the frame shown may be from the time known, while it plays, in
     * seconds.
     */
    private static final double ABOUT = 0.3;

    /**
     * Least number of frames seen at regular times to take all of them as so.
     */
    private static final int REGULAR = 30;

    /**
     * Part of the frames seen that may be at other times for the next ones to be
     * taken as near the regular ones.
     */
    private static final double MOSTLY_REGULAR = 0.05;

    /**
     * Times the usual time between frames from which a longer one may be frames
     * that are missing.
     */
    private static final double LONG = 1.6;

    /**
     * Most time without frames after a seek to a key frame, as they need others from
     * before it, and after a seek to any packet, until the next key frame, in
     * seconds: a longer one is a pause of the video.
     */
    private static final double MAX_LEADING = 1;
    private static final double MAX_LEADING_ANY = 12;

    /**
     * Number of seeks of which it is remembered how far the next key frame was, from
     * which the longest one is about the time between key frames, and from which it
     * is known if they are at regular times: then the average is half of the longest
     * one.
     */
    private static final int MAX_WAITS = 32;
    private static final int SOME_WAITS = 4;
    private static final int MANY_WAITS = 8;
    private static final double UNEVEN = 0.4;

    /**
     * Number of seeks after which the frames were seen, to know how many of them are
     * told with wrong times.
     */
    private static final int LANDINGS = 5;
    private static final int SPARE = 3;

    /**
     * Most frames that the decoder holds besides those of its threads, to show them
     * in order.
     */
    private static final int REORDERED = 4;

    /**
     * Time after a key frame from which no frames are missing anymore, in seconds,
     * and how long before the time wanted to start to be sure of it.
     */
    private static final double SETTLED = 1.5;
    private static final double SETTLED_LEAD = 2.5;

    /**
     * Where to seek to for the first frame, in seconds: MPlayer looks for a packet
     * to decode at that time, and those of the first key frame are usually decoded
     * before the beginning told, so with 0 it would go after it in MPEG-TS and
     * MPEG-PS.
     */
    static final double BEGINNING = -100;

    /**
     * Audio that starts this long after the time wanted is taken as right, in
     * seconds. How far ahead of what is heard MPlayer reads it. And if it can just
     * start much before the time or a bit after it, the times from which it is
     * better after it.
     */
    private static final double AUDIO_LATE = 0.06;
    private static final double AUDIO_LEAD = 1.2;
    private static final double AUDIO_MUCH_BEFORE = 3;
    private static final double AUDIO_BIT_AFTER = 0.7;

    /**
     * Last part of a video, in seconds, where its number of frames is not guessed if
     * the times between them vary.
     */
    private static final double UNSURE_END = 2;

    /**
     * How much earlier to seek to if the file ends after a seek, in seconds, and how
     * long after such a place another one is taken as bad too.
     */
    private static final double BAD_STEP = 2;
    private static final double BAD_NEAR = 1.5;

    /**
     * Number of frames in a row with the same time taken as the end of the video.
     */
    private static final int MAX_STILL = 5;

    /**
     * MPlayer takes the time of a frame as wrong if it is before that of the last
     * one, by up to 20 frames, and counts on from that one. So if one is told too
     * late, its time stays ahead of those of the frames until the next seek. Most
     * frames ahead, a bit more as their rate may not be the one of the header, and
     * most times that the search starts again because of it.
     */
    private static final int MAX_AHEAD = 30;
    private static final int MAX_TIMES_AHEAD = 2;

    /**
     * What is learned about a file, for its next seeks.
     */
    static final class Memory {
        /**
         * Usual time between frames, in seconds.
         */
        double frameTime;

        /**
         * Least time between frames seen, if it is much less than the usual one, else
         * the usual one.
         */
        double leastFrameTime;

        /**
         * If the time between frames is known: from the rate of the header, or as enough
         * of them were seen.
         */
        boolean rateKnown;

        /**
         * How long before the time wanted to ask for in seeks backward, in seconds, if
         * it is more than what is expected. See {@link #getLead()}.
         */
        double lead;

        /**
         * Time from the one asked to the key frame after it in the last seeks, in
         * seconds: they tell how far key frames are from each other.
         */
        final Deque<Double> waits = new ArrayDeque<>();

        /**
         * Time that MPlayer takes for a seek, in seconds.
         */
        double seekTime = 0.06;

        /**
         * Frame after each one seen, by their times in microseconds.
         */
        final TreeMap<Long, Double> next = new TreeMap<>();

        /**
         * Of those, the ones after which there really is a long time without frames.
         */
        final Set<Long> pauses = new HashSet<>();

        /**
         * Time of the first frame shown after the last seek.
         */
        double landing = Double.NEGATIVE_INFINITY;

        /**
         * If there was any seek since MPlayer was started.
         */
        boolean sought;

        /**
         * If frames are missing after key frames.
         */
        boolean missing;

        /**
         * Most frames that the times told jumped over after a seek, most frames shown
         * until the last jump, and most of both together: until there, they are wrong.
         */
        int leading;
        int lastJump;
        int wrong;

        /**
         * Frames shown after the last seek, how many the times told jumped over since
         * then, and the time after the last jump, from which they are right.
         */
        int shown;
        int jumped;
        double rightFrom = Double.NEGATIVE_INFINITY;

        /**
         * Those shown since the last seek, while it is not known if their times are
         * right.
         */
        final List<Double> unsure = new ArrayList<>();

        /**
         * Number of seeks after which enough frames were shown to know them.
         */
        int landings;

        /**
         * Most frames that may have wrong times after a seek: those that the decoder
         * holds.
         */
        final int held;
        final boolean anyPacket;

        /**
         * How many more than ever seen are taken as told with wrong times: if seeks go to
         * any packet, each one may have some more.
         */
        private final int spare;

        /**
         * Number of frames seen, and of those that were not at regular times: if all of
         * them are, it is known how many frames there are up to a time.
         */
        int seen;
        int irregular;

        /**
         * Longest time between two frames seen, in seconds.
         */
        double longest;

        /**
         * Number of usual times between frames seen, and their sum, in seconds: some
         * formats round them to milliseconds, so one of them is not exact enough to know
         * how many there are in seconds.
         */
        int usual;
        double usualSum;

        /**
         * Time of the end of the video, if it is known.
         */
        double end = Double.POSITIVE_INFINITY;

        /**
         * Time from which there are no frames, as a seek to it went back to an earlier
         * one. Before it, what seems to be the end may be a damaged part.
         */
        double nothingFrom = Double.POSITIVE_INFINITY;

        /**
         * Last places, from the beginning, after which nothing was shown, or the file
         * ended: they are at its end, or in a damaged part. And a good one before them.
         */
        private double badTo = Double.NEGATIVE_INFINITY;
        private double good = Double.POSITIVE_INFINITY;

        /**
         * If MPlayer went on after the last frame, which ends the file.
         */
        boolean endPassed;

        /**
         * If nothing is shown after seeks, not even after one to the beginning: frames
         * are only reached from those before them.
         */
        boolean unseekable;

        /**
         * Time that MPlayer takes to show each frame when it does not wait, in
         * seconds.
         */
        double stepTime = 0.01;

        /**
         * Tells the time, in nanoseconds.
         */
        LongSupplier clock = System::nanoTime;

        /**
         * @param frameRate
         *            told by the file, 0 if it is not known.
         * @param threads
         *            of the decoder: each one may hold a frame.
         * @param anyPacket
         *            if seeks may not go to a key frame, as in MPEG-TS and MPEG-PS.
         */
        Memory(double frameRate, int threads, boolean anyPacket) {
            // Some files tell their time base instead, e.g. 1000
            rateKnown = frameRate >= 1 && frameRate <= 240;
            frameTime = rateKnown ? 1 / frameRate : 0.04;
            leastFrameTime = rateKnown ? frameTime : 0.01;
            held = threads + REORDERED;
            this.anyPacket = anyPacket;
            spare = anyPacket ? SPARE : 0;
        }

        boolean isBad(double place) {
            return place > good && place <= badTo + BAD_NEAR;
        }

        void addBad(double place, double before) {
            // Of those far from each other, just the last ones are remembered
            good = place > badTo + BAD_NEAR ? before : Math.min(good, before);
            badTo = Math.max(badTo, place);
        }

        /**
         * MPlayer was started: nothing is known of what it shows.
         */
        void restarted() {
            landing = Double.NaN;
            sought = false;
        }

        /**
         * MPlayer shows something else, after a seek or not known after what.
         */
        void moved() {
            landing = Double.NaN;
            sought = true;
        }

        /**
         * A frame is shown after a seek, or it is not known after what.
         *
         * @param first
         *            if it is the first one of the file.
         */
        void land(double time, boolean first) {
            shown = 0;
            jumped = 0;
            rightFrom = Double.NEGATIVE_INFINITY;
            unsure.clear();
            // Nothing is before the first one
            landing = first ? Double.NEGATIVE_INFINITY : time;
        }

        /**
         * @return if no more jumps are expected since the last seek.
         */
        boolean isSettled() {
            return landing == Double.NEGATIVE_INFINITY || unseekable || shown >= held
                    || landings >= LANDINGS && shown >= lastJump + spare;
        }

        /**
         * @return if a frame shown since the last seek was told with its own time.
         */
        boolean isRight(double time) {
            return isSettled() && time > rightFrom - TINY;
        }

        /**
         * Another frame is shown.
         *
         * @return if the time jumped, as those before were wrong.
         */
        boolean show(double before, double time) {
            shown++;
            if (landing == Double.NEGATIVE_INFINITY || shown > held) {
                return false;
            }
            int skipped = (int) Math.round((time - before) / frameTime) - 1;
            boolean jump = skipped > 0 && time - before <= (anyPacket ? MAX_LEADING_ANY : MAX_LEADING)
                    && isNear(time - before, (skipped + 1) * frameTime, 0.25 * frameTime);
            if (jump) {
                jumped += skipped;
                rightFrom = time;
                leading = Math.max(leading, jumped);
                lastJump = Math.max(lastJump, shown);
                wrong = Math.max(wrong, shown + jumped);
            }
            landings += shown == held ? 1 : 0;
            return jump;
        }

        /**
         * @return how long before a time to be after a seek, for the times told there to
         *         be right.
         */
        double getMargin() {
            return (landings >= LANDINGS ? wrong + spare : Math.max(wrong, held)) * frameTime;
        }

        boolean isRegular() {
            return seen >= REGULAR && irregular == 0;
        }

        boolean isMostlyRegular() {
            return seen >= REGULAR && irregular <= seen * MOSTLY_REGULAR;
        }

        /**
         * MPlayer seeks backward from the last packet read, which is after the frame
         * shown by those that the decoder holds.
         *
         * @return how long before a time to ask for in a seek backward.
         */
        double getLead() {
            return Math.max(lead, held * frameTime + getMargin());
        }

        /**
         * @return if key frames are at very different times from each other, e.g. if
         *         there is one at each new scene.
         */
        private boolean isUneven() {
            DoubleSummaryStatistics all = waits.stream().mapToDouble(w -> w).summaryStatistics();
            return all.getCount() >= MANY_WAITS && all.getAverage() < UNEVEN * all.getMax();
        }

        /**
         * Seeks forward go to the key frame after the time asked. If it is after the
         * time wanted, another one is needed, backward.
         *
         * @return how long before a time to ask for: the longest time seen from one to
         *         the next key frame or, if they are uneven, the one with which all of
         *         those seen would have taken the least time, as there would be many
         *         frames to show after most of them.
         */
        double getBefore() {
            double best = waits.stream().mapToDouble(w -> w).max().orElse(0);
            if (!isUneven()) {
                return best;
            }
            double work = stepTime / frameTime;
            double least = Double.POSITIVE_INFINITY;
            for (double before : waits) {
                double time = 0;
                for (double wait : waits) {
                    // If none is that near after a time, the one before it is not either
                    time += wait <= before ? (before - wait) * work : seekTime + wait * work;
                }
                if (time < least) {
                    least = time;
                    best = before;
                }
            }
            return best;
        }

        /**
         * A seek backward goes to the last key frame before a time, but it is not known
         * well how far the packets read are, so it asks for a bit before.
         *
         * @return if it is better than a seek forward for a time before the one shown.
         */
        boolean isBackwardBetter() {
            return waits.size() < SOME_WAITS || isUneven();
        }

        void addWait(double wait) {
            waits.add(wait);
            if (waits.size() > MAX_WAITS) {
                waits.removeFirst();
            }
        }
    }

    private enum Stage {
        WHERE, SEEK, STEPS, DONE
    }

    private double goal;
    // To go this number of frames from the one shown, back if it is negative, if it
    // is not 0
    private final int frames;
    // To be sent before the frame shown is shown again, or null
    private final String change;
    // If there is no video
    private final boolean audio;
    private final double start;
    private final Memory memory;

    private Stage stage = Stage.WHERE;
    // Pictures that MPlayer had shown when it answered last
    private int pictures;
    // Frames still to go forward
    private int left;
    // Answers still to come, the last one tells where it is
    private int answers;
    private int asked;
    private long askedAt;
    private double lead;
    private int seeks;
    // Time of the last seek, from the beginning, and if it goes to the key frame
    // after it
    private double soughtTo;
    private boolean forward;
    // Time of the frame shown, NaN if it is not known
    private double time;
    // The last one shown after the last seek that is not after the time wanted
    private double reached = Double.NaN;
    // If the frames asked last were known, so that the time wanted should not be
    // passed
    private boolean known;
    // Where the last seek went, after which the time wanted was passed
    private double passedFrom = Double.NaN;
    // The first frame that a seek reached, all of them after the time wanted
    private double earliest = Double.POSITIVE_INFINITY;
    // Times between the frames shown since the last seek
    private final List<Double> gaps = new ArrayList<>();
    private boolean learned;
    // If a seek backward went to a key frame after the time wanted
    private boolean behind;
    // Last frames asked whose time was not after that of the one before
    private int still;
    // If the time of MPlayer is ahead of that of the frame shown
    private boolean ahead;
    private int timesAhead;
    // If the audio is started after the time, as before it is too far
    private boolean audioAfter;
    // The first place of the last seeks if nothing was shown after them, else NaN
    private double blankAt = Double.NaN;
    private boolean lost;

    /**
     * @param goal
     *            time wanted.
     * @param start
     *            time of the beginning of the file, from which absolute seeks count.
     */
    FrameSeek(double goal, double start, Memory memory) {
        this(goal, 0, null, false, start, memory);
    }

    /**
     * Finds where to start in a file with just audio.
     */
    static FrameSeek audio(double goal, double start, Memory memory) {
        return new FrameSeek(goal, 0, null, true, start, memory);
    }

    /**
     * @param frames
     *            how many frames after the one shown, or before it if negative.
     */
    static FrameSeek frames(int frames, double start, Memory memory) {
        return new FrameSeek(Double.NaN, frames, null, false, start, memory);
    }

    /**
     * Shows the same frame again, after a command that changes how it is shown.
     */
    static FrameSeek again(String change, double start, Memory memory) {
        return new FrameSeek(Double.NaN, 0, change, false, start, memory);
    }

    private FrameSeek(double goal, int frames, String change, boolean audio, double start, Memory memory) {
        this.goal = goal;
        this.frames = frames;
        this.left = frames;
        this.change = change;
        this.audio = audio;
        this.start = start;
        this.memory = memory;
        this.lead = audio ? AUDIO_LEAD : memory.getLead();
    }

    /**
     * @return the time wanted, NaN if it is not known yet.
     */
    double getGoal() {
        return goal;
    }

    boolean isDone() {
        return stage == Stage.DONE;
    }

    /**
     * @return the time of the frame shown when it is done, NaN if MPlayer does not
     *         tell it.
     */
    double getTime() {
        return time;
    }

    /**
     * @return if nothing is shown anymore: the file must be opened again, from its
     *         beginning.
     */
    boolean isLost() {
        return lost;
    }

    /**
     * To be called if the file ended: MPlayer went on after the last frame.
     */
    void ended() {
        if (stage == Stage.WHERE) {
            // By itself, before the first seek of this search: nothing is learned from it
            return;
        }
        if (stage != Stage.STEPS) {
            // It ended after a seek: there is nothing to show from there, but the last
            // frame is not known. If it was to the beginning, it can't seek in this file
            lost = soughtTo == 0;
            memory.addBad(soughtTo, Math.max(0, soughtTo - BAD_STEP));
        } else if (memory.sought && isFirst(time)) {
            // Nothing else was shown after a seek: maybe there is nothing else, or it can't
            // seek in this file. It is known from its beginning, without seeks
            lost = true;
        } else if (isKnown(time)) {
            memory.end = Math.min(memory.end, time);
            if (isFirst(time)) {
                // It has a single picture, so that was not the reason
                memory.unseekable = false;
            }
        }
        memory.endPassed = true;
    }

    /**
     * MPlayer waits for a while each time that it finds no command, so the less it
     * is asked, the sooner the frame is shown.
     *
     * @param shown
     *            time of the frame shown, NaN if it is not known.
     * @param about
     *            time of a frame not far from it, if that is known, else NaN.
     * @return the first commands.
     */
    List<String> begin(double shown, double about) {
        if (audio) {
            return seekTo(goal - start);
        }
        if (isKnown(shown) && !Double.isNaN(memory.landing)) {
            return from(shown);
        }
        if (change == null && frames == 0 && !memory.unseekable && Math.abs(goal - about) > 2 + NEAR) {
            // Where it is exactly matters just to seek backward, and not much
            time = about - ABOUT;
            return seekFirst();
        }
        answers = 1;
        return List.of(QUERY);
    }

    /**
     * Takes an answer to a query.
     *
     * @param told
     *            the time, NaN if MPlayer did not tell it.
     * @param printed
     *            the time that came with the last picture, NaN if it had none.
     * @param shown
     *            how many pictures it had shown until then.
     * @return the next commands, none if more answers are to come or if it is done.
     */
    List<String> answer(double told, double printed, int shown) {
        if (stage == Stage.DONE) {
            return List.of();
        }
        boolean nothing = shown == pictures;
        pictures = shown;
        answers--;
        ahead = told > printed + TINY && told < printed + MAX_AHEAD * memory.frameTime;
        if (stage == Stage.WHERE) {
            return from(ahead ? printed : told);
        }
        if (stage == Stage.SEEK && answers > 0) {
            // Asked just before the seek, to know what is shown after it
            return List.of();
        }
        if (!isKnown(told)) {
            // Without times nothing can be found
            time = Double.NaN;
            return answers > 0 ? List.of() : done();
        }
        return stage == Stage.STEPS ? stepped(told) : audio ? audioLanded(told) : landed(told, nothing);
    }

    /**
     * The audio would start at a time after a seek.
     */
    private List<String> audioLanded(double told) {
        time = told;
        if (told <= goal + AUDIO_LATE) {
            if (goal - told > AUDIO_MUCH_BEFORE && earliest - goal < AUDIO_BIT_AFTER) {
                // The other one was better
                earliest = Double.POSITIVE_INFINITY;
                audioAfter = true;
                return seekTo(goal - start);
            }
            return done();
        }
        if (audioAfter || goal <= start || told >= earliest - TINY && goal - lead <= start) {
            return done();
        }
        lead = earliest < Double.POSITIVE_INFINITY ? lead * 2 : lead;
        earliest = Math.min(earliest, told);
        return seekBack();
    }

    /**
     * @param shown
     *            time of the frame shown now, NaN if it is not known.
     */
    private List<String> from(double shown) {
        time = shown;
        boolean told = isKnown(shown) && !(shown == 0 && start > 0);
        boolean near = !Double.isNaN(memory.landing) || !memory.sought;
        if (told && Double.isNaN(memory.landing)) {
            // The first one shown after a seek that was not made here, or not known to be
            land(shown, !memory.sought);
        }
        if (change != null || frames != 0) {
            if (!told) {
                return done();
            }
            if (frames > 0) {
                goal = Double.POSITIVE_INFINITY;
                return shown >= memory.end - TINY ? done() : steps(frames);
            }
            // Any time before that of the frame shown gives the one before it
            goal = frames < 0 ? shown + (frames + 1) * memory.frameTime - 2 * EPSILON : shown;
        }
        if (change != null) {
            List<String> commands = new ArrayList<>(List.of(change));
            commands.addAll(seekBack());
            return commands;
        }
        if (memory.unseekable && told) {
            lost = !isBefore(shown);
            return lost ? done() : step();
        }
        if (!isKnown(shown)) {
            // Without times, the first frame shown after it is all that can be found
            return seekTo(goal - start);
        }
        if (told && near && isBefore(shown) && goal - shown <= NEAR) {
            reached = shown;
            return step();
        }
        return seekFirst();
    }

    /**
     * Goes to a key frame near the time wanted.
     */
    private List<String> seekFirst() {
        if (time > goal && memory.isBackwardBetter()) {
            return seekBack();
        }
        double before = memory.getMargin() + memory.getBefore();
        if (memory.missing && !memory.isMostlyRegular()) {
            before = Math.max(before, lead);
        }
        return seekTo(goal - start - before);
    }

    /**
     * @param first
     *            if it is known to be the first frame, which may be later than the
     *            beginning told, e.g. if there is audio before it, or one shown
     *            since then.
     */
    private void land(double told, boolean first) {
        memory.land(told, first || isFirst(told));
    }

    /**
     * @return if a time is that of the beginning, or of the frame after it.
     */
    private boolean isFirst(double told) {
        return told <= start + Math.min(memory.frameTime, 1);
    }

    /**
     * A frame is shown after a seek, unless there is no key frame from there to the
     * end.
     */
    private List<String> landed(double told, boolean nothing) {
        time = told;
        gaps.clear();
        if (nothing) {
            if (Double.isNaN(blankAt)) {
                blankAt = soughtTo;
            }
            if (soughtTo > 0) {
                lead = Math.max(Math.max(3 * lead, 2), 2 * (goal - start - soughtTo));
                return seekTo(goal - start - lead);
            }
            lost = true;
            return done();
        }
        if (!Double.isNaN(blankAt)) {
            memory.addBad(blankAt, soughtTo);
            blankAt = Double.NaN;
        }
        if (told > memory.end + memory.frameTime) {
            // That was not the end of the video, but a damaged part of it
            memory.end = Double.POSITIVE_INFINITY;
        } else if (forward && told < start + soughtTo - memory.getMargin()) {
            memory.nothingFrom = Math.min(memory.nothingFrom, start + soughtTo);
        }
        land(told, forward && soughtTo == 0);
        memory.seekTime += 0.3 * ((memory.clock.getAsLong() - askedAt) / 1e9 - memory.seekTime);
        if (forward && soughtTo > 0 && told > start + soughtTo) {
            memory.addWait(told - start - soughtTo);
        }
        if (isBefore(told)) {
            reached = told;
            return step();
        }
        reached = Double.NaN;
        if (told >= earliest - TINY && goal - lead <= start) {
            // There is nothing before it
            return done();
        }
        earliest = Math.min(earliest, told);
        if (!forward) {
            // The packets read are further ahead than thought
            behind = true;
            lead = lead * 2 + 0.2;
        }
        return seekBack();
    }

    /**
     * Another frame is shown.
     */
    private List<String> stepped(double told) {
        if (ahead && frames <= 0 && timesAhead < MAX_TIMES_AHEAD) {
            time = told;
            if (answers > 0) {
                return List.of();
            }
            // Maybe it is not so from another key frame
            timesAhead++;
            leadMore();
            return seekBack();
        }
        if (!(told > time + TINY)) {
            // There is no frame after it, the times start again, e.g. in joined files, or
            // it was told with the time of this one, as some of VP9
            if (told < time - TINY) {
                time = told;
                return answers > 0 ? List.of() : done();
            }
            still++;
            if (answers > 0) {
                return List.of();
            }
            if (still >= MAX_STILL || time + 3 * memory.frameTime >= memory.end) {
                memory.end = Math.min(memory.end, time);
                return isBefore(time) ? done() : seekBack();
            }
            if (frames > 0) {
                return stepLeft();
            }
            return isBefore(time) ? step() : seekBack();
        }
        still = 0;
        remember(time, told);
        gaps.add(told - time);
        time = told;
        if (isBefore(told)) {
            reached = told;
        }
        if (answers > 0) {
            return List.of();
        }
        double took = (memory.clock.getAsLong() - askedAt) / 1e9 / asked;
        memory.stepTime = asked >= 5 ? took : Math.min(took, memory.stepTime);
        learnFrameTime();
        if (frames > 0) {
            return stepLeft();
        }
        if (isBefore(time)) {
            return step();
        }
        // It was passed. If a frame before it was not shown, or may be missing, starts
        // before
        if (known || getLastBefore() > reached + TINY || isUnsure(reached) || !memory.isRight(reached)
                || memory.landing == passedFrom) {
            leadMore();
        }
        passedFrom = memory.landing;
        return seekBack();
    }

    /**
     * Goes on with the frames to go forward, each one of them counted, also if it is
     * told with the time of the one before it.
     */
    private List<String> stepLeft() {
        left -= asked;
        return left > 0 ? steps(left) : done();
    }

    private void remember(double frame, double after) {
        if (!memory.show(frame, after)) {
            memory.seen++;
            memory.longest = Math.max(memory.longest, after - frame);
            if (isNear(after - frame, memory.frameTime, 0.25 * memory.frameTime)) {
                memory.usual++;
                memory.usualSum += after - frame;
            } else {
                memory.irregular++;
            }
        }
        // Their times may be those of others until it is known
        memory.unsure.add(frame);
        if (memory.isSettled()) {
            for (int i = 0; i < memory.unsure.size(); i++) {
                double one = memory.unsure.get(i);
                if (memory.isRight(one)) {
                    rememberNext(one, i + 1 < memory.unsure.size() ? memory.unsure.get(i + 1) : after);
                }
            }
            memory.unsure.clear();
        }
    }

    private void rememberNext(double frame, double after) {
        long key = key(frame);
        Double before = memory.next.get(key);
        if (before == null || after < before - TINY) {
            memory.next.put(key, after);
            memory.pauses.remove(key);
        }
        if (before != null && Math.abs(after - before) > TINY) {
            memory.missing = true;
        }
        if (isLong(after - frame) && isSettled(frame) && !(before != null && before < after - TINY)) {
            memory.pauses.add(key);
        }
    }

    private static boolean isNear(double a, double b, double most) {
        return Math.abs(a - b) <= most + EPSILON;
    }

    private boolean isBefore(double frame) {
        return frame <= goal + EPSILON;
    }

    private boolean isLong(double gap) {
        return gap > LONG * memory.frameTime;
    }

    /**
     * @return if all the frames are shown there.
     */
    private boolean isSettled(double frame) {
        return frame - memory.landing >= SETTLED;
    }

    /**
     * @return if frames may be missing after one.
     */
    private boolean isUnsure(double frame) {
        Double after = memory.next.get(key(frame));
        return after != null && isLong(after - frame) && !memory.pauses.contains(key(frame));
    }

    /**
     * @return the last frame seen that is not after the time wanted.
     */
    private double getLastBefore() {
        Long last = memory.next.floorKey(key(goal + EPSILON));
        return last == null ? Double.NEGATIVE_INFINITY : last / 1e6;
    }

    private void leadMore() {
        lead = Math.max(lead * 2, SETTLED_LEAD);
        learned = true;
    }

    /**
     * Goes to a key frame before the time wanted.
     */
    private List<String> seekBack() {
        // The only absolute seek that goes backward is the one to the beginning
        if (goal - lead <= start) {
            return seekTo(0);
        }
        if (memory.isBad(goal - lead - start)) {
            return seekTo(memory.good);
        }
        // From the beginning, or more
        soughtTo = goal - start - lead;
        // Just after a seek more packets were read: those of the frames not shown
        double read = memory.isSettled() ? 0 : Math.max(0, memory.leading - memory.jumped) * memory.frameTime;
        return seek(goal - time - lead - read, 0);
    }

    private List<String> seekTo(double to) {
        soughtTo = Math.max(0, memory.isBad(to) ? memory.good : to);
        return seek(soughtTo > 0 || audio ? soughtTo : BEGINNING, 2);
    }

    private List<String> seek(double to, int mode) {
        if (seeks >= MAX_SEEKS) {
            return done();
        }
        if (memory.unseekable) {
            // It was passed: the next time it is known how many frames there are
            lost = true;
            return done();
        }
        seeks++;
        still = 0;
        memory.sought = true;
        stage = Stage.SEEK;
        forward = mode == 2;
        askedAt = memory.clock.getAsLong();
        String command = "pausing_keep seek " + MPlayerClient.format(to) + " " + mode;
        // Until the first one it may be playing
        answers = seeks == 1 ? 2 : 1;
        return seeks == 1 ? List.of(QUERY, command, QUERY) : List.of(command, QUERY);
    }

    /**
     * Goes on to the time wanted, from a frame before it.
     */
    private List<String> step() {
        if (time >= memory.end - TINY || goal + EPSILON - time < memory.leastFrameTime) {
            return arrived();
        }
        boolean landed = gaps.isEmpty();
        if (landed && !memory.rateKnown && !memory.next.containsKey(key(time))) {
            // The next one tells how far they are from each other
            return steps(1);
        }
        // Not beyond the last frame: the second one asked after it ends the file
        double until = Math.min(goal, memory.end);
        int left = getFrameCount(until);
        if (!memory.isSettled() && left > 1) {
            // The times told may still jump, as much as they did after other seeks. It is
            // seen first, unless it is known well how many frames there are
            boolean known = memory.landings >= LANDINGS;
            int most = known && memory.isRegular() ? left : (known ? memory.lastJump : memory.held) - memory.shown;
            int jump = memory.jumped > 0 ? Math.min(2, memory.leading) : memory.leading;
            return steps(Math.max(1, Math.min(most, left - jump)));
        }
        // Frames known to come
        int count = 0;
        double frame = time;
        Double after;
        while ((after = memory.next.get(key(frame))) != null && isBefore(after)) {
            frame = after;
            count++;
        }
        if (count > 0 && (after != null || count >= left || !memory.isRegular())) {
            List<String> commands = steps(count);
            known = true;
            return commands;
        }
        if (count == 0 && after != null) {
            // The next one is after the time wanted, if none is missing between them
            if (!isUnsure(time)) {
                return arrived();
            }
            if (isSettled(time)) {
                return steps(1);
            }
            leadMore();
            return seekBack();
        }
        Long ahead = memory.next.higherKey(key(time));
        if (ahead != null && ahead / 1e6 < until && !memory.isRegular()) {
            // From there the others are known too
            left = getFrameCount(ahead / 1e6);
        }
        if (left <= 1 || time + 2 * memory.frameTime >= memory.end) {
            return steps(1);
        }
        if (time + left * memory.frameTime > memory.end - UNSURE_END && !isRegular()) {
            // Not to pass the last one: there may be less than that, by the longest time
            // without frames
            int sure = (int) ((until - time - memory.longest) / memory.frameTime);
            return steps(memory.isMostlyRegular() ? Math.max(1, sure) : 1);
        }
        if (memory.isRegular()) {
            return steps(left);
        }
        // Not to pass it: frames may be missing, above all after the key frame
        if (landed && !memory.isMostlyRegular()) {
            return steps(left / 2);
        }
        return steps(left > 3 ? left - 2 : left);
    }

    /**
     * @return how many frames there are from the one shown to a time, if they are at
     *         regular times.
     */
    private int getFrameCount(double until) {
        return (int) Math.floor((until + EPSILON - time) / memory.frameTime);
    }

    /**
     * The frame shown is the one wanted, if the time told is its own.
     */
    private List<String> arrived() {
        if (memory.isRight(time) || seeks >= MAX_SEEKS) {
            return done();
        }
        leadMore();
        return seekBack();
    }

    private List<String> steps(int count) {
        stage = Stage.STEPS;
        known = false;
        int most = (int) Math.max(8, Math.min(MAX_BATCH, MAX_BATCH_TIME / memory.stepTime));
        answers = Math.min(most, count);
        asked = answers;
        askedAt = memory.clock.getAsLong();
        List<String> commands = new ArrayList<>(answers * 2);
        for (int i = 0; i < answers; i++) {
            commands.add(STEP);
            commands.add(QUERY);
        }
        return commands;
    }

    private List<String> done() {
        stage = Stage.DONE;
        if (memory.missing && learned && !memory.isMostlyRegular() || behind) {
            // Not to ask again for what was not enough
            memory.lead = Math.max(memory.lead, Math.min(lead, SETTLED_LEAD));
        }
        if (memory.next.size() > MAX_FRAMES) {
            memory.next.clear();
            memory.pauses.clear();
        }
        return List.of();
    }

    /**
     * @return if the frames seen last are at regular times, so that the next ones
     *         may be too.
     */
    private boolean isRegular() {
        return !memory.endPassed && gaps.size() >= 8
                && gaps.subList(gaps.size() - 8, gaps.size()).stream().allMatch(g -> g < 1.5 * memory.frameTime);
    }

    /**
     * Takes the times between frames from those seen, as the rate told by the file
     * may be wrong or vary.
     */
    private void learnFrameTime() {
        if (gaps.size() >= 8) {
            List<Double> sorted = new ArrayList<>(gaps);
            sorted.sort(null);
            double median = Math.max(0.002, sorted.get(sorted.size() / 2));
            double mean = memory.usual > 0 ? memory.usualSum / memory.usual : median;
            if (Math.abs(mean - median) > 0.25 * median) {
                // Those seen before were not the usual ones
                memory.usual = 0;
                memory.usualSum = 0;
                mean = median;
            }
            memory.frameTime = mean;
            double least = Math.max(0.002, sorted.get(0));
            if (memory.leastFrameTime < 0.8 * memory.frameTime) {
                least = Math.min(least, memory.leastFrameTime);
            }
            memory.leastFrameTime = least < 0.8 * memory.frameTime ? least : memory.frameTime;
            memory.rateKnown = true;
        } else if (!memory.rateKnown) {
            // Others may still be much nearer
            memory.frameTime = Math.max(0.002, Collections.min(gaps));
        }
    }

    private static long key(double time) {
        return Math.round(time * 1e6);
    }

    private static boolean isKnown(double time) {
        // Without timestamps MPlayer tells a huge negative time
        return time > -1e6 && time < 1e9;
    }
}
