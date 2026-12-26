package iped.engine.task;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Random;

import org.apache.tika.mime.MediaType;
import org.junit.Test;

import iped.engine.data.Item;
import iped.utils.RandomFilterInputStream;

public class EntropyTaskTest {

    private static final int MIN_SIZE = RandomFilterInputStream.MIN_SIZE_TO_COMPRESS;

    private static class TestItem extends Item {
        private final byte[] content;
        private int opened;

        TestItem(byte[] content, Long length) {
            this.content = content;
            setLength(length);
            setMediaType(MediaType.OCTET_STREAM);
        }

        @Override
        public BufferedInputStream getBufferedInputStream() throws IOException {
            opened++;
            return new BufferedInputStream(new ByteArrayInputStream(content));
        }
    }

    private static TestItem process(byte[] content, Long length) throws Exception {
        TestItem item = new TestItem(content, length);
        new EntropyTask() {
            @Override
            public boolean isEnabled() {
                return true;
            }
        }.process(item);
        return item;
    }

    private static TestItem process(byte[] content) throws Exception {
        return process(content, (long) content.length);
    }

    @Test
    public void testSmallItemsAreNotRead() throws Exception {
        for (int size : new int[] { 0, 1, MIN_SIZE - 1 }) {
            TestItem item = process(new byte[size]);
            assertEquals("size " + size, 0, item.opened);
            assertNull(item.getExtraAttribute(EntropyTask.COMPRESS_RATIO));
        }
    }

    @Test
    public void testSmallItemsHaveNoRatioWhenRead() throws Exception {
        // the assumption used to skip them: without the length, the item is read
        TestItem item = process(new byte[MIN_SIZE - 1], null);
        assertEquals(1, item.opened);
        assertNull(item.getExtraAttribute(EntropyTask.COMPRESS_RATIO));
    }

    @Test
    public void testRatioFromTheMinimumSize() throws Exception {
        for (int size : new int[] { MIN_SIZE, 1 << 16, 1 << 20 }) {
            byte[] random = new byte[size];
            new Random(size).nextBytes(random);
            double ratio = (Double) process(random).getExtraAttribute(EntropyTask.COMPRESS_RATIO);
            assertTrue("size " + size + " ratio " + ratio, ratio > 1);
            ratio = (Double) process(new byte[size]).getExtraAttribute(EntropyTask.COMPRESS_RATIO);
            assertTrue("size " + size + " ratio " + ratio, ratio < 0.1);
        }
    }
}
