package iped.engine.task.video;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.PrintStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import iped.engine.task.video.FFmpegApi.Plane;
import iped.engine.task.video.PlayerEngine.Status;
import iped.engine.task.video.PlayerVideoFilter.View;
import iped.utils.ChildProcessArgs;
import iped.viewers.api.MediaPlayer.AudioTrack;
import iped.viewers.api.MediaPlayer.Info;

/**
 * Helper process that plays audio and video for the analysis interface, so that
 * a crash or a hang in the FFmpeg libraries, or in the audio drivers, does not
 * affect it. It is started and used by {@link PlayerClient}, through its
 * standard input and output. It writes the audio to the device, and gives the
 * client each frame when it must be shown.
 * <p>
 * It does not open the files: it asks the client for their bytes, with
 * {@link #READ} messages, so the client may take them from anywhere.
 * <p>
 * Its standard error has the messages of the libraries.
 */
public final class PlayerServer {

    static final int MAGIC = 0x49504C59;
    static final int PROTOCOL_VERSION = 1;

    // Sent once when started, after the numbers above, with the version of the
    // libraries or the error
    static final byte READY = 1;
    static final byte START_FAILED = 2;

    // Commands. Those about a file have its number, given by the client. Those that
    // change how it is played also have a number of their own
    static final byte CMD_OPEN = 1;
    static final byte CMD_CLOSE = 2;
    static final byte CMD_DATA = 3;
    static final byte CMD_PLAY = 4;
    static final byte CMD_PAUSE = 5;
    static final byte CMD_SEEK = 6;
    static final byte CMD_STEP = 7;
    static final byte CMD_TRACK = 8;
    // Those kept for the next files
    static final byte CMD_SPEED = 9;
    static final byte CMD_VOLUME = 10;
    static final byte CMD_LOOP = 11;
    static final byte CMD_VIEW = 12;

    // Messages to the client, with the number of the file
    static final byte READ = 1;
    static final byte INFO = 2;
    static final byte FRAME = 3;
    static final byte STATUS = 4;
    static final byte FAILED = 5;
    static final byte CLOSED = 6;

    /**
     * Size of the writes of the pixels: bigger ones are slower in the pipes of
     * Windows.
     */
    static final int PIXELS_CHUNK = 1 << 18;

    /**
     * Interval of the messages with the time being played, in milliseconds.
     */
    private static final int STATUS_INTERVAL = 100;

    private final DataInputStream in;
    private final DataOutputStream out;
    private final FileChannel channel;

    // Of the thread that reads the commands
    private double speed = 1;
    private double volume = 1;
    private boolean loop;
    private View view = new View(1920, 1080, 0, false, false);

    // Guarded by this
    private Media media;
    private boolean changed;

    // Requests for data, guarded by it
    private final Map<Integer, Request> requests = new LinkedHashMap<>();
    private int lastRequest;

    // Where the rows of a picture are put together, guarded by out
    private MemorySegment rows = MemorySegment.NULL;

    private PlayerServer(DataInputStream in, DataOutputStream out, FileChannel channel) {
        this.in = in;
        this.out = out;
        this.channel = channel;
    }

    public static void main(String[] args) throws IOException {
        ChildProcessArgs.decodeAllSystemProperties();
        MemoryLimit.apply();
        // The standard output carries the protocol: whatever else is printed
        // goes to the standard error
        FileOutputStream stdout = new FileOutputStream(FileDescriptor.out);
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.err), true));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stdout, 1 << 16));
        DataInputStream in = new DataInputStream(
                new BufferedInputStream(new FileInputStream(FileDescriptor.in), 1 << 16));

        out.writeInt(MAGIC);
        out.writeInt(PROTOCOL_VERSION);
        if (!FFmpegLibs.isAvailable()) {
            out.writeByte(START_FAILED);
            FFmpegServer.writeString(out, "FFmpeg libraries could not be loaded");
            out.flush();
            System.exit(1);
        }
        raiseTimerResolution();
        out.writeByte(READY);
        String version = FFmpegApi.av_version_info();
        FFmpegServer.writeString(out, version == null ? "unknown" : version);
        out.flush();

        int status = 0;
        try {
            new PlayerServer(in, out, stdout.getChannel()).run();
        } catch (IOException e) {
            FFmpegLibs.log("Ending", e);
            status = 1;
        }
        // Without waiting for what is being played
        Runtime.getRuntime().halt(status);
    }

    /**
     * On Windows the threads wait in steps of 15.6 ms by default, about half the
     * duration of a frame. This changes it just for this process, since Windows 10.
     */
    private static void raiseTimerResolution() {
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            return;
        }
        try {
            SymbolLookup winmm = SymbolLookup.libraryLookup("winmm", Arena.global());
            int ret = (int) Linker.nativeLinker()
                    .downcallHandle(winmm.find("timeBeginPeriod").get(), FunctionDescriptor.of(JAVA_INT, JAVA_INT))
                    .invokeExact(1);
            if (ret != 0) {
                FFmpegLibs.log("Timer resolution not changed: " + ret, null);
            }
        } catch (Throwable e) {
            // The frames are shown a bit less evenly
            FFmpegLibs.log("Timer resolution not changed", e);
        }
    }

    /**
     * A file being played.
     */
    private final class Media implements PlayerEngine.Output {
        final int id;
        final PlayerEngine engine;
        // Number of the last command done, sent with the status, so that the client
        // ignores those from before it
        volatile int command;
        // What was sent to the client, used by the thread that sends it
        Info sentInfo;
        Status sentStatus;
        int sentCommand;
        boolean sentFailure;

        Media(int id, int command, String name, long size, double time, boolean play, int seekId) {
            this.id = id;
            this.command = command;
            engine = new PlayerEngine(new ClientReader(id, size), name, time, play, seekId, this);
        }

        @Override
        public void frame(double time, int width, int height, Plane pixels) {
            try {
                synchronized (out) {
                    out.writeByte(FRAME);
                    out.writeInt(id);
                    out.writeDouble(time);
                    out.writeInt(width);
                    out.writeInt(height);
                    out.flush();
                    writePixels(width, height, pixels);
                }
            } catch (IOException e) {
                clientGone(e);
            }
        }

        @Override
        public void changed() {
            PlayerServer.this.setChanged();
        }
    }

    /**
     * Ends when a message can't be sent: the client ended, or ended this process.
     */
    private static void clientGone(IOException e) {
        FFmpegLibs.log("Ending", e);
        Runtime.getRuntime().halt(1);
    }

    private void writePixels(int width, int height, Plane pixels) throws IOException {
        long rowSize = width * 4L;
        long size = rowSize * height;
        MemorySegment packed;
        if (pixels.linesize() == rowSize) {
            packed = pixels.data().asSlice(pixels.top(), size);
        } else {
            // With padding after each row
            if (rows.byteSize() < size) {
                rows = Arena.ofAuto().allocate(size, 64);
            }
            packed = rows.asSlice(0, size);
            for (int y = 0; y < height; y++) {
                MemorySegment.copy(pixels.data(), pixels.top() + (long) y * pixels.linesize(), packed, y * rowSize,
                        rowSize);
            }
        }
        for (long from = 0; from < size; from += PIXELS_CHUNK) {
            ByteBuffer chunk = packed.asSlice(from, Math.min(PIXELS_CHUNK, size - from)).asByteBuffer();
            while (chunk.hasRemaining()) {
                channel.write(chunk);
            }
        }
    }

    private void run() throws IOException {
        Thread status = new Thread(this::sendStatus, "PlayerStatus");
        status.setDaemon(true);
        status.start();
        while (true) {
            int command = in.read();
            switch (command) {
                case CMD_OPEN: {
                    int id = in.readInt();
                    int number = in.readInt();
                    String name = FFmpegServer.readString(in);
                    long size = in.readLong();
                    double time = in.readDouble();
                    boolean play = in.readBoolean();
                    int seekId = in.readInt();
                    open(new Media(id, number, name, size, time, play, seekId));
                    break;
                }
                case CMD_CLOSE:
                    if (getMedia(in.readInt()) != null) {
                        open(null);
                    }
                    break;
                case CMD_DATA:
                    readData();
                    break;
                case CMD_PLAY:
                    execute(in.readInt(), in.readInt(), PlayerEngine::play);
                    break;
                case CMD_PAUSE:
                    execute(in.readInt(), in.readInt(), PlayerEngine::pause);
                    break;
                case CMD_SEEK: {
                    int id = in.readInt();
                    int number = in.readInt();
                    int seekId = in.readInt();
                    double time = in.readDouble();
                    boolean exact = in.readBoolean();
                    execute(id, number, engine -> engine.seek(seekId, time, exact));
                    break;
                }
                case CMD_STEP: {
                    int id = in.readInt();
                    int number = in.readInt();
                    boolean forward = in.readBoolean();
                    execute(id, number, engine -> engine.step(forward));
                    break;
                }
                case CMD_TRACK: {
                    int id = in.readInt();
                    int number = in.readInt();
                    int track = in.readInt();
                    execute(id, number, engine -> engine.setAudioTrack(track));
                    break;
                }
                case CMD_SPEED:
                    speed = in.readDouble();
                    configure();
                    break;
                case CMD_VOLUME:
                    volume = in.readDouble();
                    configure();
                    break;
                case CMD_LOOP:
                    loop = in.readBoolean();
                    configure();
                    break;
                case CMD_VIEW:
                    view = new View(Math.max(1, in.readInt()), Math.max(1, in.readInt()), in.readInt(),
                            in.readBoolean(), in.readBoolean());
                    configure();
                    break;
                case -1:
                    // The client ended
                    return;
                default:
                    throw new IOException("Unexpected command " + command);
            }
        }
    }

    private synchronized Media getMedia(int id) {
        return media != null && media.id == id ? media : null;
    }

    /**
     * Does what was asked about a file, if it is still the current one.
     */
    private void execute(int id, int number, Consumer<PlayerEngine> action) {
        Media current = getMedia(id);
        // Not with the lock, which the engine takes to tell its changes
        if (current != null) {
            action.accept(current.engine);
            current.command = number;
            setChanged();
        }
    }

    private void configure() {
        Media current;
        synchronized (this) {
            current = media;
        }
        // Not with the lock either
        if (current != null) {
            configure(current.engine);
        }
    }

    private void configure(PlayerEngine engine) {
        engine.setSpeed(speed);
        engine.setVolume(volume);
        engine.setLoop(loop);
        engine.setView(view);
    }

    /**
     * Plays a file in place of the current one, which is closed meanwhile.
     *
     * @param next
     *            or null.
     */
    private void open(Media next) {
        Media old;
        synchronized (this) {
            old = media;
            media = next;
        }
        if (old != null) {
            old.engine.abort();
            Thread closer = new Thread(() -> close(old), "PlayerCloser");
            closer.setDaemon(true);
            closer.start();
        }
        if (next != null) {
            configure(next.engine);
            next.engine.start();
        }
    }

    /**
     * Closes a file and tells it to the client, which ends this process if it takes
     * too long.
     */
    private void close(Media old) {
        old.engine.close();
        try {
            synchronized (out) {
                out.writeByte(CLOSED);
                out.writeInt(old.id);
                out.flush();
            }
        } catch (IOException e) {
            clientGone(e);
        }
    }

    private synchronized void setChanged() {
        changed = true;
        notifyAll();
    }

    /**
     * Sends what changes in what is being played.
     */
    private void sendStatus() {
        try {
            while (true) {
                Media current;
                synchronized (this) {
                    if (!changed) {
                        wait(media == null ? 0 : STATUS_INTERVAL);
                    }
                    changed = false;
                    current = media;
                }
                if (current != null) {
                    sendStatus(current);
                }
            }
        } catch (IOException e) {
            clientGone(e);
        } catch (InterruptedException e) {
            // Never interrupted
        }
    }

    private void sendStatus(Media current) throws IOException {
        // Before the status, which then has the effects of at least that one
        int command = current.command;
        Status status = current.engine.getStatus();
        synchronized (out) {
            if (status.info() != null && status.info() != current.sentInfo) {
                current.sentInfo = status.info();
                out.writeByte(INFO);
                out.writeInt(current.id);
                writeInfo(out, status.info());
            }
            if (status.failure() != null && !current.sentFailure) {
                current.sentFailure = true;
                out.writeByte(FAILED);
                out.writeInt(current.id);
                FFmpegServer.writeString(out, status.failure());
            }
            if (status.info() != null && (!status.equals(current.sentStatus) || command != current.sentCommand)) {
                current.sentStatus = status;
                current.sentCommand = command;
                out.writeByte(STATUS);
                out.writeInt(current.id);
                out.writeInt(command);
                out.writeByte(status.state().ordinal());
                out.writeDouble(status.time());
                out.writeBoolean(status.waiting());
                out.writeInt(status.seekId());
            }
            out.flush();
        }
    }

    private static void writeInfo(DataOutputStream out, Info info) throws IOException {
        out.writeDouble(info.duration());
        out.writeInt(info.width());
        out.writeInt(info.height());
        out.writeDouble(info.frameRate());
        FFmpegServer.writeString(out, info.format());
        FFmpegServer.writeString(out, info.videoCodec());
        out.writeInt(info.audioTracks().size());
        for (AudioTrack track : info.audioTracks()) {
            FFmpegServer.writeString(out, track.language());
            FFmpegServer.writeString(out, track.title());
            FFmpegServer.writeString(out, track.codec());
            out.writeInt(track.channels());
            out.writeInt(track.sampleRate());
        }
        out.writeInt(info.audioTrack());
    }

    static Info readInfo(DataInputStream in) throws IOException {
        double duration = in.readDouble();
        int width = in.readInt();
        int height = in.readInt();
        double frameRate = in.readDouble();
        String format = FFmpegServer.readString(in);
        String videoCodec = FFmpegServer.readString(in);
        int count = in.readInt();
        List<AudioTrack> tracks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String language = FFmpegServer.readString(in);
            String title = FFmpegServer.readString(in);
            String codec = FFmpegServer.readString(in);
            int channels = in.readInt();
            int sampleRate = in.readInt();
            tracks.add(new AudioTrack(language, title, codec, channels, sampleRate));
        }
        return new Info(duration, width, height, frameRate, format, videoCodec, List.copyOf(tracks), in.readInt());
    }

    // The data of the files

    /**
     * A part of a file asked to the client.
     */
    private static final class Request {
        final byte[] buffer;
        int length;
        boolean done;

        Request(byte[] buffer) {
            this.buffer = buffer;
        }
    }

    /**
     * Reads the answer to a request: the number of bytes read, -1 if there was an
     * error, and the bytes.
     */
    private void readData() throws IOException {
        int id = in.readInt();
        int length = in.readInt();
        Request request;
        synchronized (requests) {
            request = requests.remove(id);
        }
        if (request == null || length > request.buffer.length) {
            // Not wanted anymore. Read, not skipped: on Windows, to skip bytes of a pipe
            // does nothing but says that it did, and they would be taken as commands
            byte[] unused = new byte[Math.max(0, Math.min(length, 1 << 16))];
            for (int left = length; left > 0; left -= unused.length) {
                in.readFully(unused, 0, Math.min(left, unused.length));
            }
            return;
        }
        if (length > 0) {
            in.readFully(request.buffer, 0, length);
        }
        synchronized (requests) {
            request.length = length;
            request.done = true;
            requests.notifyAll();
        }
    }

    /**
     * Reads a file from the client, in blocks, the last ones of which are kept:
     * files whose audio is not stored next to the video are read in alternate
     * places.
     */
    private final class ClientReader implements FFmpegLibs.Reader {

        private static final int BLOCK_SIZE = 1 << 18;
        private static final int MAX_BLOCKS = 64;

        private final int mediaId;
        private final long size;
        private final Map<Long, byte[]> blocks = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, byte[]> eldest) {
                return size() > MAX_BLOCKS;
            }
        };

        ClientReader(int mediaId, long size) {
            this.mediaId = mediaId;
            this.size = size;
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public int read(long position, byte[] buffer, int length) throws IOException {
            if (position >= size) {
                return -1;
            }
            long number = position / BLOCK_SIZE;
            byte[] block = blocks.get(number);
            if (block == null) {
                block = request(number * BLOCK_SIZE, (int) Math.min(BLOCK_SIZE, size - number * BLOCK_SIZE));
                blocks.put(number, block);
            }
            int offset = (int) (position - number * BLOCK_SIZE);
            int n = Math.min(length, block.length - offset);
            if (n <= 0) {
                return -1;
            }
            System.arraycopy(block, offset, buffer, 0, n);
            return n;
        }

        private byte[] request(long position, int length) throws IOException {
            Request request = new Request(new byte[length]);
            int id;
            synchronized (requests) {
                id = ++lastRequest;
                requests.put(id, request);
            }
            synchronized (out) {
                out.writeByte(READ);
                out.writeInt(mediaId);
                out.writeInt(id);
                out.writeLong(position);
                out.writeInt(length);
                out.flush();
            }
            synchronized (requests) {
                try {
                    while (!request.done) {
                        requests.wait();
                    }
                } catch (InterruptedException e) {
                    // Closing: the reading functions of the libraries see it
                    Thread.currentThread().interrupt();
                    requests.remove(id);
                    throw new InterruptedIOException();
                }
            }
            if (request.length < 0) {
                throw new IOException("The client could not read " + length + " bytes at " + position);
            }
            return request.length == length ? request.buffer : Arrays.copyOf(request.buffer, request.length);
        }
    }
}
