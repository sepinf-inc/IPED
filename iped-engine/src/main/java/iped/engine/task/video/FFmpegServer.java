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
import java.nio.charset.StandardCharsets;

import iped.engine.task.video.FFmpegApi.Plane;
import iped.utils.ChildProcessArgs;

/**
 * Helper process that makes the video thumbs with the FFmpeg libraries, so that
 * a crash or a hang in them does not affect the processing. It is started and
 * used by {@link FFmpegHelper}, through its standard input and output, and does
 * one video at a time:
 * <ol>
 * <li>{@link #CMD_OPEN}: opens a video and answers with its information;</li>
 * <li>{@link #CMD_EXTRACT}: extracts and sends the frames, then closes it, or
 * {@link #CMD_CLOSE}: just closes it.</li>
 * </ol>
 * Its standard error has the messages of the libraries and the verbose output.
 */
public final class FFmpegServer {

    static final int MAGIC = 0x49504544;
    static final int PROTOCOL_VERSION = 1;

    // Sent once when started
    static final byte READY = 1;
    static final byte START_FAILED = 2;

    // Commands
    static final byte CMD_OPEN = 1;
    static final byte CMD_EXTRACT = 2;
    static final byte CMD_CLOSE = 3;
    static final byte CMD_EXIT = 4;

    // Answers to CMD_OPEN
    static final byte OPENED = 1;
    static final byte NOT_OPENED = 2;

    // Items of the answer to CMD_EXTRACT
    static final byte FRAME = 1;
    static final byte END = 2;

    // Answer to CMD_CLOSE
    static final byte CLOSED = 1;

    private final DataInputStream in;
    private final DataOutputStream out;
    private byte[] row = new byte[0];

    private FFmpegServer(DataInputStream in, DataOutputStream out) {
        this.in = in;
        this.out = out;
    }

    public static void main(String[] args) throws IOException {
        ChildProcessArgs.decodeAllSystemProperties();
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
            writeString(out, "FFmpeg libraries could not be loaded, see the errors above");
            out.flush();
            System.exit(1);
        }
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
            if (command != CMD_OPEN) {
                throw new IOException("Unexpected command " + command);
            }
            serve();
        }
    }

    /**
     * Opens a video, answers with its information and waits for the next command.
     */
    private void serve() throws IOException {
        File file = new File(readString(in));
        int timeoutInfo = in.readInt();
        FFmpegLibs.setVerbose(in.readBoolean());

        FFmpegVideo video = null;
        try {
            video = FFmpegVideo.open(file, timeoutInfo);
        } catch (Throwable e) {
            // e.g. out of memory: the video is not opened, the helper goes on
            e.printStackTrace();
        }
        if (video == null) {
            out.writeByte(NOT_OPENED);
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

    static void writeString(DataOutput out, String s) throws IOException {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    static String readString(DataInput in) throws IOException {
        int length = in.readInt();
        if (length < 0) {
            return null;
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
