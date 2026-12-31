package iped.viewers.mplayer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinError;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;

/**
 * A pipe that MPlayer opens as if it was a file to write its frames, so that
 * nothing is written to a disk.
 */
final class FramePipe {

    private static final int BUFFER = 1 << 20;

    // Not in JNA
    private static final int PIPE_REJECT_REMOTE_CLIENTS = 8;

    private final String path;
    // On Windows, else null
    private final WinNT.HANDLE handle;
    private boolean opened;

    /**
     * Creates it.
     */
    FramePipe() throws IOException {
        String name = "iped-frame-" + UUID.randomUUID();
        if (Platform.isWindows()) {
            path = "\\\\.\\pipe\\" + name;
            handle = Kernel32.INSTANCE.CreateNamedPipe(path, WinBase.PIPE_ACCESS_INBOUND,
                    WinBase.PIPE_TYPE_BYTE | WinBase.PIPE_READMODE_BYTE | WinBase.PIPE_WAIT
                            | PIPE_REJECT_REMOTE_CLIENTS,
                    1, 0, BUFFER, 0, ChildProcesses.getPipeSecurity());
            if (handle == null || WinBase.INVALID_HANDLE_VALUE.equals(handle)) {
                throw new IOException("Could not create a pipe: error " + Kernel32.INSTANCE.GetLastError());
            }
        } else {
            handle = null;
            path = new File(ProgramFile.createFolder(), name).getPath();
            try {
                Process process = new ProcessBuilder("mkfifo", "-m", "600", path).start();
                if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) {
                    throw new IOException("Could not create a pipe");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
    }

    String getPath() {
        return path;
    }

    /**
     * Waits for MPlayer to open it. The stream ends when MPlayer closes it.
     */
    InputStream open() throws IOException {
        try {
            return waitAndOpen();
        } finally {
            synchronized (this) {
                opened = true;
            }
        }
    }

    private InputStream waitAndOpen() throws IOException {
        if (handle == null) {
            return new FileInputStream(path);
        }
        if (!Kernel32.INSTANCE.ConnectNamedPipe(handle, null)
                && Kernel32.INSTANCE.GetLastError() != WinError.ERROR_PIPE_CONNECTED) {
            throw new IOException("Pipe not opened: error " + Kernel32.INSTANCE.GetLastError());
        }
        return new WindowsStream();
    }

    /**
     * Makes {@link #open()} return, if it is still waiting: MPlayer will not open
     * it.
     */
    synchronized void giveUp() {
        if (!opened) {
            try {
                new FileOutputStream(path).close();
            } catch (IOException e) {
                // Opened by MPlayer
            }
        }
    }

    /**
     * Deletes it. Not to be called while it is read.
     */
    void delete() {
        if (handle != null) {
            Kernel32.INSTANCE.CloseHandle(handle);
        } else {
            new File(path).delete();
        }
    }

    private final class WindowsStream extends InputStream {

        private final byte[] buffer = new byte[BUFFER];
        private final IntByReference count = new IntByReference();

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (!Kernel32.INSTANCE.ReadFile(handle, buffer, Math.min(length, buffer.length), count, null)) {
                int error = Kernel32.INSTANCE.GetLastError();
                if (error == WinError.ERROR_BROKEN_PIPE) {
                    return -1;
                }
                throw new IOException("Pipe not read: error " + error);
            }
            System.arraycopy(buffer, 0, target, offset, count.getValue());
            return count.getValue();
        }
    }
}
