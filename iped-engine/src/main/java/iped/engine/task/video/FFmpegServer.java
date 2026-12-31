package iped.engine.task.video;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;

import iped.engine.task.video.FFmpegApi.Plane;
import iped.utils.ChildProcessArgs;

/**
 * Helper process that makes the video thumbs and converts audio with the FFmpeg
 * libraries, so that a crash or a hang in them does not affect the processing.
 * It is started and used by {@link FFmpegHelper}, through its standard input and
 * output, and does one video at a time:
 * <ol>
 * <li>{@link #CMD_OPEN}: opens a video file and answers with its information,
 * or {@link #CMD_OPEN_STREAM}: the same for a video that is not a file, which
 * the helper reads from the client with {@link #READ} requests, sent before the
 * answers to this and the next commands;</li>
 * <li>{@link #CMD_EXTRACT}: extracts and sends the frames, then closes it, or
 * {@link #CMD_CLOSE}: just closes it.</li>
 * </ol>
 * or one conversion ({@link #CMD_CONVERT_AUDIO}), which is just one command.
 * Its standard error has the messages of the libraries and the verbose output.
 */
public final class FFmpegServer {

    static final int MAGIC = 0x49504544;
    static final int PROTOCOL_VERSION = 6;

    // Sent once when started
    static final byte READY = 1;
    static final byte START_FAILED = 2;

    // Commands
    static final byte CMD_OPEN = 1;
    static final byte CMD_EXTRACT = 2;
    static final byte CMD_CLOSE = 3;
    static final byte CMD_EXIT = 4;
    static final byte CMD_OPEN_STREAM = 5;
    static final byte CMD_CONVERT_AUDIO = 6;

    // Request for bytes of a video opened with CMD_OPEN_STREAM, or of audio that is
    // not a file: position (long) and length (int). The client answers with the
    // number of bytes read (int, -1 at the end) and the bytes
    static final byte READ = 9;

    // Answers to CMD_OPEN
    static final byte OPENED = 1;
    // Followed by if the time given for it ended (boolean)
    static final byte NOT_OPENED = 2;

    // Items of the answer to CMD_EXTRACT
    static final byte FRAME = 1;
    static final byte END = 2;

    /**
     * Sent after the pixels of each frame: if the JVM crashes, the message it
     * writes may fall among them, and the rest of the frame would be shifted.
     */
    static final int FRAME_END = 0x46454E44;

    // Answer to CMD_CLOSE
    static final byte CLOSED = 1;

    // Answer to CMD_CONVERT_AUDIO
    static final byte CONVERTED = 1;

    private final DataInputStream in;
    private final DataOutputStream out;
    private byte[] row = new byte[0];

    private FFmpegServer(DataInputStream in, DataOutputStream out) {
        this.in = in;
        this.out = out;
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
            writeString(out, "FFmpeg libraries could not be loaded: " + FFmpegLibs.getLoadError());
            out.flush();
            System.exit(1);
        }
        // If the client ends while a video is decoded, which is only seen when
        // something is sent to it
        ProcessHandle.current().parent()
                .ifPresent(client -> client.onExit().thenRun(() -> Runtime.getRuntime().halt(1)));
        // What loading the libraries left in the heap: the helper needs little
        System.gc();
        out.writeByte(READY);
        String version = FFmpegApi.av_version_info();
        writeString(out, version == null ? "unknown" : version);
        out.flush();

        new FFmpegServer(in, out).run();
        System.exit(0);
    }

    private void run() throws IOException {
        while (true) {
            int command = in.read();
            if (command < 0 || command == CMD_EXIT) {
                return;
            }
            if (command == CMD_CONVERT_AUDIO) {
                convertAudio();
            } else if (command == CMD_OPEN || command == CMD_OPEN_STREAM) {
                serve(command == CMD_OPEN_STREAM);
            } else {
                throw new IOException("Unexpected command " + command);
            }
        }
    }

    /**
     * Opens a video, answers with its information and waits for the next command.
     *
     * @param stream
     *            if the video is not a file: it is read from the client.
     */
    private void serve(boolean stream) throws IOException {
        String name = readString(in);
        long size = stream ? in.readLong() : 0;
        int timeoutInfo = in.readInt();
        FFmpegLibs.setVerbose(in.readBoolean());

        FFmpegVideo video = null;
        long deadline = FFmpegLibs.deadline(timeoutInfo);
        try {
            video = stream ? FFmpegVideo.open(new ClientReader(size), name, timeoutInfo)
                    : FFmpegVideo.open(new File(name), timeoutInfo);
        } catch (Throwable e) {
            // e.g. out of memory: the video is not opened, the helper goes on
            e.printStackTrace();
        }
        if (video == null) {
            out.writeByte(NOT_OPENED);
            out.writeBoolean(FFmpegLibs.isExpired(deadline));
            out.flush();
            return;
        }
        // The video is closed before answering: if freeing what it used crashes
        // the helper, the crash is counted for this video, not the next one
        boolean closed = false;
        try {
            out.writeByte(OPENED);
            video.getInfo().write(out);
            out.flush();

            int command = in.readByte();
            if (command == CMD_CLOSE) {
                video.close();
                closed = true;
                out.writeByte(CLOSED);
                out.flush();
                return;
            }
            if (command != CMD_EXTRACT) {
                throw new IOException("Unexpected command " + command);
            }
            int numThumbs = in.readInt();
            int width = in.readInt();
            int height = in.readInt();
            int timeoutProcess = in.readInt();
            int threads = in.readInt();
            FFmpegVideo.ExtractResult result;
            try {
                result = video.extract(numThumbs, width, height, timeoutProcess, threads, this::writeFrame);
            } catch (FrameWriteException e) {
                throw e.getCause();
            } catch (Throwable e) {
                // The frames sent before it are kept
                e.printStackTrace();
                result = video.getExtractResult();
                if (result == null) {
                    result = new FFmpegVideo.ExtractResult();
                }
                result.error = e.toString();
            }
            video.close();
            closed = true;
            out.writeByte(END);
            result.write(out);
            out.flush();

        } finally {
            if (!closed) {
                video.close();
            }
        }
    }

    /**
     * Converts the audio of a file, or of what is read from the client, to a WAV
     * file and answers with the result.
     */
    private void convertAudio() throws IOException {
        boolean stream = in.readBoolean();
        String name = readString(in);
        long size = stream ? in.readLong() : 0;
        File wav = new File(readString(in));
        int sampleRate = in.readInt();
        int timeout = in.readInt();
        FFmpegLibs.setVerbose(in.readBoolean());

        FFmpegAudio.Result result;
        try {
            if (stream) {
                result = FFmpegAudio.convert(new ClientReader(size), name, wav, sampleRate, timeout);
            } else {
                File file = new File(name);
                try (FFmpegLibs.FileReader reader = new FFmpegLibs.FileReader(file)) {
                    result = FFmpegAudio.convert(reader, file.getName(), wav, sampleRate, timeout);
                }
            }
        } catch (Throwable e) {
            // e.g. out of memory or of disk space: the helper goes on
            e.printStackTrace();
            result = new FFmpegAudio.Result();
            result.error = e.toString();
        }
        out.writeByte(CONVERTED);
        result.write(out);
        out.flush();
    }

    /**
     * Reads a video that is not a file from the client, which answers the
     * {@link #READ} requests while it waits for the answer to a command.
     */
    private final class ClientReader implements FFmpegLibs.Reader {

        private final long size;

        ClientReader(long size) {
            this.size = size;
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public int read(long position, byte[] buffer, int length) throws IOException {
            out.writeByte(READ);
            out.writeLong(position);
            out.writeInt(length);
            out.flush();
            int n = in.readInt();
            if (n > length) {
                throw new IOException("Read " + n + " bytes instead of at most " + length);
            }
            if (n > 0) {
                in.readFully(buffer, 0, n);
            }
            return n;
        }
    }

    /**
     * Sends a frame of packed BGR pixels.
     */
    private void writeFrame(int width, int height, Plane pixels) {
        try {
            out.writeByte(FRAME);
            out.writeInt(width);
            out.writeInt(height);
            int rowLength = width * 3;
            if (row.length < rowLength) {
                row = new byte[rowLength];
            }
            for (int y = 0; y < height; y++) {
                pixels.getRow(y, row, 0, rowLength);
                out.write(row, 0, rowLength);
            }
            out.writeInt(FRAME_END);
        } catch (IOException e) {
            throw new FrameWriteException(e);
        }
    }

    /**
     * The client is gone: the helper must end.
     */
    private static class FrameWriteException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        FrameWriteException(IOException cause) {
            super(cause);
        }

        @Override
        public synchronized IOException getCause() {
            return (IOException) super.getCause();
        }
    }

    /**
     * Writes the characters as they are: the name of a file may have half of a
     * surrogate pair, e.g. if it was cut in the middle of an emoji, which no
     * encoding keeps.
     */
    static void writeString(DataOutput out, String s) throws IOException {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        ByteBuffer bytes = ByteBuffer.allocate(2 * s.length());
        bytes.asCharBuffer().put(s);
        out.writeInt(s.length());
        out.write(bytes.array());
    }

    static String readString(DataInput in) throws IOException {
        int length = in.readInt();
        if (length < 0) {
            return null;
        }
        byte[] bytes = new byte[Math.multiplyExact(2, length)];
        in.readFully(bytes);
        return ByteBuffer.wrap(bytes).asCharBuffer().toString();
    }
}
