package iped.engine.task;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;

import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.junit.Test;

import iped.engine.data.Item;
import iped.io.SeekableInputStream;
import iped.properties.ExtraProperties;
import iped.properties.MediaTypes;
import iped.utils.SeekableFileInputStream;

public class ZeroFilledTaskTest {

    private static final int MB = 1 << 20;

    private static class TestItem extends Item {
        private final byte[] content;
        private boolean failRead;
        private int opened;

        TestItem(byte[] content) {
            this.content = content;
            setLength((long) content.length);
        }

        @Override
        public SeekableInputStream getSeekableInputStream() throws IOException {
            opened++;
            if (failRead) {
                throw new IOException("Simulated test I/O failure");
            }
            return new SeekableFileInputStream(new SeekableInMemoryByteChannel(content));
        }
    }

    private static TestItem process(TestItem item) throws Exception {
        new ZeroFilledTask().process(item);
        return item;
    }

    @Test
    public void testIsAllZeros() {
        byte[] b = new byte[MB + 3];
        assertTrue(ZeroFilledTask.isAllZeros(b, 0, 0));
        assertTrue(ZeroFilledTask.isAllZeros(b, 0, b.length));
        for (int pos : new int[] { 0, 1, 65535, 65536, 65537, MB, MB + 2 }) {
            b[pos] = (byte) 0x80;
            assertFalse("non-zero at " + pos, ZeroFilledTask.isAllZeros(b, 0, b.length));
            assertTrue(ZeroFilledTask.isAllZeros(b, pos + 1, b.length - pos - 1));
            assertTrue(ZeroFilledTask.isAllZeros(b, 0, pos));
            b[pos] = 0;
        }
    }

    @Test
    public void testZeroFilledItemFlagged() throws Exception {
        TestItem item = process(new TestItem(new byte[3 * MB + 7]));
        assertTrue(ZeroFilledTask.isZeroFilled(item));
        assertEquals(Boolean.TRUE, item.getExtraAttribute(ExtraProperties.ZERO_FILLED));
        assertEquals(MediaTypes.ZERO_FILLED, item.getMediaType());
    }

    @Test
    public void testOneByteNotZero() throws Exception {
        for (int pos : new int[] { 0, MB, 3 * MB + 6 }) {
            byte[] b = new byte[3 * MB + 7];
            b[pos] = 1;
            TestItem item = process(new TestItem(b));
            assertFalse("non-zero at " + pos, ZeroFilledTask.isZeroFilled(item));
            assertNull(item.getExtraAttribute(ExtraProperties.ZERO_FILLED));
            assertNull(item.getMediaType());
        }
    }

    @Test
    public void testBigItemsProbedThenRead() throws Exception {
        byte[] b = new byte[70 * MB];
        assertTrue(ZeroFilledTask.isZeroFilled(process(new TestItem(b))));

        // between two probes: found by the sequential read
        b[37 * MB + 123] = 5;
        assertFalse(ZeroFilledTask.isZeroFilled(process(new TestItem(b))));
        b[37 * MB + 123] = 0;

        // last byte: found by the last probe
        b[b.length - 1] = 5;
        assertFalse(ZeroFilledTask.isZeroFilled(process(new TestItem(b))));
    }

    @Test
    public void testPresetTypeKept() throws Exception {
        TestItem item = new TestItem(new byte[4096]);
        item.setMediaType(MediaTypes.UNALLOCATED);
        process(item);
        assertTrue(ZeroFilledTask.isZeroFilled(item));
        assertEquals(MediaTypes.UNALLOCATED, item.getMediaType());
    }

    @Test
    public void testNotScanned() throws Exception {
        TestItem empty = process(new TestItem(new byte[0]));
        assertFalse(ZeroFilledTask.isZeroFilled(empty));
        assertEquals(0, empty.opened);

        TestItem dir = new TestItem(new byte[100]);
        dir.setIsDir(true);
        assertFalse(ZeroFilledTask.isZeroFilled(process(dir)));
        assertEquals(0, dir.opened);

        TestItem unknownLength = new TestItem(new byte[100]);
        unknownLength.setLength(null);
        assertFalse(ZeroFilledTask.isZeroFilled(process(unknownLength)));
        assertEquals(0, unknownLength.opened);
    }

    @Test
    public void testContentShorterOrLongerThanSize() throws Exception {
        TestItem shorter = new TestItem(new byte[2048]);
        shorter.setLength(4096L);
        assertFalse(ZeroFilledTask.isZeroFilled(process(shorter)));

        TestItem longer = new TestItem(new byte[4096]);
        longer.setLength(2048L);
        assertFalse(ZeroFilledTask.isZeroFilled(process(longer)));
    }

    @Test
    public void testReadError() throws Exception {
        TestItem item = new TestItem(new byte[100]);
        item.failRead = true;
        assertFalse(ZeroFilledTask.isZeroFilled(process(item)));

        // already failed while hashing: not read again
        TestItem hashFailed = new TestItem(new byte[100]);
        hashFailed.setExtraAttribute("ioError", "true");
        assertFalse(ZeroFilledTask.isZeroFilled(process(hashFailed)));
        assertEquals(0, hashFailed.opened);
    }

    @Test
    public void testResultFromHashTaskNotReadAgain() throws Exception {
        TestItem zero = new TestItem(new byte[100]);
        zero.setTempAttribute(ZeroFilledTask.ZERO_SCAN_RESULT, true);
        assertTrue(ZeroFilledTask.isZeroFilled(process(zero)));
        assertEquals(0, zero.opened);

        TestItem notZero = new TestItem(new byte[100]);
        notZero.setTempAttribute(ZeroFilledTask.ZERO_SCAN_RESULT, false);
        assertFalse(ZeroFilledTask.isZeroFilled(process(notZero)));
        assertEquals(0, notZero.opened);
    }

    @Test
    public void testFlagReadBackAsString() {
        TestItem item = new TestItem(new byte[1]);
        item.setExtraAttribute(ExtraProperties.ZERO_FILLED, "true");
        assertTrue(ZeroFilledTask.isZeroFilled(item));
        item.setExtraAttribute(ExtraProperties.ZERO_FILLED, "false");
        assertFalse(ZeroFilledTask.isZeroFilled(item));
    }
}
