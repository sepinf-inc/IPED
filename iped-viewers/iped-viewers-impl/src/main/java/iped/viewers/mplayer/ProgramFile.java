package iped.viewers.mplayer;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The file with the program of {@link VideoShader} that an MPlayer process
 * reads. It is in a private folder, where MPlayer is started: it is given just
 * its name, as MPlayer can't open files in folders whose names have characters
 * out of the code page of Windows. Nothing of the videos is written.
 */
final class ProgramFile {

    /**
     * Size of the files: always the same, and written at once, so that MPlayer never
     * reads half of a program if it reads it while it is written.
     */
    static final int SIZE = 24 << 10;

    private static final AtomicInteger COUNT = new AtomicInteger();

    // Created when first needed, null before it
    private static File folder;

    private final File file;

    ProgramFile() throws IOException {
        file = new File(createFolder(), COUNT.incrementAndGet() + ".fp");
    }

    static synchronized File createFolder() throws IOException {
        if (folder == null || !folder.isDirectory()) {
            File created = Files.createTempDirectory("iped-video").toFile();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteFolder(created), "MPlayer-programs"));
            folder = created;
        }
        return folder;
    }

    private static void deleteFolder(File created) {
        // The folder is used by the processes until they end, which happens now too
        for (int i = 0; i < 20 && created.isDirectory(); i++) {
            File[] files = created.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
            if (!created.delete()) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    /**
     * @return the folder of the files, or null if there is none.
     */
    static synchronized File getFolder() {
        return folder != null && folder.isDirectory() ? folder : null;
    }

    /**
     * @return its name in the folder.
     */
    String getName() {
        return file.getName();
    }

    void write(String program) throws IOException {
        byte[] text = program.getBytes(StandardCharsets.US_ASCII);
        int end = program.lastIndexOf("END");
        if (text.length > SIZE || end < 0) {
            throw new IOException("Unexpected program of " + text.length + " bytes");
        }
        // Lines without anything before its end
        byte[] data = new byte[SIZE];
        Arrays.fill(data, (byte) '\n');
        System.arraycopy(text, 0, data, 0, end);
        System.arraycopy(text, end, data, SIZE - (text.length - end), text.length - end);
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            out.write(data);
        }
    }

    void delete() {
        // If MPlayer is still reading it, it is deleted when the application ends
        file.delete();
    }
}
