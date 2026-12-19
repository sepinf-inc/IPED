package iped.engine.task;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.junit.Test;

import iped.configuration.Configurable;
import iped.configuration.IConfigurationDirectory;
import iped.engine.config.AbstractTaskConfig;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.EnableTaskProperty;
import iped.engine.config.ParsingTaskConfig;
import iped.engine.data.Item;
import iped.io.SeekableInputStream;
import iped.properties.ExtraProperties;
import iped.properties.MediaTypes;
import iped.utils.SeekableFileInputStream;
import iped.utils.UTF8Properties;

public class FillByteTaskTest {

    private static final int MB = 1 << 20;

    private static class TestItem extends Item {
        private final byte[] content;
        private boolean failRead, failUnexpectedly;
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
            if (failUnexpectedly) {
                throw new RuntimeException("Simulated unexpected failure, e.g. of a storage");
            }
            return new SeekableFileInputStream(new SeekableInMemoryByteChannel(content));
        }
    }

    private static TestItem process(TestItem item) throws Exception {
        new FillByteTask().process(item);
        return item;
    }

    private static void assertFillByte(String message, String expected, TestItem item) {
        assertEquals(message, expected, item.getExtraAttribute(ExtraProperties.FILL_BYTE));
        assertEquals(message, expected != null, FillByteTask.isFilled(item));
        // the type is still detected from the name later
        assertNull(item.getMediaType());
    }

    private static byte[] filled(int len, int value) {
        byte[] b = new byte[len];
        Arrays.fill(b, (byte) value);
        return b;
    }

    private static int fill(byte[] b, int off, int len) {
        FillByteTask.FillChecker checker = new FillByteTask.FillChecker();
        boolean result = checker.update(b, off, len);
        assertEquals(result, len == 0 || checker.getFill() != FillByteTask.NOT_FILLED);
        return checker.getFill();
    }

    @Test
    public void testFillChecker() {
        for (int value : new int[] { 0, 0xFF }) {
            byte[] b = filled(MB + 3, value);
            assertEquals(FillByteTask.NOT_FILLED, fill(b, 0, 0));
            assertEquals(value, fill(b, 0, b.length));
            assertEquals(value, fill(b, 5, 1));
            for (int pos : new int[] { 0, 1, 65535, 65536, 65537, MB, MB + 2 }) {
                // one bit of difference, and the other fill byte
                for (int other : new int[] { value ^ 0x80, value ^ 1, 0xFF - value }) {
                    b[pos] = (byte) other;
                    assertEquals("other byte at " + pos, FillByteTask.NOT_FILLED, fill(b, 0, b.length));
                    if (pos < b.length - 1) {
                        assertEquals(value, fill(b, pos + 1, b.length - pos - 1));
                    }
                    if (pos > 0) {
                        assertEquals(value, fill(b, 0, pos));
                    }
                }
                b[pos] = (byte) value;
            }
        }
        // only 0x00 and 0xFF
        for (int value = 1; value < 0xFF; value++) {
            assertEquals(FillByteTask.NOT_FILLED, fill(filled(100, value), 0, 100));
        }
    }

    @Test
    public void testFillCheckerSequence() {
        FillByteTask.FillChecker checker = new FillByteTask.FillChecker();
        byte[] zeros = filled(1000, 0), ffs = filled(1000, 0xFF);
        for (byte[] b : new byte[][] { zeros, ffs }) {
            checker.reset();
            assertEquals(FillByteTask.NOT_FILLED, checker.getFill());
            // an empty read does not decide anything
            assertTrue(checker.update(b, 0, 0));
            assertTrue(checker.update(b, 0, 1));
            assertTrue(checker.update(b, 0, b.length));
            assertEquals(b[0] & 0xFF, checker.getFill());
            // the other pattern in a later buffer, then the first one again
            assertFalse(checker.update(b == zeros ? ffs : zeros, 0, 1000));
            assertFalse(checker.update(b, 0, 1000));
            assertEquals(FillByteTask.NOT_FILLED, checker.getFill());
        }
    }

    @Test
    public void testFilledItemFlagged() throws Exception {
        for (int size : new int[] { 1, 100, 64 * 1024, 64 * 1024 + 1, 3 * MB + 7, 70 * MB }) {
            assertFillByte("size " + size, "00", process(new TestItem(filled(size, 0))));
            assertFillByte("size " + size, "FF", process(new TestItem(filled(size, 0xFF))));
        }
    }

    @Test
    public void testZeroAndFfMixedNotFlagged() throws Exception {
        // 70 MB is probed first. Changes at the borders of the first read, of the next
        // one, between probes and in the last byte
        for (int size : new int[] { 2, 64 * 1024 + 1, 3 * MB + 7, 70 * MB }) {
            for (int value : new int[] { 0, 0xFF }) {
                for (int from : new int[] { 1, 64 * 1024, 64 * 1024 + MB, 37 * MB + 123, size - 1 }) {
                    if (from >= size) {
                        continue;
                    }
                    byte[] b = filled(size, value);
                    Arrays.fill(b, from, size, (byte) (0xFF - value));
                    assertFillByte("size " + size + " from " + from, null, process(new TestItem(b)));
                }
            }
        }
    }

    @Test
    public void testOneByteDifferent() throws Exception {
        for (int value : new int[] { 0, 0xFF }) {
            for (int pos : new int[] { 0, MB, 3 * MB + 6 }) {
                byte[] b = filled(3 * MB + 7, value);
                b[pos] = 1;
                assertFillByte("other byte at " + pos, null, process(new TestItem(b)));
            }
        }
    }

    @Test
    public void testBigItemsProbedThenRead() throws Exception {
        for (int value : new int[] { 0, 0xFF }) {
            byte[] b = filled(70 * MB, value);
            assertFillByte("all equal", value == 0 ? "00" : "FF", process(new TestItem(b)));

            // between two probes: found by the sequential read
            b[37 * MB + 123] = 5;
            assertFillByte("between probes", null, process(new TestItem(b)));
            b[37 * MB + 123] = (byte) value;

            // last byte: found by the last probe
            b[b.length - 1] = 5;
            assertFillByte("last byte", null, process(new TestItem(b)));
        }
    }

    @Test
    public void testPresetTypeKept() throws Exception {
        TestItem item = new TestItem(new byte[4096]);
        item.setMediaType(MediaTypes.UNALLOCATED);
        process(item);
        assertTrue(FillByteTask.isFilled(item));
        assertEquals(MediaTypes.UNALLOCATED, item.getMediaType());
    }

    @Test
    public void testNotScanned() throws Exception {
        TestItem empty = process(new TestItem(new byte[0]));
        assertFalse(FillByteTask.isFilled(empty));
        assertEquals(0, empty.opened);

        TestItem dir = new TestItem(new byte[100]);
        dir.setIsDir(true);
        assertFalse(FillByteTask.isFilled(process(dir)));
        assertEquals(0, dir.opened);

        TestItem unknownLength = new TestItem(new byte[100]);
        unknownLength.setLength(null);
        assertFalse(FillByteTask.isFilled(process(unknownLength)));
        assertEquals(0, unknownLength.opened);
    }

    @Test
    public void testContentShorterOrLongerThanSize() throws Exception {
        TestItem shorter = new TestItem(new byte[2048]);
        shorter.setLength(4096L);
        assertFalse(FillByteTask.isFilled(process(shorter)));

        TestItem longer = new TestItem(new byte[4096]);
        longer.setLength(2048L);
        assertFalse(FillByteTask.isFilled(process(longer)));
    }

    @Test
    public void testReadError() throws Exception {
        TestItem item = new TestItem(new byte[100]);
        item.failRead = true;
        assertFalse(FillByteTask.isFilled(process(item)));

        // an unexpected error doesn't stop the processing
        TestItem broken = new TestItem(new byte[100]);
        broken.failUnexpectedly = true;
        assertFalse(FillByteTask.isFilled(process(broken)));

        // already failed while hashing: not read again
        TestItem hashFailed = new TestItem(new byte[100]);
        hashFailed.setExtraAttribute("ioError", "true");
        assertFalse(FillByteTask.isFilled(process(hashFailed)));
        assertEquals(0, hashFailed.opened);
    }

    @Test
    public void testResultFromHashTaskNotReadAgain() throws Exception {
        TestItem zero = new TestItem(new byte[100]);
        zero.setTempAttribute(FillByteTask.FILL_SCAN_RESULT, 0);
        assertFillByte("00", "00", process(zero));
        assertEquals(0, zero.opened);

        TestItem ff = new TestItem(new byte[100]);
        ff.setTempAttribute(FillByteTask.FILL_SCAN_RESULT, 0xFF);
        assertFillByte("FF", "FF", process(ff));
        assertEquals(0, ff.opened);

        TestItem notZero = new TestItem(new byte[100]);
        notZero.setTempAttribute(FillByteTask.FILL_SCAN_RESULT, FillByteTask.NOT_FILLED);
        assertFillByte("not filled", null, process(notZero));
        assertEquals(0, notZero.opened);
    }

    private static void resetConfigurationManager() throws Exception {
        Field singletonField = ConfigurationManager.class.getDeclaredField("singleton");
        singletonField.setAccessible(true);
        singletonField.set(null, null);
    }

    private static FillByteTask initTask(boolean parsing, boolean parseUnknownFiles) throws Exception {
        resetConfigurationManager();
        IConfigurationDirectory dummyDir = new IConfigurationDirectory() {
            @Override
            public void addPath(Path path) {
            }

            @Override
            public List<Path> getResourceLookupFolders() {
                return Collections.emptyList();
            }

            @Override
            public List<Path> lookUpResource(Predicate<Path> predicate) {
                return Collections.emptyList();
            }

            @Override
            public List<Path> lookUpResource(Configurable<?> configurable) {
                return Collections.emptyList();
            }
        };
        ConfigurationManager cm = ConfigurationManager.createInstance(dummyDir);
        EnableTaskProperty enable = new EnableTaskProperty(FillByteTask.ENABLE_PARAM);
        enable.setEnabled(true);
        cm.addObject(enable);

        ParsingTaskConfig parsingConfig = new ParsingTaskConfig();
        UTF8Properties props = new UTF8Properties();
        props.setProperty("parseUnknownFiles", String.valueOf(parseUnknownFiles));
        // "auto" would need OCRConfig
        props.setProperty(ParsingTaskConfig.NUM_EXTERNAL_PARSERS, "2");
        parsingConfig.processProperties(props);
        Field enabledPropField = AbstractTaskConfig.class.getDeclaredField("enabledProp");
        enabledPropField.setAccessible(true);
        EnableTaskProperty parsingEnabled = new EnableTaskProperty(parsingConfig.getTaskEnableProperty());
        parsingEnabled.setEnabled(parsing);
        enabledPropField.set(parsingConfig, parsingEnabled);
        cm.addObject(parsingConfig);

        FillByteTask task = new FillByteTask();
        task.init(cm);
        return task;
    }

    @Test
    public void testBigItemsNotReadIfNothingReadsThem() throws Exception {
        try {
            int max = (int) FillByteTask.MAX_LEN_NOT_READ_ANYWAY;

            // like triage: unknown files are not parsed and carving is off
            FillByteTask triage = initTask(true, false);
            assertTrue(triage.isEnabled());
            TestItem small = new TestItem(new byte[max]);
            triage.process(small);
            assertTrue(FillByteTask.isFilled(small));
            TestItem big = new TestItem(new byte[max + 1]);
            triage.process(big);
            assertFalse(FillByteTask.isFilled(big));
            assertEquals(0, big.opened);

            // flagged anyway if HashTask read it
            big.setTempAttribute(FillByteTask.FILL_SCAN_RESULT, 0);
            triage.process(big);
            assertTrue(FillByteTask.isFilled(big));

            // fragments and other items typed before: nothing would read them
            TestItem typed = new TestItem(new byte[1024]);
            typed.setMediaType(MediaTypes.UNALLOCATED);
            triage.process(typed);
            assertFalse(FillByteTask.isFilled(typed));
            assertEquals(0, typed.opened);

            // strings of unknown files extracted: the whole content is read anyway
            TestItem big2 = new TestItem(new byte[max + 1]);
            initTask(true, true).process(big2);
            assertTrue(FillByteTask.isFilled(big2));
        } finally {
            resetConfigurationManager();
        }
    }

    @Test
    public void testItemFlaggedBeforeNotReadAgain() throws Exception {
        // e.g. an item of a case, when a report is generated from it
        for (String value : new String[] { "00", "FF" }) {
            TestItem item = new TestItem(new byte[] { 1 });
            assertFalse(FillByteTask.isFilled(item));
            item.setExtraAttribute(ExtraProperties.FILL_BYTE, value);
            assertFillByte(value, value, process(item));
            assertEquals(0, item.opened);
        }
    }
}
