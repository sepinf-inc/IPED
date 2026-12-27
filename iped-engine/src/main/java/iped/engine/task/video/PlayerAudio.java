package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_channel_layout_describe;
import static iped.engine.task.video.FFmpegApi.av_frame_alloc;
import static iped.engine.task.video.FFmpegApi.av_frame_free;
import static iped.engine.task.video.FFmpegApi.av_frame_unref;
import static iped.engine.task.video.FFmpegApi.av_get_sample_fmt_name;
import static iped.engine.task.video.FFmpegApi.avcodec_flush_buffers;
import static iped.engine.task.video.FFmpegApi.avcodec_free_context;
import static iped.engine.task.video.FFmpegApi.avcodec_receive_frame;
import static iped.engine.task.video.FFmpegApi.avcodec_send_packet;
import static iped.engine.task.video.FFmpegHeaders.AV_CHANNEL_ORDER_UNSPEC;
import static iped.engine.task.video.FFmpegHeaders.AV_NOPTS_VALUE;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import iped.engine.task.video.FFmpegApi.AVChannelLayout;
import iped.engine.task.video.FFmpegApi.AVCodecContext;
import iped.engine.task.video.FFmpegApi.AVFrame;
import iped.engine.task.video.FFmpegApi.AVRational;
import iped.engine.task.video.FFmpegApi.AVStream;

/**
 * Decodes the audio of the media player and writes it to the device, in a
 * thread of its own. The clock of the player follows what is heard.
 */
final class PlayerAudio {

    /**
     * Highest speed at which the audio is heard. It keeps its pitch, so speech is
     * understood well above the normal speed, but not beyond this.
     */
    static final double MAX_SPEED = 4;

    /**
     * Bytes given to the device at once: 20 ms, so that changes of the volume do
     * not take longer than what it has to play.
     */
    private static final int CHUNK = PlayerAudioDevice.RATE / 50 * PlayerAudioDevice.FRAME_SIZE;

    /**
     * Difference, in seconds, between the timestamp of a frame and the end of the
     * one before it, from which they are not taken as continuous.
     */
    private static final double MAX_GAP = 0.1;

    /**
     * Longest gap filled with silence, in seconds. Longer ones may come from wrong
     * timestamps: they are filled only while the video has something to show, else
     * the time just jumps.
     */
    private static final double MAX_SILENCE = 30;

    /**
     * How far back, in seconds, the timestamps go when a part is repeated, which is
     * not heard again. If more, what follows is something else, e.g. another
     * recording in the same file.
     */
    private static final double MAX_REPEATED = 2;

    /**
     * Seconds of audio that the filters do not take, before any that they do, after
     * which it is told that it can't be played.
     */
    private static final double MAX_REFUSED = 2;

    /**
     * How FFmpeg describes the channels of the sound from all around, as that of 360
     * degrees videos.
     */
    private static final Pattern AMBISONIC = Pattern.compile("ambisonic ([0-9])([+].*)?");

    private final PlayerEngine engine;
    private final Object lock;
    final int index;
    private final double timeBase;
    private final AVRational streamTimeBase;
    private AVCodecContext decoder;
    private AVFrame frame;
    private AVFrame filtered;
    private Thread thread;

    // Guarded by the lock of the engine
    final PlayerPackets packets = new PlayerPackets();
    private PlayerAudioOutput output;
    // If what is written before starting was, since the last seek
    private boolean ready;
    // If any audio, not just silence, was written to the device
    private boolean anyWritten;
    // If all was heard
    private boolean finished;
    // If silence is written while the video goes on, before audio of much later
    private boolean holding;
    // If there is no device, or it failed, and why
    private boolean broken;
    private String failure;

    // Of the thread
    private int serial = -1;
    private int generation;
    private PlayerFilterGraph graph;
    private int rate;
    private int format;
    private String layout;
    private double speed;
    // If the filters do not take the format of the last frame, and how many seconds
    // they did not take
    private boolean refused;
    private double refusedSeconds;
    // Time of the end of the last frame decoded, of the end of the last one given to
    // the filters, and of the first sample that they will give
    private double decodedTime = Double.NaN;
    private double inputTime = Double.NaN;
    // If what was decoded after a seek reached the time asked, by its timestamps
    private boolean reached;
    private double outputTime = Double.NaN;
    private byte[] samples = new byte[CHUNK];

    /**
     * @param decoder
     *            open, freed when this is closed.
     */
    PlayerAudio(PlayerEngine engine, AVStream stream, int index, AVCodecContext decoder) {
        this.engine = engine;
        this.lock = engine.lock;
        this.index = index;
        this.decoder = decoder;
        streamTimeBase = stream.time_base();
        timeBase = streamTimeBase.num() / (double) streamTimeBase.den();
    }

    void start() {
        thread = new Thread(this::run, "PlayerAudio");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    /**
     * Waits for the thread to end, after the engine is closing or this is not its
     * audio anymore, and frees all.
     */
    void close() throws InterruptedException {
        PlayerAudioOutput open;
        synchronized (lock) {
            broken = true;
            open = output;
            lock.notifyAll();
        }
        if (open != null) {
            // Ends a write waiting for space
            open.flush();
        }
        if (thread != null) {
            thread.join();
        }
        synchronized (lock) {
            packets.clear();
        }
        if (decoder != null) {
            avcodec_free_context(decoder);
            decoder = null;
        }
    }

    // Called with the lock held

    /**
     * @return if it is being decoded and heard: the player waits for it, and its
     *         clock follows it.
     */
    boolean isActive() {
        return !broken && engine.getSpeed() <= MAX_SPEED;
    }

    boolean isBroken() {
        return broken;
    }

    /**
     * @return if nothing could be heard, up to the end.
     */
    boolean isEmpty() {
        return broken || (finished && !anyWritten && isActive());
    }

    String getFailure() {
        return failure;
    }

    /**
     * @return if it can start being heard.
     */
    boolean isReady() {
        return ready || finished || !isActive();
    }

    boolean isFinished() {
        return finished || !isActive();
    }

    /**
     * @return if there is nothing to be heard now, although it may not have ended.
     */
    boolean isDrained() {
        return output == null || output.isDrained();
    }

    /**
     * @return if what was read of it is for much later than what the video shows.
     */
    boolean isHolding() {
        return holding && isActive();
    }

    /**
     * Discards all because of a seek.
     */
    void reset() {
        packets.clear();
        ready = false;
        finished = false;
        if (output != null) {
            output.flush();
        }
    }

    void setRunning(boolean running) {
        if (output != null && !broken) {
            if (running) {
                output.start();
            } else {
                output.stop();
            }
        }
    }

    // The thread

    private void run() {
        PlayerAudioOutput opened = null;
        try {
            // Opening the device may take long: the video does not wait for it to
            // show its first frame
            opened = new PlayerAudioOutput(engine.getAudioOpener().open(PlayerAudioOutput.BUFFER));
            synchronized (lock) {
                output = opened;
                if (engine.isRunning()) {
                    // The video did not wait for it: enough was read before
                    output.start();
                }
            }
            frame = av_frame_alloc();
            filtered = av_frame_alloc();
            if (frame == null || filtered == null) {
                throw new IOException("Out of memory");
            }
            decode();
        } catch (InterruptedException e) {
            // closing
        } catch (IOException | RuntimeException e) {
            FFmpegLibs.log("Audio failed", e);
            synchronized (lock) {
                failure = e.getMessage();
            }
        } finally {
            synchronized (lock) {
                // Goes on without it
                broken = true;
                output = null;
                packets.clear();
                engine.update();
            }
            if (opened != null) {
                opened.close();
            }
            if (graph != null) {
                graph.close();
            }
            av_frame_free(frame);
            av_frame_free(filtered);
        }
    }

    private void decode() throws IOException, InterruptedException {
        while (true) {
            PlayerPackets.Entry entry = take();
            if (entry == null) {
                return;
            }
            try {
                if (entry.serial() != serial) {
                    avcodec_flush_buffers(decoder);
                    closeGraph();
                    serial = entry.serial();
                    generation = output.getGeneration();
                    decodedTime = Double.NaN;
                    inputTime = Double.NaN;
                    reached = false;
                }
                // Errors are like corrupt packets: skipped
                avcodec_send_packet(decoder, entry.packet());
                boolean wanted = true;
                while (wanted && avcodec_receive_frame(decoder, frame) >= 0) {
                    try {
                        wanted = play(frame, entry.time());
                    } finally {
                        av_frame_unref(frame);
                    }
                }
                if (wanted && entry.isEnd()) {
                    finishGraph();
                    finish();
                }
                if (entry.isEnd()) {
                    // To decode again after a seek
                    avcodec_flush_buffers(decoder);
                }
            } finally {
                entry.free();
            }
        }
    }

    /**
     * @return the next packet, or null if this is closing.
     */
    private PlayerPackets.Entry take() throws IOException, InterruptedException {
        while (true) {
            synchronized (lock) {
                if (broken || engine.isClosing()) {
                    return null;
                }
                PlayerPackets.Entry entry = packets.poll();
                if (entry != null) {
                    lock.notifyAll();
                    if (isActive() || entry.isEnd()) {
                        return entry;
                    }
                    // Too fast to be heard
                    entry.free();
                    continue;
                }
                if (engine.isRunning() && isActive()) {
                    if (output.isDrained()) {
                        engine.audioDrained();
                    }
                    lock.wait(20);
                } else {
                    lock.wait();
                }
            }
            checkOutput();
        }
    }

    private void checkOutput() throws IOException {
        double before = engine.clock.get();
        if (!output.updateClock(engine.clock)) {
            throw new IOException("The audio device stopped playing");
        }
        if (Math.abs(engine.clock.get() - before) > MAX_GAP) {
            // It went over a time without audio: the video may be waiting for the end of it
            synchronized (lock) {
                lock.notifyAll();
            }
        }
    }

    /**
     * Writes a frame to the device.
     *
     * @param packetTime
     *            that of the last packet given to the decoder, in seconds.
     * @return false if it is not wanted anymore, after a seek.
     */
    private boolean play(AVFrame frame, double packetTime) throws IOException, InterruptedException {
        int count = frame.nb_samples();
        int frameRate = frame.sample_rate();
        if (count <= 0 || frameRate <= 0) {
            return true;
        }
        double start = engine.waitStart(serial);
        if (Double.isNaN(start)) {
            return false;
        }
        double seconds = count / (double) frameRate;
        long pts = frame.best_effort_timestamp();
        double time = pts == AV_NOPTS_VALUE ? Double.NaN : engine.getTime(pts * timeBase);
        if (time + seconds > start && time - start <= MAX_SILENCE) {
            reached = true;
        }
        if (Double.isNaN(time)) {
            // As the frames of a packet after its first one. The first one after a seek
            // is not after its packet, which may be long before the time seeked to
            time = !Double.isNaN(decodedTime) ? decodedTime : packetTime < start ? packetTime : start;
        }
        if (Math.abs(time - inputTime) > MAX_GAP) {
            synchronized (lock) {
                if (packets.goOnFrom(inputTime + seconds, MAX_GAP)) {
                    // Those after it are as if there was no gap: only its timestamp is wrong
                    time = inputTime;
                }
            }
        }
        decodedTime = time + seconds;
        boolean first = Double.isNaN(inputTime);
        if (first && time + seconds <= start) {
            // Before the time seeked to
            return true;
        }
        String frameLayout = getLayout(frame.ch_layout());
        boolean sameFormat = frameRate == rate && frame.format() == format && frameLayout.equals(layout);
        if (refused && sameFormat && !anyWritten) {
            // Nothing to hear yet: there is no need to wait for its time
            return refuse(seconds);
        }
        double end = first ? start : inputTime;
        if (time - end > MAX_GAP) {
            double at = end;
            synchronized (lock) {
                if (output.isDrained()) {
                    // The video may have gone on while the next audio was not read yet
                    at = Math.max(at, engine.clock.get());
                }
            }
            if (at > end) {
                // What the filters still have is of before it: the clock would go back
                closeGraph();
            } else {
                finishGraph();
            }
            if (!fillGap(at, time)) {
                return false;
            }
            outputTime = Double.NaN;
            // Not filled again if the filters do not take this one: those that they do not
            // take are heard as silence
            inputTime = time;
        } else if (!first && inputTime - time > MAX_GAP) {
            if (reached ? time + seconds <= inputTime && inputTime - time <= MAX_REPEATED : time + seconds <= start) {
                // Heard already, or before the time seeked to, which is not known of the first
                // frame if it has no timestamp
                return true;
            }
            outputTime = Double.NaN;
        }

        double wantedSpeed;
        synchronized (lock) {
            wantedSpeed = Math.min(MAX_SPEED, engine.getSpeed());
        }
        if (!sameFormat || wantedSpeed != speed) {
            finishGraph();
            rate = frameRate;
            format = frame.format();
            layout = frameLayout;
            speed = wantedSpeed;
            refused = false;
        }
        if (!filter(frame)) {
            return refuse(seconds);
        }
        if (Double.isNaN(outputTime)) {
            outputTime = time;
        } else if (!first) {
            // The timestamps may drift from the count of samples
            outputTime += (time - inputTime) / 10;
        }
        inputTime = time + seconds;
        return writeFiltered();
    }

    /**
     * Counts a frame that the filters do not take, as those of damaged packets, which
     * may tell anything: the others are heard.
     *
     * @return true, as what comes after it is wanted.
     * @throws IOException
     *             if there were too many, and nothing else.
     */
    private boolean refuse(double seconds) throws IOException {
        refusedSeconds += seconds;
        if (refusedSeconds > MAX_REFUSED && !anyWritten) {
            throw new IOException("Audio of " + rate + " Hz, " + layout + " can't be played");
        }
        return true;
    }

    /**
     * Gives a frame to the filters, made for its format if there are none.
     *
     * @return false if they do not take it, nor others of its format.
     */
    private boolean filter(AVFrame frame) {
        if (refused) {
            return false;
        }
        try {
            if (graph == null) {
                graph = buildGraph(frame.ch_layout().nb_channels());
            }
            graph.add(frame);
            return true;
        } catch (IOException e) {
            FFmpegLibs.log("Audio of " + rate + " Hz, " + layout + " not played", e);
            closeGraph();
            refused = true;
            return false;
        }
    }

    /**
     * @return the layout of the channels as FFmpeg describes it, or just how many
     *         they are if it is not known.
     */
    private static String getLayout(AVChannelLayout channels) {
        String known = channels.order() == AV_CHANNEL_ORDER_UNSPEC ? null : av_channel_layout_describe(channels);
        return known == null ? channels.nb_channels() + "C" : known;
    }

    private PlayerFilterGraph buildGraph(int channels) throws IOException {
        boolean known = !layout.equals(channels + "C");
        if (!known && channels > 2) {
            // The usual ones when there are that many could include one for bass, which is
            // not heard
            return buildGraph(layout, getMixer(channels));
        }
        String mixer = getMixer(layout);
        try {
            return buildGraph(known ? layout : channels + "c", mixer);
        } catch (IOException e) {
            if (!mixer.isEmpty()) {
                throw e;
            }
            // FFmpeg does not know how to mix those channels
            return buildGraph(layout, getMixer(channels));
        }
    }

    private PlayerFilterGraph buildGraph(String inputLayout, String mixer) throws IOException {
        String formatName = av_get_sample_fmt_name(format);
        if (formatName == null) {
            throw new IOException("Unknown audio format");
        }
        StringBuilder filters = new StringBuilder(mixer);
        // Each filter from 0.5 to 2: it skips samples above it
        double left = speed;
        while (Math.abs(left - 1) > 1e-6) {
            double tempo = Math.max(0.5, Math.min(2, left));
            filters.append("atempo=").append(tempo).append(',');
            left /= tempo;
        }
        filters.append("aresample=").append(PlayerAudioDevice.RATE);
        filters.append(",aformat=sample_fmts=s16:channel_layouts=stereo:sample_rates=");
        filters.append(PlayerAudioDevice.RATE);
        return new PlayerFilterGraph(false,
                Map.of("time_base", streamTimeBase.num() + "/" + streamTimeBase.den(), "sample_rate",
                        String.valueOf(rate), "sample_fmt", formatName, "channel_layout", inputLayout),
                filters.toString(), 1);
    }

    /**
     * @return the filter that mixes channels of which nothing is known: all are
     *         heard, in both sides.
     */
    private static String getMixer(int channels) {
        StringBuilder all = new StringBuilder("c0");
        for (int i = 1; i < channels; i++) {
            all.append("+c").append(i);
        }
        return "pan=stereo|c0<" + all + "|c1<" + all + ",";
    }

    /**
     * @param layout
     *            of the channels, as FFmpeg describes it.
     * @return the filter that mixes them, if there is no usual one or it would leave
     *         some out: of those with the same name, e.g. 4 channels (FL+FR+FL+FR),
     *         it just uses the first one. Else an empty text.
     */
    static String getMixer(String layout) {
        Matcher ambisonic = AMBISONIC.matcher(layout);
        if (ambisonic.matches()) {
            return getAmbisonicMixer(Integer.parseInt(ambisonic.group(1)), "+stereo".equals(ambisonic.group(2)));
        }
        if (!FFmpegAudio.hasRepeatedNames(layout)) {
            return "";
        }
        String[] names = layout.substring(layout.indexOf('(') + 1, layout.lastIndexOf(')')).split("\\+");
        List<String> left = new ArrayList<>();
        List<String> right = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            // Those that are not of a side are heard in both
            if (!names[i].endsWith("R")) {
                left.add("c" + i);
            }
            if (!names[i].endsWith("L")) {
                right.add("c" + i);
            }
        }
        return "pan=stereo|c0<" + String.join("+", left.isEmpty() ? right : left) + "|c1<"
                + String.join("+", right.isEmpty() ? left : right) + ",";
    }

    /**
     * Mixes the sound from all around as two microphones, turned to the left and to
     * the right, would record it. The first channel has all of it, and the second one
     * what comes from the left less what comes from the right. The sum of all the
     * channels would not have what comes from behind.
     *
     * @param order
     *            which tells how many channels there are.
     * @param stereo
     *            if two more follow them, of sound that does not turn with the
     *            camera.
     */
    private static String getAmbisonicMixer(int order, boolean stereo) {
        String left = "c0" + (order > 0 ? "+c1" : "");
        String right = "c0" + (order > 0 ? "-c1" : "");
        if (stereo) {
            int next = (order + 1) * (order + 1);
            left += "+c" + next;
            right += "+c" + (next + 1);
        }
        return "pan=stereo|c0<" + left + "|c1<" + right + ",";
    }

    private void closeGraph() {
        if (graph != null) {
            graph.close();
            graph = null;
        }
        outputTime = Double.NaN;
    }

    /**
     * Writes what the filters still have, and closes them.
     */
    private void finishGraph() throws IOException, InterruptedException {
        if (graph != null) {
            graph.add(null);
            writeFiltered();
            double time = outputTime;
            closeGraph();
            outputTime = time;
        }
    }

    /**
     * Writes to the device what the filters give.
     *
     * @return false if it is not wanted anymore, after a seek.
     */
    private boolean writeFiltered() throws IOException, InterruptedException {
        boolean wanted = true;
        while (wanted && graph.get(filtered)) {
            int length = filtered.nb_samples() * PlayerAudioDevice.FRAME_SIZE;
            MemorySegment data = filtered.data(0);
            if (data != null && length > 0) {
                if (samples.length < length) {
                    samples = new byte[length];
                }
                MemorySegment.copy(data.reinterpret(length), JAVA_BYTE, 0, samples, 0, length);
                synchronized (lock) {
                    anyWritten = true;
                }
                wanted = write(samples, length, outputTime, speed);
                outputTime += filtered.nb_samples() * speed / PlayerAudioDevice.RATE;
            }
            av_frame_unref(filtered);
        }
        return wanted;
    }

    /**
     * Writes silence for a time without audio. If it is a long one, only while the
     * video has something to show meanwhile: otherwise it would be skipped, as the
     * clock follows the audio.
     *
     * @param from
     *            what is being heard or shown when it starts, in seconds.
     * @param to
     *            time of the next audio.
     * @return false if it is not wanted anymore, after a seek.
     */
    private boolean fillGap(double from, double to) throws IOException, InterruptedException {
        double at = from;
        byte[] zeros = new byte[CHUNK];
        try {
            while (at < to) {
                double silenceSpeed;
                synchronized (lock) {
                    holding = to - at > MAX_SILENCE;
                    // If more audio of before it comes, only its timestamp is wrong
                    if (holding && (packets.hasBefore(to - MAX_GAP) || !engine.isVideoExpected(to - MAX_SILENCE))) {
                        return true;
                    }
                    silenceSpeed = Math.min(MAX_SPEED, engine.getSpeed());
                }
                double frameSeconds = silenceSpeed / PlayerAudioDevice.RATE;
                int count = (int) Math.min(CHUNK / PlayerAudioDevice.FRAME_SIZE, Math.ceil((to - at) / frameSeconds));
                if (!write(zeros, count * PlayerAudioDevice.FRAME_SIZE, at, silenceSpeed)) {
                    return false;
                }
                at += count * frameSeconds;
            }
            reached = true;
            return true;
        } finally {
            synchronized (lock) {
                holding = false;
                // What was read is taken into account again
                lock.notifyAll();
            }
        }
    }

    /**
     * Writes samples to the device, waiting while it is full.
     *
     * @return false if they are not wanted anymore, after a seek.
     */
    private boolean write(byte[] data, int length, double time, double speed) throws IOException, InterruptedException {
        int offset = 0;
        while (offset < length) {
            double volume;
            synchronized (lock) {
                while (true) {
                    if (broken || engine.isStale(serial) || !isActive()) {
                        return false;
                    }
                    if (engine.isRunning() || !output.isFull()) {
                        break;
                    }
                    // It has what is needed to start
                    setReady();
                    if (!engine.isRunning()) {
                        lock.wait();
                    }
                }
                volume = engine.getVolume();
            }
            int count = Math.min(length - offset, CHUNK);
            double at = time + offset / PlayerAudioDevice.FRAME_SIZE * speed / PlayerAudioDevice.RATE;
            int n = output.write(data, offset, count, at, speed, volume, generation);
            offset += n;
            if (n == 0) {
                Thread.sleep(5);
            }
            checkOutput();
        }
        return true;
    }

    private void setReady() {
        if (!ready) {
            ready = true;
            engine.update();
        }
    }

    /**
     * Waits for the end of the audio to be heard.
     */
    private void finish() throws IOException, InterruptedException {
        while (true) {
            synchronized (lock) {
                if (broken || engine.isStale(serial)) {
                    return;
                }
                setReady();
                if (output.isDrained()) {
                    finished = true;
                    engine.update();
                    return;
                }
                lock.wait(engine.isRunning() ? 10 : 0);
            }
            checkOutput();
        }
    }
}
