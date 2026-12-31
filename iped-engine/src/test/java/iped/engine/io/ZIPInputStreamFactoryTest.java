package iped.engine.io;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.io.SeekableInputStream;
import iped.utils.IOUtil;
import iped.utils.ReopenedSeekableInputStream;

/**
 * Tests the streams that read big entries directly from the ZIP file.
 */
public class ZIPInputStreamFactoryTest {

    private static final int SIZE = 1 << 20;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final byte[] first = new byte[SIZE];
    private final byte[] second = new byte[SIZE];

    @Before
    public void createContent() {
        Random random = new Random(1);
        random.nextBytes(first);
        // Compressible
        for (int i = 0; i < SIZE; i++) {
            second[i] = (byte) (i / 1000 + random.nextInt(4));
        }
    }

    private File createZip(int method, long splitSize) throws IOException {
        File file = new File(folder.getRoot(), "test" + method + splitSize + ".ufdr");
        File written = splitSize > 0 ? new File(folder.getRoot(), "test" + method + splitSize + ".zip") : file;
        try (ZipArchiveOutputStream out = splitSize > 0 ? new ZipArchiveOutputStream(written, splitSize)
                : new ZipArchiveOutputStream(written)) {
            out.setMethod(method);
            for (byte[] content : new byte[][] { first, second }) {
                ZipArchiveEntry entry = new ZipArchiveEntry(content == first ? "first" : "second");
                entry.setMethod(method);
                entry.setSize(SIZE);
                if (method == ZipArchiveEntry.STORED) {
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    crc.update(content);
                    entry.setCrc(crc.getValue());
                }
                out.putArchiveEntry(entry);
                out.write(content);
                out.closeArchiveEntry();
            }
        }
        if (written != file) {
            assertEquals(true, written.renameTo(file));
        }
        return file;
    }

    private void checkEntries(File zip) throws Exception {
        try (ZIPInputStreamFactory factory = new ZIPInputStreamFactory(zip.toPath());
                SeekableInputStream in1 = factory.openEntry("first");
                SeekableInputStream in2 = factory.openEntry("second")) {
            assertEquals(SIZE, in1.size());
            Random random = new Random(2);
            // The end first, as the index of many videos, and then anywhere, both
            // mixed, as they share the file
            int[] positions = { SIZE - 100, 0, 500, SIZE / 2, SIZE / 3, SIZE - 1, 1, SIZE / 2 + 7 };
            for (int i = 0; i < 40; i++) {
                int position = i < positions.length ? positions[i] : random.nextInt(SIZE);
                checkRead(in1, first, position);
                checkRead(in2, second, position);
            }
            in1.seek(SIZE);
            assertEquals(-1, in1.read());
            in1.seek(0);
            assertArrayEquals(first, in1.readAllBytes());
        }
    }

    private static void checkRead(SeekableInputStream in, byte[] content, int position) throws IOException {
        in.seek(position);
        assertEquals(position, in.position());
        int length = Math.min(5000, content.length - position);
        assertArrayEquals(Arrays.copyOfRange(content, position, position + length), in.readNBytes(length));
        assertEquals(position + length, in.position());
    }

    @Test
    public void testStoredEntries() throws Exception {
        checkEntries(createZip(ZipArchiveEntry.STORED, 0));
    }

    @Test
    public void testCompressedEntries() throws Exception {
        checkEntries(createZip(ZipArchiveEntry.DEFLATED, 0));
    }

    @Test
    public void testSplitFile() throws Exception {
        checkEntries(createZip(ZipArchiveEntry.STORED, ZipConstants.MIN_SPLIT));
    }

    @Test
    public void testSmallEntriesAreRead() throws Exception {
        File zip = createZip(ZipArchiveEntry.DEFLATED, 0);
        try (ZIPInputStreamFactory factory = new ZIPInputStreamFactory(zip.toPath());
                SeekableInputStream in = factory.getDirectInputStream("second");
                SeekableInputStream none = factory.getDirectInputStream("none")) {
            assertArrayEquals(second, in.readAllBytes());
            assertEquals(-1, none.read());
        }
        try (ZipFile file = ZipFile.builder().setFile(zip).get()) {
            assertEquals(ZipArchiveEntry.DEFLATED, file.getEntry("second").getMethod());
        }
    }

    /**
     * Big entries are not copied to temporary files if they are read directly. Else
     * they are, and who reads them must be able to tell it, to delete the file.
     */
    @Test
    public void testBigEntryOfUfdr() throws Exception {
        File zip = new File(folder.getRoot(), "big.ufdr");
        int blocks = 130;
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(zip)) {
            out.putArchiveEntry(new ZipArchiveEntry("files/big.mp4"));
            byte[] block = new byte[SIZE];
            for (int i = 0; i < blocks; i++) {
                block[0] = (byte) i;
                out.write(block);
            }
            out.closeArchiveEntry();
        }
        try (UFDRInputStreamFactory factory = new UFDRInputStreamFactory(zip.toPath());
                SeekableInputStream in = factory
                        .getDirectInputStream(UFDRInputStreamFactory.UFDR_PATH_PREFIX + "files/big.mp4")) {
            assertEquals(ReopenedSeekableInputStream.class, in.getClass());
            assertEquals(blocks * (long) SIZE, in.size());
            for (int i : new int[] { blocks - 1, 1, 100 }) {
                in.seek(i * (long) SIZE);
                assertEquals(i, in.read());
                assertEquals(0, in.read());
            }
            try (SeekableInputStream copy = factory
                    .getSeekableInputStream(UFDRInputStreamFactory.UFDR_PATH_PREFIX + "files/big.mp4")) {
                assertNotNull(IOUtil.getTemporaryFile(copy));
            }
        }
    }

    private static final class ZipConstants {
        // The smallest one allowed for the parts of a ZIP file
        static final long MIN_SPLIT = 1 << 16;
    }
}
