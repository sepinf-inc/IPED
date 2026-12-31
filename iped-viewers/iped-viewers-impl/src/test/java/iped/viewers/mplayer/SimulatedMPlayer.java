package iped.viewers.mplayer;

import java.util.List;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.LinkedBlockingDeque;

import iped.viewers.mplayer.FrameSeekTest.Video;

/**
 * Plays a simulated video in real time, as MPlayer does: tells which picture is
 * seen, and how it would be heard. The commands do the same as in MPlayer (see
 * "mplayer.c" and "command.c" of its source): in a pause, all but those that
 * begin with "pausing_keep_force" show another picture.
 */
final class SimulatedMPlayer implements MPlayerClient.Instance {

    private static final String INSIDE_PAUSE = "pausing_keep_force ";

    final Video video;
    // If it was not started just for the sound
    final boolean seen;
    private final boolean hasSound;
    private final int damaged;
    private final List<String> args;
    private final MPlayerClient.Handler handler;
    private final BlockingDeque<String> commands = new LinkedBlockingDeque<>();
    private final Thread thread = new Thread(this::run, "SimulatedMPlayer");

    volatile double speed;
    volatile double volume;
    // The one heard, -1 if none
    volatile int track;
    volatile boolean paused;
    private volatile boolean killed;
    // If it pauses after the next picture, and if a seek already went to that one
    private boolean pausing;
    private boolean sought;
    private int told;

    /**
     * @param video
     *            another one for each MPlayer.
     * @param hasSound
     *            if there are two tracks of it.
     * @param damaged
     *            number of the frame after a damaged part, which MPlayer takes for
     *            the end of the file, or -1.
     */
    SimulatedMPlayer(Video video, boolean hasSound, int damaged, List<String> args, MPlayerClient.Handler handler) {
        this.video = video;
        this.hasSound = hasSound;
        this.damaged = damaged;
        this.args = args;
        this.handler = handler;
        seen = !args.contains("-novideo");
        volume = Double.parseDouble(getArg("-volume", ""));
        speed = Double.parseDouble(getArg("-speed", "1"));
        track = hasSound ? Integer.parseInt(getArg("-aid", "0")) : -1;
        thread.setDaemon(true);
        thread.start();
    }

    private String getArg(String name, String other) {
        int i = args.indexOf(name);
        return i < 0 ? other : args.get(i + 1);
    }

    @Override
    public void send(String text) {
        commands.addAll(List.of(text.split("\n")));
    }

    @Override
    public void quit() {
        kill();
    }

    @Override
    public void kill() {
        killed = true;
        thread.interrupt();
    }

    @Override
    public boolean isQuitting() {
        return killed;
    }

    private void run() {
        try {
            pausing = commands.takeFirst().startsWith("pausing ");
            Thread.sleep(50);
            seek("seek " + getArg("-ss", "0") + " 2");
            List.of("ID_VIDEO_ID=0", "ID_START_TIME=" + video.start(), "ID_LENGTH=" + (video.end() - video.start()),
                    "ID_VIDEO_FPS=25.000", "ID_VIDEO_CODEC=ffh264", hasSound ? "ID_AUDIO_ID=0" : "Audio: no sound",
                    hasSound ? "ID_AUDIO_ID=1" : "", seen ? "" : "Video: no video", "Starting playback...")
                    .forEach(handler::line);
            play();
            handler.line("EOF code: 1");
            while (commands.takeFirst() != null) {
                // It goes on without a file
                handler.line("ANS_ERROR=PROPERTY_UNAVAILABLE");
            }
        } catch (InterruptedException e) {
            handler.exited(1);
        }
    }

    private void play() throws InterruptedException {
        while (showNext()) {
            boolean wasPaused = pausing;
            if (pausing) {
                paused = true;
                String command;
                while ((command = commands.takeFirst()).startsWith(INSIDE_PAUSE)) {
                    run(command, true);
                }
                commands.addFirst(command);
                paused = pausing = false;
            }
            for (String command; !sought && !pausing && (command = commands.pollFirst()) != null;) {
                run(command, wasPaused);
            }
        }
    }

    /**
     * Shows the next picture when it is its time.
     *
     * @return false if the file ended.
     */
    private boolean showNext() throws InterruptedException {
        if (!sought) {
            // Some frames at once while one is searched: Windows may sleep 16 ms instead of 1
            if (speed < 100 || video.shown % 8 == 0) {
                Thread.sleep(Math.max(1, (long) (40 / speed)));
            }
            if (video.shown + 1 == damaged) {
                return false;
            }
            video.run("frame_step");
        }
        sought = false;
        for (; told < video.pictures; told++) {
            handler.line("PTS: " + video.printed);
        }
        return !video.ended;
    }

    private void run(String command, boolean wasPaused) throws InterruptedException {
        String[] parts = command.replaceFirst("^pausing_keep(_force)? ", "").split(" ");
        switch (parts[0]) {
            case "seek":
                seek(command);
                break;
            case "speed_set":
                speed = Double.parseDouble(parts[1]);
                break;
            case "volume":
                volume = Double.parseDouble(parts[1]);
                break;
            case "switch_audio":
                track = Math.max(-1, Integer.parseInt(parts[1]));
                // It forgets it
                volume = 100;
                break;
            case "get_property":
                handler.line("ANS_" + parts[1] + "=" + (parts[1].equals("time_pos") ? video.told() : 0));
                break;
            default:
        }
        pausing |= command.equals("frame_step") || wasPaused && command.startsWith("pausing_keep ");
    }

    private void seek(String command) throws InterruptedException {
        Thread.sleep(5);
        video.run(command.replaceFirst("^(pausing_keep )?", "pausing_keep "));
        sought = true;
    }
}
