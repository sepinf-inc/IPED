package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

import org.junit.Test;

/**
 * Tests that frames are found with a simulation of how MPlayer seeks and shows
 * them.
 */
public class FrameSeekTest {

    /**
     * Time that passed for MPlayer, in nanoseconds.
     */
    static long clock;

    /**
     * A video as MPlayer plays it, paused and without audio.
     */
    static final class Video {
        // Times of the frames
        final double[] frames;
        final boolean[] key;
        final int interval;
        // Frames that the decoder reads before it shows one
        int ahead = 8;
        // After a seek to a key frame, the frames after it not shown, up to the next
        // key frame at most
        int missing;
        // Frames not shown when the decoding starts at a key frame, by their number
        // after it
        List<Integer> holes = List.of();
        // Time of the packets before that of their frames
        double decodingLead;
        // After a seek to a key frame, the decoder shows nothing until this number of
        // frames after it, and MPlayer tells the first ones with the times of those
        // that were not shown, up to the second number. Each third key frame has them
        // if mixed
        int undecodable;
        int wrongTimes;
        boolean mixed;
        private int wrongFrom;
        private int wrongUntil;
        private int wrongBy;

        // If it is not 0, the times of the first frames after a seek are found as
        // MPlayer does: the decoder holds this number of packets in its threads, and
        // this number of frames to give them in order. The packets come in groups of
        // frames, with the last one first. Seeks may go to any packet, from which
        // nothing is shown until the next key frame
        int threaded;
        int reordered;
        int group = 1;
        boolean anyPacket;
        private double[] firstTimes = {};

        // If a frame this number after a key frame has the time of a later one, by the
        // second number. Each third key frame, or each one
        int lateAfter = -1;
        int lateBy;
        boolean alwaysLate;
        // The time of MPlayer, and the one that it printed last
        private double time;
        double printed;
        // Time between frames that the header tells
        private final double frameTime;

        // If seeks after the last key frame show nothing, as in MPEG-TS
        boolean blankAfterLastKey;
        // If they end the file
        boolean endsAfterLastKey;
        // If nothing is shown anymore after any seek
        boolean unseekable;

        int shown;
        int landing;
        boolean blank;
        int pictures;
        boolean ended;
        // Frames after the shown one that are not shown
        int skipUntil = -1;
        int seeks;
        int steps;
        // Time that each of them takes in MPlayer, in nanoseconds
        long seekTime = 60_000_000;
        long stepTime = 3_000_000;
        // Times that commands were given to it
        int rounds;
        int atEnd;

        Video(double[] frames, int keyInterval) {
            this.frames = frames;
            frameTime = (end() - frames[0]) / Math.max(1, frames.length - 1);
            interval = keyInterval;
            time = printed = frames[0];
            key = new boolean[frames.length];
            for (int i = 0; i < key.length; i += keyInterval) {
                key[i] = true;
            }
        }

        static Video constant(double rate, double seconds, int keyInterval) {
            double[] frames = new double[(int) (rate * seconds)];
            for (int i = 0; i < frames.length; i++) {
                frames[i] = i / rate;
            }
            return new Video(frames, keyInterval);
        }

        // Time from the beginning of the file to the first frame
        double lateStart;

        double start() {
            return frames[0] - lateStart;
        }

        double end() {
            return frames[frames.length - 1];
        }

        /**
         * @return the last frame at a time or before it.
         */
        int at(double time) {
            int i = 0;
            while (i + 1 < frames.length && frames[i + 1] <= time + 1e-9) {
                i++;
            }
            return i;
        }

        /**
         * @return the frame of a packet.
         */
        private int getFrame(int packet) {
            int in = (packet - 1) % group;
            int first = packet - in;
            return Math.min(frames.length - 1, packet == 0 ? 0 : in == 0 ? first + group - 1 : first + in - 1);
        }

        /**
         * Finds the times of the first frames: MPlayer takes the time of a packet if the
         * decoder gives a frame with it, or until it has as many as the decoder holds,
         * and gives the earliest one to each frame.
         */
        private void showFromPacket(int packet) {
            int keyPacket = packet;
            while (keyPacket < frames.length - 1 && !key[getFrame(keyPacket)]) {
                keyPacket++;
            }
            int first = getFrame(keyPacket);
            shown = first;
            landing = first;
            skipUntil = 0;
            wrongUntil = 0;
            TreeSet<Double> times = new TreeSet<>();
            List<Double> told = new ArrayList<>();
            TreeSet<Integer> decoded = new TreeSet<>();
            for (int n = 0; told.size() < 40 && packet + n < frames.length; n++) {
                if (n >= threaded) {
                    decoded.add(getFrame(packet + n - threaded));
                }
                // Those from before the key frame are not given
                boolean picture = decoded.size() > reordered && decoded.pollFirst() >= first;
                if (picture || times.size() < threaded + reordered) {
                    times.add(frames[getFrame(packet + n)]);
                }
                if (picture) {
                    told.add(times.pollFirst());
                }
            }
            firstTimes = told.stream().mapToDouble(d -> d).toArray();
        }

        private void show(int i) {
            firstTimes = new double[0];
            shown = i;
            landing = i;
            // The first one of a file has nothing before it
            skipUntil = i == 0 ? 0 : i + missing;
            wrongBy = 0;
            if (undecodable > 0 && i > 0 && (!mixed || i / interval % 3 == 0)) {
                shown = Math.min(frames.length - 1, i + undecodable);
                wrongBy = shown - i;
                wrongFrom = shown;
                wrongUntil = shown + wrongTimes;
            }
        }

        /**
         * @return the time that MPlayer tells for the frame shown.
         */
        double told() {
            return time;
        }

        /**
         * @return the time of the frame shown, as the decoder gives it.
         */
        private double getLabel() {
            if (shown >= landing && shown - landing < firstTimes.length) {
                return firstTimes[shown - landing];
            }
            if (shown - landing == lateAfter && (alwaysLate || landing / interval % 3 == 1)) {
                return frames[Math.min(frames.length - 1, shown + lateBy)];
            }
            return frames[shown >= wrongFrom && shown < wrongUntil ? shown - wrongBy : shown];
        }

        /**
         * Shows a frame as if it had been played until then.
         */
        void put(int frame) {
            shown = frame;
            time = printed = getLabel();
        }

        /**
         * MPlayer takes a time a bit before that of the frame before as wrong, and one
         * much before it as another part of the file.
         */
        private void countTime(boolean afterSeek) {
            pictures++;
            double last = time;
            time = printed = getLabel();
            if (!afterSeek && time < last && time >= last - 20 * frameTime) {
                time = last + frameTime;
            }
        }

        /**
         * @return the answer, or null if the command has none.
         */
        String run(String command) {
            if (command.equals(FrameSeek.QUERY)) {
                return ended ? "ERROR" : String.format(java.util.Locale.ROOT, "%.6f", blank ? 0 : told());
            }
            if (command.equals("frame_step")) {
                steps++;
                clock += stepTime;
                if (blank) {
                    return null;
                }
                if (shown + 1 >= frames.length) {
                    // The second frame asked after the last one ends the file
                    ended = ++atEnd > 1;
                    return null;
                }
                shown++;
                while ((shown < skipUntil && !key[shown] || holes.contains(shown - landing))
                        && shown + 1 < frames.length) {
                    shown++;
                }
                countTime(false);
                return null;
            }
            String[] parts = command.split(" ");
            assertEquals("pausing_keep", parts[0]);
            assertEquals("seek", parts[1]);
            seeks++;
            clock += seekTime;
            atEnd = 0;
            if (unseekable) {
                blank = true;
                return null;
            }
            double value = Double.parseDouble(parts[2]);
            boolean absolute = parts[3].equals("2");
            double last = frames[Math.min(frames.length - 1, shown + ahead)];
            double to = absolute ? start() + value : last + value;
            boolean backward = value <= 0;
            if (threaded > 0) {
                int packet = 0;
                while (packet + 1 < frames.length && frames[getFrame(packet)] < to) {
                    packet++;
                }
                packet = Math.max(0, backward && packet > 0 ? packet - 1 : packet);
                if (anyPacket && absolute && value == 0) {
                    // The key frame is decoded before the time of the first frame
                    packet = 1;
                }
                while (!anyPacket && packet > 0 && packet < frames.length - 1 && !key[getFrame(packet)]) {
                    packet += backward ? -1 : 1;
                }
                blank = false;
                showFromPacket(packet);
                countTime(true);
                return null;
            }
            int found = find(to, backward);
            if (found < 0) {
                if (endsAfterLastKey && !backward) {
                    ended = true;
                    return null;
                }
                if (blankAfterLastKey && !backward) {
                    // Packets are found, but no key frame to show anything
                    blank = true;
                    return null;
                }
                found = find(to, !backward);
            }
            blank = false;
            show(found);
            countTime(true);
            return null;
        }

        private int find(double to, boolean backward) {
            if (backward) {
                for (int i = frames.length - 1; i >= 0; i--) {
                    if (key[i] && frames[i] - decodingLead <= to) {
                        return i;
                    }
                }
            } else {
                for (int i = 0; i < frames.length; i++) {
                    if (key[i] && frames[i] - decodingLead >= to) {
                        return i;
                    }
                }
            }
            return -1;
        }
    }

    private static double run(Video video, FrameSeek seek) {
        play(video, seek);
        assertFalse("The end was passed", video.ended);
        return seek.getTime();
    }

    /**
     * Gives the commands of a seek to a video and its answers to the seek, until it
     * is done or the video ended, which makes the player start MPlayer again.
     */
    private static void play(Video video, FrameSeek seek) {
        play(video, seek, Double.NaN, Double.NaN);
    }

    private static void play(Video video, FrameSeek seek, double shown, double about) {
        Deque<String> commands = new ArrayDeque<>(seek.begin(shown, about));
        video.rounds = 1;
        int count = 0;
        while (!seek.isDone() && !video.ended) {
            assertFalse("Nothing asked", commands.isEmpty());
            assertTrue("Too many commands", ++count < 100000);
            String command = commands.poll();
            String answer = video.run(command);
            if (answer != null) {
                List<String> more = seek.answer(answer.equals("ERROR") ? Double.NaN : Double.parseDouble(answer),
                        video.printed, video.pictures);
                assertTrue("Asked before all the answers", more.isEmpty() || commands.isEmpty());
                commands.addAll(more);
                video.rounds += more.isEmpty() ? 0 : 1;
            }
        }
        assertTrue("Commands left", video.ended || commands.isEmpty());
        if (video.ended) {
            seek.ended();
        }
    }

    static FrameSeek.Memory memory(double rate) {
        FrameSeek.Memory memory = new FrameSeek.Memory(rate, 8, false);
        memory.clock = () -> clock;
        return memory;
    }

    private static void check(Video video, FrameSeek.Memory memory, double goal) {
        double found = run(video, new FrameSeek(goal, video.start(), memory));
        int expected = video.at(goal + 0.0015);
        assertEquals("Goal " + goal, video.frames[expected], found, 1e-5);
        assertEquals("Shown at " + goal, expected, video.shown);
    }

    @Test
    public void testConstantRate() {
        Video video = Video.constant(30, 60, 60);
        FrameSeek.Memory memory = memory(30);
        memory.end = 60;
        for (double goal : new double[] { 10.01, 9.99, 0, 0.04, 59.99, 59.9, 30, 30.34, 2, 1.999, 45.2 }) {
            check(video, memory, goal);
        }
        // No more than one seek after the frame and one before it
        assertTrue("Seeks: " + video.seeks, video.seeks <= 22);
    }

    /**
     * MPlayer waits 20 ms each time that it finds no command.
     */
    @Test
    public void testFewRounds() {
        Video video = Video.constant(30, 60, 60);
        FrameSeek.Memory memory = memory(30);
        memory.end = 60;
        check(video, memory, 31.5);
        // The frame shown is known, and the frames are at regular times
        for (double goal : new double[] { 45.9, 12.2, 3.9, 55.03, 50.5 }) {
            FrameSeek seek = new FrameSeek(goal, 0, memory);
            play(video, seek, video.frames[video.shown], video.frames[video.shown]);
            assertEquals(video.frames[video.at(goal + 0.0015)], seek.getTime(), 1e-5);
            // One more until it is known that the times told after seeks are right
            assertTrue("Rounds to " + goal + ": " + video.rounds, video.rounds <= 4);
        }
        assertTrue("Rounds: " + video.rounds, video.rounds <= 3);
        // Not known exactly, but far
        FrameSeek seek = new FrameSeek(20.5, 0, memory);
        play(video, seek, Double.NaN, 50);
        assertEquals(20.5, seek.getTime(), 1e-5);
        assertTrue("Rounds: " + video.rounds, video.rounds <= 3);
        seek = FrameSeek.frames(-1, 0, memory);
        play(video, seek, video.frames[video.shown], Double.NaN);
        assertEquals(20.5 - 1 / 30.0, seek.getTime(), 1e-5);
        assertTrue("Rounds: " + video.rounds, video.rounds <= 2);
    }

    /**
     * Once the time between key frames is known, the one after the time wanted is
     * not shown anymore.
     */
    @Test
    public void testKeyFramesAtRegularTimes() {
        Video video = Video.constant(30, 120, 60);
        video.decodingLead = 0.0667;
        FrameSeek.Memory memory = memory(30);
        memory.end = 120;
        check(video, memory, 31.5);
        Random random = new Random(2);
        int seeks = 0;
        for (int i = 0; i < 100; i++) {
            video.seeks = 0;
            check(video, memory, 3 + random.nextDouble() * 116);
            seeks += video.seeks;
        }
        assertTrue(seeks + " seeks", seeks <= 110);
    }

    /**
     * Near the end it is not known how many frames there are if some are at other
     * times, but they are not asked one by one if those are few.
     */
    @Test
    public void testNearTheEnd() {
        Video video = Video.constant(30, 110, 130);
        for (int i = 0; i < video.frames.length; i++) {
            // Some frames are later than usual
            video.frames[i] += i % 100 == 99 ? 0.012 : 0;
        }
        FrameSeek.Memory memory = memory(30);
        memory.end = 110.05;
        for (double goal : new double[] { 20.5, 60.1, 90.7, 45.3 }) {
            check(video, memory, goal);
        }
        // Once it was passed, nothing there is taken as sure
        memory.endPassed = true;
        for (double goal : new double[] { 109.9, 109.1, 109.95, 108.02, 109.5 }) {
            memory.next.clear();
            check(video, memory, goal);
            assertTrue(video.rounds + " rounds to " + goal, video.rounds <= 16);
        }
        // There may be less than expected, by a pause that is seen when the end is
        // passed
        int last = video.frames.length - 1;
        for (int i = last - 12; i <= last; i++) {
            video.frames[i] += 0.7;
        }
        memory.end = video.frames[last] + 0.03;
        play(video, new FrameSeek(110.65, 0, memory));
        assertTrue(video.ended);
        video.ended = false;
        for (double goal : new double[] { 110.65, 110.2, 109.6, 110.69 }) {
            memory.next.clear();
            check(video, memory, goal);
        }
    }

    /**
     * As in most videos of the web, there is a key frame at each new scene: to go
     * always as far back as the longest scene takes would show many more frames than
     * needed.
     */
    @Test
    public void testKeyFramesAtScenes() {
        Video video = Video.constant(25, 600, 1 << 20);
        Random random = new Random(9);
        for (int i = 0; i < video.key.length; i += 10 + random.nextInt(random.nextInt(4) == 0 ? 240 : 60)) {
            video.key[i] = true;
        }
        FrameSeek.Memory memory = memory(25);
        memory.end = 600;
        search(video, memory, 12);
        double[] effort = search(video, memory, 100);
        assertTrue(effort[0] + " seeks", effort[0] <= 1.4);
        assertTrue(effort[2] + " frames", effort[2] <= 75);
    }

    /**
     * Makes searches at random times, all of them exact.
     *
     * @return the average number of seeks, of times that commands were given, and of
     *         frames asked in each one.
     */
    private static double[] search(Video video, FrameSeek.Memory memory, int count) {
        Random random = new Random(11);
        double[] sum = new double[3];
        for (int i = 0; i < count; i++) {
            double goal = 5 + random.nextDouble() * (video.end() - 6);
            video.seeks = 0;
            video.steps = 0;
            FrameSeek seek = new FrameSeek(goal, video.start(), memory);
            play(video, seek, video.frames[video.shown], video.frames[video.shown]);
            assertFalse(video.ended);
            assertEquals("Goal " + goal, video.frames[video.at(goal)], seek.getTime(),
                    video.at(goal) == video.at(goal + 0.0015) ? 1e-5 : 0.05);
            assertEquals(video.frames[video.shown], seek.getTime(), 1e-5);
            sum[0] += video.seeks;
            sum[1] += video.rounds;
            sum[2] += video.steps;
        }
        return new double[] { sum[0] / count, sum[1] / count, sum[2] / count };
    }

    private static void checkEffort(Video video, double seeks, double rounds, double steps) {
        FrameSeek.Memory memory = memory(30);
        memory.end = video.end() + 0.03;
        search(video, memory, 12);
        double[] effort = search(video, memory, 100);
        assertTrue(effort[0] + " seeks", effort[0] <= seeks);
        assertTrue(effort[1] + " times", effort[1] <= rounds);
        assertTrue(effort[2] + " frames", effort[2] <= steps);
    }

    /**
     * As HEVC videos of phones: a key frame each second, and the two frames before
     * each one in time, which come after it in the file, are not shown after seeks
     * to it. The number of frames to ask is known.
     */
    @Test
    public void testLeadingFramesLearned() {
        Video video = Video.constant(30, 120, 30);
        video.missing = 3;
        video.decodingLead = 0.0667;
        checkEffort(video, 1.1, 2.4, 20);
    }

    /**
     * The first key frame reached before the time wanted may not be the last one
     * before it: the time between them that is taken from it is too long.
     */
    @Test
    public void testNearestKeyFrameLearned() {
        for (int interval : new int[] { 1, 12, 30, 60, 250 }) {
            Video video = Video.constant(30, 400, interval);
            // The first search starts from further back
            video.ahead = 40;
            // Not too many at once, if another time is asked meanwhile
            checkEffort(video, 1.15, interval > 100 ? 3.3 : 2.6, interval * 0.65 + 4);
        }
    }

    /**
     * Just a few frames were lost by the camera, or are a bit late.
     */
    @Test
    public void testMostlyRegularTimes() {
        Random random = new Random(1);
        double[] frames = new double[3600];
        double time = 0;
        for (int i = 0; i < frames.length; i++) {
            frames[i] = time;
            time += 1 / 30.0 * (random.nextInt(100) == 0 ? 2 : 0.97 + 0.06 * random.nextDouble());
        }
        checkEffort(new Video(frames, 30), 1.25, 4.3, 36);
    }

    /**
     * As WebM and MKV have them: 0.033 0.067 0.1 0.133...
     */
    @Test
    public void testTimesInMilliseconds() {
        double[] frames = new double[9000];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = Math.round(i * 1000 / 30.0) / 1000.0;
        }
        Video video = new Video(frames, 250);
        FrameSeek.Memory memory = memory(30);
        memory.end = 300;
        check(video, memory, 100);
        Random random = new Random(1);
        int seeks = 0;
        for (int i = 0; i < 100; i++) {
            double goal = random.nextDouble() * 299;
            video.seeks = 0;
            FrameSeek seek = new FrameSeek(goal, 0, memory);
            play(video, seek, video.frames[video.shown], video.frames[video.shown]);
            assertEquals(video.frames[video.at(goal + 0.0015)], seek.getTime(), 1e-5);
            seeks += video.seeks;
        }
        assertTrue(seeks + " seeks", seeks <= 110);
        assertEquals(1 / 30.0, memory.frameTime, 1e-5);
    }

    private static double findAudio(Video audio, double goal) {
        audio.seeks = 0;
        FrameSeek seek = FrameSeek.audio(goal, audio.start(), memory(0));
        play(audio, seek);
        assertEquals(0, audio.steps);
        assertEquals(audio.frames[audio.shown], seek.getTime(), 1e-5);
        return seek.getTime();
    }

    @Test
    public void testAudio() {
        // MP3, AAC, AMR: it can start at any packet
        Video audio = Video.constant(50, 60, 1);
        audio.ahead = 50;
        assertEquals(30.02, findAudio(audio, 30.01), 1e-5);
        assertEquals(1, audio.seeks);
        // Ogg: pages of a second. Nothing after the time wanted is lost
        audio = Video.constant(50, 60, 50);
        audio.ahead = 50;
        for (double goal : new double[] { 30.5, 30.98, 12.3, 0.5, 59.5, 5 }) {
            double found = findAudio(audio, goal);
            assertTrue(goal + " starts at " + found, found <= goal + 0.06 && found > goal - 1.01);
            assertTrue(audio.seeks + " seeks", audio.seeks <= 3);
        }
        // WebM: clusters of 5 seconds. Better a bit after it than much before it
        audio = Video.constant(50, 60, 250);
        audio.ahead = 50;
        assertEquals(30, findAudio(audio, 32), 1e-5);
        assertEquals(35, findAudio(audio, 34.5), 1e-5);
        assertEquals(0, findAudio(audio, 0), 1e-5);
    }

    @Test
    public void testNearFrameWithoutSeeks() {
        Video video = Video.constant(25, 60, 100);
        FrameSeek.Memory memory = memory(25);
        check(video, memory, 20);
        video.seeks = 0;
        check(video, memory, 20.41);
        assertEquals(0, video.seeks);
        assertEquals(20.4, video.frames[video.shown], 1e-9);
    }

    @Test
    public void testPreviousFrame() {
        Video video = Video.constant(30, 60, 90);
        FrameSeek.Memory memory = memory(30);
        // At a key frame, just after it, and in the middle
        for (int from : new int[] { 900, 901, 950, 1 }) {
            video.put(from);
            run(video, FrameSeek.frames(-1, 0, memory));
            assertEquals(from - 1, video.shown);
        }
        video.put(950);
        run(video, FrameSeek.frames(-3, 0, memory));
        assertEquals(947, video.shown);
        // There is none before the first one
        video.put(0);
        run(video, FrameSeek.frames(-1, 0, memory));
        assertEquals(0, video.shown);
    }

    /**
     * As in videos of phones: some frames come a bit later than usual, so up to a
     * time there may be one less than their rate tells. The frame before is found at
     * once, as those already seen are counted.
     */
    @Test
    public void testPreviousFramesOfPhones() {
        Random random = new Random(4);
        double[] frames = new double[1440];
        for (int i = 1; i < frames.length; i++) {
            frames[i] = frames[i - 1] + (random.nextInt(20) == 0 ? 26 : 25) / 600.0;
        }
        Video video = new Video(frames, 72);
        FrameSeek.Memory memory = memory(24);
        memory.end = 61;
        for (double goal : new double[] { 50.5, 41.2, 32, 23.4, 14.9 }) {
            check(video, memory, goal);
            for (int i = 0; i < 12; i++) {
                int before = video.shown;
                video.seeks = 0;
                run(video, FrameSeek.frames(-1, 0, memory));
                assertEquals(before - 1, video.shown);
                assertEquals(1, video.seeks);
            }
        }
    }

    @Test
    public void testFramesMissingAfterKeyFrame() {
        // As HEVC with open groups, AVI, MPEG-PS and MPEG-TS
        for (int missing : new int[] { 1, 3, 9, 12 }) {
            Video video = Video.constant(25, 120, 12);
            video.missing = missing;
            FrameSeek.Memory memory = memory(25);
            Random random = new Random(missing);
            int seeks = 0;
            for (int i = 0; i < 200; i++) {
                video.seeks = 0;
                check(video, memory, 5 + random.nextDouble() * 110);
                seeks += video.seeks;
            }
            assertTrue("Missing " + missing + ": " + seeks / 200.0 + " seeks", seeks <= 200 * 3.5);
        }
    }

    /**
     * As in a TV recording: some frames are missing, up to a second after the key
     * frame where the decoding started.
     */
    @Test
    public void testFramesMissingLater() {
        Video video = Video.constant(25, 200, 12);
        video.holes = List.of(1, 16, 17, 20, 25);
        video.ahead = 15;
        FrameSeek.Memory memory = memory(25);
        memory.end = 200;
        Random random = new Random(12);
        int seeks = 0;
        for (int i = 0; i < 300; i++) {
            video.seeks = 0;
            check(video, memory, 3 + random.nextDouble() * 196);
            seeks += video.seeks;
        }
        assertTrue(seeks / 300.0 + " seeks", seeks < 300 * 3);
    }

    /**
     * As H.264 of cameras (AVCHD) and of TV: after a seek MPlayer tells the first
     * frames with the times of others before them, that the decoder could not show.
     */
    @Test
    public void testWrongTimesAfterSeeks() {
        int[][] kinds = { { 6, 8, 15 }, { 12, 8, 15 }, { 10, 8, 12 }, { 2, 1, 30 }, { 1, 3, 30 }, { 6, 8, 250 } };
        for (boolean mixed : new boolean[] { false, true }) {
            for (int[] kind : kinds) {
                Video video = Video.constant(25, 300, kind[2]);
                video.undecodable = kind[0];
                video.wrongTimes = kind[1];
                video.mixed = mixed;
                FrameSeek.Memory memory = memory(25);
                memory.end = 300;
                String name = List.of(kind[0], kind[1], kind[2]) + (mixed ? " mixed " : " ");
                Random random = new Random(5);
                int seeks = 0;
                int wrong = 0;
                for (int i = 0; i < 200; i++) {
                    double goal = 2 + random.nextDouble() * 296;
                    video.seeks = 0;
                    FrameSeek seek = new FrameSeek(goal, 0, memory);
                    play(video, seek, video.told(), video.told());
                    assertFalse(name + "ended at " + goal, video.ended);
                    if (video.shown != video.at(goal + 0.0015) && video.shown != video.at(goal)) {
                        wrong++;
                    } else {
                        assertEquals(name + goal, video.frames[video.shown], seek.getTime(), 1e-5);
                    }
                    seeks += video.seeks;
                }
                assertTrue(name + wrong + " wrong", wrong <= (mixed ? 1 : 0));
                assertTrue(name + seeks / 200.0 + " seeks", seeks <= 200 * 1.4);
            }
        }
    }

    /**
     * The same in videos whose frames are not at regular times, as those of phones
     * and recordings of screens: it can't be told by the time that enough of them
     * were shown.
     */
    /**
     * MPlayer does not take the times of the frames after one told too late: its
     * own go on from that one, until the next seek.
     */
    @Test
    public void testTimeToldTooLate() {
        for (int after : new int[] { 1, 2, 5, 11 }) {
            for (int by : new int[] { 2, 3, 7 }) {
                Video video = Video.constant(29.97, 120, 15);
                video.lateAfter = after;
                video.lateBy = by;
                FrameSeek.Memory memory = memory(29.97);
                Random random = new Random(after * 10 + by);
                for (int i = 0; i < 300; i++) {
                    double goal = random.nextDouble() * 119;
                    int from = video.at(goal + 0.0015) - after - by;
                    // The frame told too late has the time of this one: nothing tells that it is
                    // not the one wanted
                    if (from % 15 != 0 || from / 15 % 3 != 1) {
                        check(video, memory, goal);
                    }
                }
            }
        }
    }

    /**
     * E.g. it was played from a key frame until there.
     */
    @Test
    public void testFromFrameToldTooLate() {
        for (int frames : new int[] { -2, -1, 1, 2 }) {
            Video video = Video.constant(25, 120, 15);
            video.lateAfter = 2;
            video.lateBy = 3;
            FrameSeek.Memory memory = memory(25);
            check(video, memory, 60);
            video.run("pausing_keep seek 9.500 2");
            for (int i = 0; i < 8; i++) {
                video.run("frame_step");
            }
            assertEquals(248, video.shown);
            assertEquals(251 / 25.0, video.told(), 1e-6);
            int seeks = video.seeks;
            memory.landing = Double.NaN;
            run(video, FrameSeek.frames(frames, 0, memory));
            assertEquals(248 + frames, video.shown);
            assertTrue(frames < 0 || video.seeks == seeks);
        }
    }

    /**
     * It is not tried for ever to find a key frame after which it is not so.
     */
    @Test
    public void testTimesAlwaysToldTooLate() {
        Video video = Video.constant(25, 120, 15);
        video.lateAfter = 2;
        video.lateBy = 3;
        video.alwaysLate = true;
        FrameSeek.Memory memory = memory(25);
        for (double goal : new double[] { 20, 70.3, 5.1, 100 }) {
            video.seeks = 0;
            run(video, new FrameSeek(goal, 0, memory));
            assertEquals("Shown at " + goal, video.at(goal), video.shown, 3);
            assertTrue(video.seeks + " seeks", video.seeks <= 4);
        }
    }

    @Test
    public void testWrongTimesAtVariableRate() {
        int wrong = 0;
        int all = 0;
        StringBuilder notes = new StringBuilder();
        for (int n = 0; n < 24; n++) {
            Random random = new Random(100 + n);
            double[] times = new double[2500];
            double time = 0;
            for (int i = 0; i < times.length; i++) {
                times[i] = Math.round(time * 1000) / 1000.0;
                time += 0.033 * (0.6 + 0.8 * random.nextDouble())
                        + (random.nextInt(12) == 0 ? random.nextDouble() * 0.5 : 0);
            }
            Video video = new Video(times, 20 + random.nextInt(40));
            video.undecodable = 2 + random.nextInt(9);
            video.wrongTimes = 1 + random.nextInt(8);
            FrameSeek.Memory memory = memory(30);
            memory.end = video.end() + 0.03;
            for (int i = 0; i < 40; i++) {
                double goal = 3 + random.nextDouble() * (video.end() - 4);
                FrameSeek seek = new FrameSeek(goal, 0, memory);
                play(video, seek, video.told(), video.told());
                video.ended = false;
                video.atEnd = 0;
                all++;
                if (video.shown != video.at(goal + 0.0015) && video.shown != video.at(goal)) {
                    wrong++;
                    notes.append(' ').append(n).append(": ").append(goal).append(" shows ")
                            .append(video.frames[video.shown])
                            .append(" told ").append(seek.getTime());
                }
            }
        }
        assertTrue(wrong + " of " + all + " wrong:" + notes, wrong <= all / 200);
    }

    /**
     * In MPEG-TS and MPEG-PS, a seek to 0 goes after the first key frame, so the
     * frames until the second one would not be shown.
     */
    @Test
    public void testBeginningOfTransportStreams() {
        for (double lateStart : new double[] { 0, 0.18 }) {
            for (int interval : new int[] { 12, 48 }) {
                Video video = Video.constant(25, 300, interval);
                video.lateStart = lateStart;
                video.threaded = 7;
                video.reordered = 1;
                video.group = 3;
                video.anyPacket = true;
                FrameSeek.Memory memory = new FrameSeek.Memory(25, 8, true);
                memory.clock = () -> clock;
                memory.end = 300;
                double start = video.start();
                memory.restarted();
                // From the first frame, which is shown
                check(video, memory, 0.3);
                assertEquals(0, video.seeks);
                video.show(0);
                video.put(0);
                memory.restarted();
                double known = Double.NaN;
                for (double goal : new double[] { 20, 0.5, 5, 0.2, 40, 0, 0.9, 1.3, 30.5, 1.1 }) {
                    for (int back = 0; back < 3; back++) {
                        int expected = Math.max(0, back == 0 ? video.at(goal) : video.shown - 1);
                        String name = goal + ", " + back + " back";
                        FrameSeek seek = back == 0 ? new FrameSeek(goal, start, memory)
                                : FrameSeek.frames(-1, start, memory);
                        video.seeks = 0;
                        play(video, seek, known, known);
                        known = seek.getTime();
                        assertTrue(name + ": " + video.seeks + " seeks", video.seeks <= 2);
                        assertEquals(name, expected, video.shown);
                        assertEquals(name, video.frames[expected], known, 1e-5);
                    }
                }
            }
        }
    }

    /**
     * The times that MPlayer tells after seeks, found as it does: the packets are
     * not in the order of the frames, and in MPEG-TS a seek may go to any of them.
     */
    @Test
    public void testTimesFromPackets() {
        for (boolean anyPacket : new boolean[] { false, true }) {
            for (int group : new int[] { 1, 3, 4 }) {
                for (int interval : new int[] { 12, 24, 48, 240 }) {
                    Video video = Video.constant(25, 300, interval);
                    video.threaded = 7;
                    video.reordered = group > 1 ? group - 2 : 0;
                    video.group = group;
                    video.anyPacket = anyPacket;
                    FrameSeek.Memory memory = new FrameSeek.Memory(25, 8, anyPacket);
                    memory.clock = () -> clock;
                    memory.end = 300;
                    String name = "Groups of " + group + ", key frames each " + interval
                            + (anyPacket ? ", any packet: " : ": ");
                    Random random = new Random(5);
                    int seeks = 0;
                    int wrong = 0;
                    StringBuilder notes = new StringBuilder();
                    for (int i = 0; i < 150; i++) {
                        double goal = 12 + random.nextDouble() * 270;
                        video.seeks = 0;
                        FrameSeek seek = new FrameSeek(goal, 0, memory);
                        play(video, seek, video.told(), video.told());
                        assertFalse(name + "ended at " + goal, video.ended);
                        if (video.shown != video.at(goal + 0.0015) && video.shown != video.at(goal)) {
                            wrong++;
                            notes.append(' ').append(goal).append(" shows ").append(video.frames[video.shown])
                                    .append(" told ").append(seek.getTime());
                        }
                        seeks += video.seeks;
                    }
                    assertEquals(name + notes, 0, wrong);
                    assertTrue(name + seeks / 150.0 + " seeks", seeks <= 150 * (anyPacket ? 1.8 : 1.4));
                }
            }
        }
    }

    /**
     * E.g. pictures of a presentation: the rate of the header is not believed if it
     * is so low, as if it is that of the time base. If the end is passed, MPlayer
     * must be started again.
     */
    @Test
    public void testVeryLowRate() {
        for (double told : new double[] { 0.1, 1000 }) {
            for (int seconds : new int[] { 120, 1200 }) {
                Video video = Video.constant(0.1, seconds, 4);
                FrameSeek.Memory memory = memory(told);
                memory.end = seconds;
                Random random = new Random(3);
                for (int i = 0; i < 100; i++) {
                    video.seeks = 0;
                    check(video, memory, random.nextDouble() * (seconds - 5));
                    // How far MPlayer reads ahead must be learned first
                    assertTrue(video.seeks + " seeks", i == 0 || video.seeks <= 3);
                }
            }
        }
    }

    /**
     * The rate is not learned if just some frames are seen after each seek.
     */
    @Test
    public void testVeryLowRateNearTheBeginning() {
        for (double told : new double[] { 0.1, 1000 }) {
            for (int interval : new int[] { 1, 4, 250 }) {
                Video video = Video.constant(0.1, 120, interval);
                FrameSeek.Memory memory = memory(told);
                memory.end = 120;
                for (double goal : new double[] { 14.5, 7, 14, 3, 25, 0, 9.9, 45, 41, 18, 5 }) {
                    video.seeks = 0;
                    check(video, memory, goal);
                    int shown = video.shown;
                    run(video, FrameSeek.frames(1, 0, memory));
                    assertEquals("After " + goal, shown + 1, video.shown);
                    run(video, FrameSeek.frames(-1, 0, memory));
                    assertEquals("Back to " + goal, shown, video.shown);
                    assertTrue(video.seeks + " seeks", video.seeks <= 12);
                }
            }
        }
    }

    /**
     * The first frames after a key frame may be further from each other than others.
     */
    @Test
    public void testUnknownRateThatChanges() {
        double[] frames = new double[400];
        for (int i = 1; i < frames.length; i++) {
            frames[i] = frames[i - 1] + (i % 80 < 30 ? 1 / 5.0 : 1 / 60.0);
        }
        Video video = new Video(frames, 20);
        FrameSeek.Memory memory = memory(1000);
        memory.end = video.end();
        Random random = new Random(5);
        for (int i = 0; i < 300; i++) {
            // Now and then as in the first seek
            memory.rateKnown &= i % 10 != 0;
            check(video, memory, random.nextDouble() * (video.end() - 0.1));
        }
    }

    @Test
    public void testVariableRate() {
        Random random = new Random(7);
        for (int n = 0; n < 60; n++) {
            // Mostly regular, with pauses as in screen recordings
            List<Double> times = new ArrayList<>();
            double time = n % 3 == 0 ? 0 : random.nextDouble() * 2;
            double base = 1 / (5.0 + random.nextInt(56));
            for (int i = 0; i < 1500; i++) {
                times.add(Math.round(time * 1000) / 1000.0);
                time += Math.max(0.004, base * (0.7 + 0.6 * random.nextDouble()));
                if (random.nextInt(40) == 0) {
                    time += random.nextDouble() * 4;
                }
            }
            Video video = new Video(times.stream().mapToDouble(d -> d).toArray(), 10 + random.nextInt(250));
            video.ahead = random.nextInt(17);
            video.missing = random.nextInt(3) == 0 ? random.nextInt(6) : 0;
            // The rate told by the file may be wrong
            double told = n % 4 == 0 ? 30 : n % 4 == 1 ? 1000 : n % 4 == 2 ? 0 : 1 / base;
            FrameSeek.Memory memory = memory(told);
            memory.end = video.end() + base;
            int right = 0;
            StringBuilder wrong = new StringBuilder();
            int ends = 0;
            for (int i = 0; i < 30; i++) {
                double goal = video.start() + random.nextDouble() * (video.end() - video.start());
                video.seeks = 0;
                FrameSeek seek = new FrameSeek(goal, video.start(), memory);
                play(video, seek);
                if (video.ended) {
                    // Just once for each seek: the frames before the end are known then
                    ends++;
                    video.ended = false;
                    seek = new FrameSeek(goal, video.start(), memory);
                    run(video, seek);
                }
                double found = seek.getTime();
                assertTrue("Seeks: " + video.seeks, video.seeks <= 14);
                assertEquals(video.frames[video.shown], found, 1e-5);
                if (video.shown == video.at(goal + 0.0015)) {
                    right++;
                } else {
                    wrong.append(goal).append(" shows ").append(found).append(' ');
                }
            }
            assertTrue("Video " + n + ": right " + right + ", wrong " + wrong, right >= (video.missing > 0 ? 26 : 30));
            // Each time costs a new MPlayer, but never the frame wanted
            assertTrue("Video " + n + ": ended " + ends, ends <= 3);
        }
    }

    @Test
    public void testPacketsBeforeFrames() {
        // Packets of key frames are found by the time they are decoded at
        Video video = Video.constant(30, 60, 30);
        video.decodingLead = 0.0667;
        FrameSeek.Memory memory = memory(30);
        Random random = new Random(5);
        for (int i = 0; i < 100; i++) {
            check(video, memory, random.nextDouble() * 59.9);
        }
    }

    @Test
    public void testFarAhead() {
        // With many threads the packets read are far ahead of the frame shown
        Video video = Video.constant(25, 60, 25);
        video.ahead = 60;
        FrameSeek.Memory memory = memory(25);
        check(video, memory, 30);
        video.seeks = 0;
        check(video, memory, 40);
        // Learned
        assertTrue("Seeks: " + video.seeks, video.seeks <= 2);
    }

    @Test
    public void testTimeOfFirstFrame() {
        double[] frames = new double[500];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = 1.47 + i * 0.04;
        }
        Video video = new Video(frames, 50);
        FrameSeek.Memory memory = memory(25);
        check(video, memory, 1.47 + 10);
        // Before the first frame there is nothing
        assertEquals(1.47, run(video, new FrameSeek(1, 1.47, memory)), 1e-6);
    }

    @Test
    public void testWithoutTimes() {
        FrameSeek seek = new FrameSeek(10, 0, memory(25));
        assertEquals(List.of(FrameSeek.QUERY), seek.begin(Double.NaN, Double.NaN));
        assertEquals("pausing_keep seek 10.000 2", seek.answer(-9.2e18, Double.NaN, 1).get(1));
        assertTrue(seek.answer(-9.2e18, Double.NaN, 1).isEmpty());
        assertTrue(seek.answer(-9.2e18, Double.NaN, 2).isEmpty());
        assertTrue(seek.isDone());
        assertTrue(Double.isNaN(seek.getTime()));
    }

    @Test
    public void testTimesThatStartAgain() {
        // Two recordings joined: after the first one the times start again
        double[] frames = new double[200];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = i % 100 * 0.04;
        }
        Video video = new Video(frames, 20);
        double found = run(video, new FrameSeek(3.95, 0, memory(25)));
        assertEquals(3.92, found, 1e-6);
    }

    @Test
    public void testNothingShownNearTheEnd() {
        for (double start : new double[] { 0, 40001.7 }) {
            double[] frames = new double[1000];
            for (int i = 0; i < frames.length; i++) {
                frames[i] = start + i * 0.04;
            }
            Video video = new Video(frames, 150);
            video.blankAfterLastKey = true;
            FrameSeek.Memory memory = memory(25);
            memory.end = start + 40;
            // The last key frame is at 36
            for (double goal : new double[] { 39.5, 36.2, 10, 39.9, 36, 37, 39.7, 38.5 }) {
                video.seeks = 0;
                check(video, memory, start + goal);
                assertTrue(goal + ": " + video.seeks, video.seeks <= 4);
                assertFalse(memory.unseekable);
            }
            // Where they show something is known now
            check(video, memory, start + 2);
            video.seeks = 0;
            check(video, memory, start + 39.6);
            assertEquals(1, video.seeks);
            // From far at the first time: each one goes to an earlier place
            memory = memory(25);
            memory.end = start + 40;
            video.seeks = 0;
            check(video, memory, start + 38.5);
            assertTrue("Seeks: " + video.seeks, video.seeks <= 3);
        }
    }

    /**
     * The file ends after some seeks near its end: that does not tell where the
     * video ends, just that seeks must go to an earlier time.
     */
    @Test
    public void testFileThatEndsAfterSeeks() {
        Video video = Video.constant(25, 60, 150);
        video.endsAfterLastKey = true;
        FrameSeek.Memory memory = memory(25);
        memory.end = 60;
        check(video, memory, 0.4);
        // The last key frame is at 54
        for (double goal : new double[] { 58, 59.5, 54.1, 30, 59.9 }) {
            int ends = 0;
            FrameSeek seek = new FrameSeek(goal, 0, memory);
            play(video, seek);
            while (video.ended) {
                assertTrue("Ended " + ends, ++ends <= 3);
                assertEquals(60, memory.end, 0);
                // As the player does: another MPlayer, near the time
                video.ended = false;
                video.put(1350);
                video.atEnd = 0;
                memory.landing = Double.NaN;
                seek = new FrameSeek(goal, 0, memory);
                play(video, seek);
            }
            assertEquals(video.at(goal), video.shown);
            assertTrue(ends + " at " + goal, ends == 0 || goal == 58);
        }
    }

    @Test
    public void testFileThatCanNotSeek() {
        Video video = Video.constant(15, 60, 1000);
        video.unseekable = true;
        FrameSeek.Memory memory = memory(15);
        memory.end = 60;
        FrameSeek seek = new FrameSeek(30, 0, memory);
        play(video, seek);
        assertTrue(seek.isLost());
        assertEquals(60, memory.end, 0);
        // As the player does then: from the beginning, without seeks
        memory.unseekable = true;
        video.blank = false;
        video.put(0);
        video.seeks = 0;
        check(video, memory, 30);
        check(video, memory, 45.05);
        assertEquals(0, video.seeks);
        // Back: from the beginning again
        seek = new FrameSeek(10, 0, memory);
        play(video, seek);
        assertTrue(seek.isLost());
        video.put(0);
        check(video, memory, 10);
        assertEquals(0, video.seeks);
    }

    /**
     * The file ended after seeks to some places, and now even after one to its
     * beginning: it can't seek, so it must be read from there.
     */
    @Test
    public void testFileThatEndsAfterAnySeek() {
        FrameSeek.Memory memory = memory(25);
        memory.moved();
        memory.addBad(5, 0);
        FrameSeek seek = new FrameSeek(5.5, 0, memory);
        seek.begin(Double.NaN, Double.NaN);
        assertTrue(seek.answer(0, Double.NaN, 0).contains("pausing_keep seek -100.000 2"));
        seek.ended();
        assertTrue(seek.isLost());
    }

    /**
     * A still picture with sound: MPlayer tells the time 0 after all the seeks, as
     * if it showed nothing, until the file ends.
     */
    @Test
    public void testSinglePicture() {
        Video video = Video.constant(25, 0.04, 1);
        FrameSeek.Memory memory = memory(25);
        memory.end = 10;
        FrameSeek seek = new FrameSeek(5, 0, memory);
        play(video, seek);
        assertTrue(video.ended);
        // Not known yet: the player reads it from its beginning, without seeks
        assertTrue(seek.isLost());
        assertEquals(10, memory.end, 0);
        memory.unseekable = true;
        memory.restarted();
        video.ended = false;
        video.atEnd = 0;
        seek = new FrameSeek(5, 0, memory);
        play(video, seek);
        assertTrue(video.ended);
        assertFalse(seek.isLost());
        assertEquals(0, memory.end, 0);
        assertFalse(memory.unseekable);
    }

    /**
     * Many short videos of the web have just the first key frame: all the seeks go
     * there, so one of them is enough.
     */
    @Test
    public void testSingleKeyFrame() {
        Video video = Video.constant(30, 10, 1000);
        FrameSeek.Memory memory = memory(30);
        memory.end = 10;
        for (double goal : new double[] { 9.01, 5.01, 0, 7.8, 7.01 }) {
            video.seeks = 0;
            check(video, memory, goal);
            assertTrue(goal + ": " + video.seeks, video.seeks <= 1);
        }
    }

    /**
     * The file ends when a frame is asked after a seek to its beginning, as some ASF
     * do: it does not tell that there is just one picture.
     */
    @Test
    public void testEndAfterSeekToTheBeginning() {
        FrameSeek.Memory memory = memory(30);
        memory.end = 40;
        FrameSeek seek = new FrameSeek(0, 0, memory);
        assertEquals("pausing_keep seek -100.000 2", seek.begin(20, 20).get(1));
        seek.answer(20, 20, 7);
        seek.answer(0, 0, 8);
        assertTrue(seek.isDone());
        seek = FrameSeek.frames(1, 0, memory);
        assertEquals("frame_step", seek.begin(0, 0).get(0));
        seek.ended();
        assertTrue(seek.isLost());
        assertEquals(40, memory.end, 0);
    }

    /**
     * The file ended after a seek to a damaged part: just the places in it are
     * avoided. If it was played to its end when a frame was asked, that tells
     * nothing about them.
     */
    @Test
    public void testPlacesNearDamage() {
        Video video = Video.constant(25, 100, 50);
        FrameSeek.Memory memory = memory(25);
        memory.end = 100;
        memory.addBad(50, 48);
        FrameSeek seek = FrameSeek.frames(-1, 0, memory);
        seek.begin(Double.NaN, Double.NaN);
        seek.ended();
        for (double goal : new double[] { 40, 53, 80 }) {
            video.steps = 0;
            check(video, memory, goal);
            // At most two groups of frames
            assertTrue("Frames to " + goal + ": " + video.steps, video.steps <= 100);
        }
    }

    @Test
    public void testFramesWithTheTimeOfTheNext() {
        // As VP9 has them, told by MPlayer: 0.08 0.12 0.16 0.24 0.24 0.28
        double[] frames = new double[2000];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = (i % 14 == 5 ? i + 1 : i) * 0.04;
        }
        Video video = new Video(frames, 200);
        FrameSeek.Memory memory = memory(25);
        memory.end = 80;
        Random random = new Random(3);
        for (int i = 0; i < 100; i++) {
            double goal = random.nextDouble() * 79.9;
            double found = run(video, new FrameSeek(goal, 0, memory));
            assertEquals("Goal " + goal, Math.floor((goal + 0.0015) / 0.04) * 0.04, found, 0.0401);
        }
        // Each picture is a step, and none of many asked at once is lost
        run(video, new FrameSeek(20, 0, memory));
        for (int i = 0; i < 16; i++) {
            int expected = video.shown + (i < 15 ? 1 : 500);
            run(video, FrameSeek.frames(expected - video.shown, 0, memory));
            assertEquals(expected, video.shown);
        }
    }

    @Test
    public void testUnknownEnd() {
        // The file tells that it is longer than the video
        Video video = Video.constant(25, 20, 50);
        FrameSeek.Memory memory = memory(25);
        memory.end = 30;
        play(video, new FrameSeek(25, 0, memory));
        // It may end, but the last frame is known then
        assertEquals(19.96, memory.end, 1e-6);
        // and it is not passed again
        video.ended = false;
        video.put(0);
        assertEquals(19.96, run(video, new FrameSeek(25, 0, memory)), 1e-6);
    }
}
