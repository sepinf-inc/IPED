package iped.viewers.mplayer;

import static iped.viewers.mplayer.VideoHeaderReaderTest.element;
import static iped.viewers.mplayer.VideoHeaderReaderTest.join;
import static iped.viewers.mplayer.VideoHeaderReaderTest.number;
import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

public class MatroskaDurationTest {

    private static final double NONE = Double.NaN;

    /**
     * A block of a track, with a time from that of its cluster.
     */
    private static byte[] block(int track, int time, int size) {
        byte[] data = new byte[size];
        Arrays.fill(data, (byte) 0x55);
        // Its number has one or two bytes
        byte[] number = track < 127 ? number(0x80 | track, 1) : number(0x4000 | track, 2);
        return element(0xA3, 4, number, number(time, 2), number(0x80, 1), data);
    }

    private static byte[] group(int track, int time) {
        return element(0xA0, 2, element(0xA1, 2, number(0x80 | track, 1), number(time, 2), number(0, 1), new byte[50]),
                element(0x9B, 1, number(33, 1)));
    }

    /**
     * @param sizeBytes
     *            0 if its size is not told, as when it is recorded.
     */
    private static byte[] cluster(int sizeBytes, long time, byte[]... blocks) {
        return element(0x1F43B675, sizeBytes, element(0xE7, 1, number(time, 4)), join(blocks));
    }

    private static byte[] file(byte[] information, byte[]... clusters) {
        return join(element(0x1A45DFA3, 1, new byte[10]),
                element(0x18538067, 0, element(0xEC, 1, new byte[20]), element(0x1549A966, 1, information),
                        element(0x1654AE6B, 2, new byte[300]), join(clusters)));
    }

    private static byte[] scale(long nanoseconds) {
        return element(0x2AD7B1, 1, number(nanoseconds, 4));
    }

    /**
     * A file of 8.08 s and 3 MB that does not tell it.
     */
    static byte[] recording() {
        return file(scale(1_000_000), cluster(0, 0, block(1, 0, 3_000_000), block(1, 40, 3000)),
                cluster(0, 8000, block(1, 0, 3000), block(1, 40, 3000)));
    }

    private static double read(byte[] file) {
        return MatroskaDuration.read(new BytesStream(file));
    }

    @Test
    public void testDuration() {
        byte[] first = cluster(0, 0, block(1, 0, 3000), block(2, 3, 100), block(1, 40, 3000));
        byte[] last = cluster(0, 5000, block(1, 0, 3000), block(1, 80, 100), block(200, 60, 100), block(1, 40, 100));
        // Up to the end of the last frame, which lasts as the one before it
        assertEquals(5.1, read(file(scale(1_000_000), first, last)), 1e-9);
        // The scale is the usual one if it is not told
        assertEquals(5.1, read(file(new byte[0], first, last)), 1e-9);
        assertEquals(0.51, read(file(scale(100_000), first, last)), 1e-9);
        // From the first frame, which may not begin at 0
        assertEquals(4.8, read(file(scale(1_000_000), cluster(4, 300, block(1, 0, 10)), last)), 1e-9);
        // With other elements after them, and blocks before the time of the cluster
        assertEquals(5.03, read(file(scale(1_000_000), first, cluster(3, 5000, group(1, -10), group(1, 10)),
                element(0x1C53BB6B, 2, new byte[500]), element(0x1254C367, 2, new byte[900]))), 1e-9);
        // Just one
        assertEquals(0.077, read(file(scale(1_000_000), first)), 1e-9);
    }

    /**
     * It is told if the file is finished: MPlayer tells it then.
     */
    @Test
    public void testDurationTold() {
        byte[] first = cluster(0, 0, block(1, 0, 3000), block(1, 40, 3000));
        byte[] told = element(0x4489, 1, number(Double.doubleToLongBits(5000), 8));
        assertEquals(NONE, read(file(join(scale(1_000_000), told), first)), 0);
        // Not told yet
        assertEquals(0.08, read(file(join(scale(1_000_000), element(0x4489, 1, new byte[8])), first)), 1e-9);
    }

    /**
     * The last cluster may be far from the end, and it is found wherever it is.
     */
    @Test
    public void testLargeCluster() {
        byte[] first = cluster(0, 0, block(1, 0, 3000), block(1, 40, 3000));
        for (int size : new int[] { (1 << 20) - 40, 2_500_000 }) {
            for (int more = 0; more < 12; more++) {
                byte[] last = cluster(0, 9000, block(1, 0, size + more), block(1, 20, 5));
                assertEquals(9.04, read(file(scale(1_000_000), first, last)), 1e-9);
            }
        }
    }

    @Test
    public void testOthers() {
        assertEquals(NONE, read(new byte[0]), 0);
        assertEquals(NONE, read(new byte[5000]), 0);
        assertEquals(NONE, read("RIFF    AVI LIST".getBytes()), 0);
        // Just the beginning is read of files that are not Matroska
        byte[] elements = new byte[5000];
        for (int i = 0; i < elements.length; i += 2) {
            elements[i] = (byte) 0xEC;
            elements[i + 1] = (byte) 0x80;
        }
        int[] reads = new int[1];
        assertEquals(NONE, MatroskaDuration.read(new BytesStream(elements) {
            @Override
            public void seek(long position) {
                reads[0]++;
                super.seek(position);
            }
        }), 0);
        assertEquals(1, reads[0]);
        // No cluster, and one without blocks
        assertEquals(NONE, read(file(scale(1_000_000))), 0);
        assertEquals(NONE, read(file(scale(1_000_000), cluster(0, 5))), 0);
        // It can't be read
        byte[] file = file(scale(1_000_000), cluster(0, 0, block(1, 0, 3000), block(1, 40, 3000)));
        assertEquals(NONE, MatroskaDuration.read(new BytesStream(file, 200)), 0);
    }

    @Test
    public void testDamaged() {
        byte[] file = file(scale(1_000_000), cluster(3, 0, block(1, 0, 300), group(2, 3), block(1, 40, 300)),
                cluster(3, 5000, block(1, 0, 300), group(1, 80)));
        Random random = new Random(1);
        int right = 0;
        for (int i = 0; i < 5000; i++) {
            byte[] damaged = Arrays.copyOf(file, i % 3 == 0 ? random.nextInt(file.length) : file.length);
            for (int n = random.nextInt(5); n > 0 && damaged.length > 0; n--) {
                damaged[random.nextInt(damaged.length)] = (byte) random.nextInt(256);
            }
            right += Math.abs(read(damaged) - 5.16) < 1e-9 ? 1 : 0;
        }
        assertEquals(3000, right, 1000);
    }
}
