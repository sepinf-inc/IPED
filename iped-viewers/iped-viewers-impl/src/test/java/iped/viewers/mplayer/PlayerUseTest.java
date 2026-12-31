package iped.viewers.mplayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import org.junit.Test;

import iped.viewers.api.MediaPlayer.State;
import iped.viewers.mplayer.FrameSeekTest.Video;
import iped.viewers.mplayer.MPlayerClientTest.Events;

/**
 * Whatever the user asks and when, soon the picture seen, the sound heard and
 * what is told must be what was asked. The MPlayers are simulated.
 */
public class PlayerUseTest {

    // From the beginning, in seconds. One is in the damaged part
    private static final double[] TIMES = { 0, 7.3, 14.6, 20.5, 29.2, 43.8 };
    private static final double[] SPEEDS = { 0.5, 1, 2, 4, 8, 16 };

    /**
     * Someone who does anything, fast or slowly, with a file.
     */
    private static final class User {
        final String file;
        final boolean hasSound;
        final Random random;
        final Events events = new Events();
        final List<SimulatedMPlayer> started = new CopyOnWriteArrayList<>();
        final MPlayerClient player;
        final StringBuilder done = new StringBuilder();

        // What was asked. The time is NaN if it went on from there
        State state;
        double time;
        double speed = 1;
        double volume = 1;
        int track;

        User(String file, Supplier<Video> video, boolean hasSound, int damaged, long seed) {
            this.file = file;
            this.hasSound = hasSound;
            random = new Random(seed);
            player = new MPlayerClient(MPlayerClientTest.SETUP, events, (args, handler) -> {
                SimulatedMPlayer mplayer = new SimulatedMPlayer(video.get(), hasSound, damaged, args, handler);
                started.add(mplayer);
                return mplayer;
            });
        }

        void use() throws InterruptedException {
            state = random.nextBoolean() ? State.PLAYING : State.PAUSED;
            time = TIMES[random.nextInt(TIMES.length)];
            player.open(MPlayerClientTest.SOURCE, "a.mp4", time, state == State.PLAYING, () -> 7);
            for (int i = 0; i < 14; i++) {
                for (int n = random.nextInt(5); n >= 0; n--) {
                    ask();
                    Thread.sleep(random.nextInt(3) * random.nextInt(100));
                }
                check();
            }
            player.close();
        }

        private void ask() {
            int what = random.nextInt(10);
            if (what < 4) {
                time = TIMES[random.nextInt(TIMES.length)];
                done.append(" seek ").append(time);
                for (int i = random.nextInt(4); i > 0; i--) {
                    player.seek(random.nextInt(60), false);
                }
                player.seek(time, true);
            } else if (what == 4) {
                done.append(" play");
                time = state == State.PLAYING ? time : Double.NaN;
                state = State.PLAYING;
                player.play();
            } else if (what == 5) {
                done.append(" pause");
                time = state == State.PLAYING ? Double.NaN : time;
                state = State.PAUSED;
                player.pause();
            } else if (what == 6) {
                done.append(" step");
                time = Double.NaN;
                state = State.PAUSED;
                player.step(random.nextBoolean());
            } else if (what == 7) {
                speed = SPEEDS[random.nextInt(SPEEDS.length)];
                done.append(" speed ").append(speed);
                player.setSpeed(speed);
            } else if (what == 8) {
                volume = random.nextInt(3) / 2.0;
                done.append(" volume ").append(volume);
                player.setVolume(volume);
            } else if (events.info != null && hasSound) {
                track = random.nextInt(2);
                done.append(" track ").append(track);
                player.setAudioTrack(track);
            }
        }

        /**
         * Waits until all is right, and stays so for a moment.
         */
        private void check() throws InterruptedException {
            done.append(';');
            String wrong = null;
            for (int calm = 0, times = 0; calm < 4; calm++) {
                Thread.sleep(40);
                wrong = getWrong();
                calm = wrong == null ? calm : -1;
                if (++times > 250) {
                    throw new AssertionError(file + ": " + wrong + ", told " + events.state + " " + events.time
                            + (events.waiting ? " waiting" : "") + ", asked" + done);
                }
            }
        }

        private String getWrong() {
            if (events.failed != null || events.waiting || events.state != state || started.isEmpty()) {
                return "not " + state;
            }
            SimulatedMPlayer mplayer = started.get(started.size() - 1);
            if (mplayer.paused != (state == State.PAUSED)) {
                return "MPlayer is not " + state;
            }
            Video video = mplayer.video;
            if (!mplayer.seen) {
                return "just the sound";
            }
            double seen = video.told() - video.start();
            if (Math.abs(events.time - seen) > (state == State.PAUSED ? 0.001 : speed)) {
                return "seen at " + seen;
            }
            if (state == State.PAUSED) {
                return !Double.isNaN(time) && video.shown != video.at(video.start() + time) ? "not at " + time : null;
            }
            boolean silent = speed > 4;
            if (mplayer.speed != speed) {
                return "speed " + mplayer.speed + ", asked " + speed;
            }
            if (hasSound && (mplayer.track != (silent ? -1 : track) || !silent && mplayer.volume != 50 * volume)) {
                return "heard track " + mplayer.track + " with volume " + mplayer.volume + ", asked " + track + " with "
                        + 50 * volume;
            }
            return null;
        }
    }

    @Test
    public void testRandomUse() throws Exception {
        OpenGlOutput.reset(true);
        List<User> users = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            users.add(new User("usual", () -> Video.constant(25, 3600, 50), true, -1, i));
            users.add(new User("without sound", () -> Video.constant(25, 3600, 250), false, -1, i));
            users.add(new User("damaged", PlayerUseTest::getDamaged, true, 500, i));
            users.add(new User("told too late", PlayerUseTest::getToldTooLate, true, -1, i));
        }
        ExecutorService pool = Executors.newFixedThreadPool(users.size());
        List<Future<?>> all = new ArrayList<>();
        for (User user : users) {
            all.add(pool.submit(() -> {
                user.use();
                return null;
            }));
        }
        pool.shutdown();
        for (Future<?> one : all) {
            one.get();
        }
    }

    /**
     * @return a video of which some frames are told too late after a seek.
     */
    private static Video getToldTooLate() {
        Video video = Video.constant(25, 3600, 50);
        video.lateAfter = 2;
        video.lateBy = 3;
        return video;
    }

    /**
     * @return a video that begins at 1.4 s, without the frames of a second.
     */
    private static Video getDamaged() {
        double[] frames = new double[90000];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = 1.4 + (i < 500 ? i : i + 25) * 0.04;
        }
        return new Video(frames, 50);
    }
}
