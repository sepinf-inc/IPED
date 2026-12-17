package iped.engine.task;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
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

public class ZeroFilledTaskTest {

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
        // the type is still detected from the name later
        assertNull(item.getMediaType());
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

        // an unexpected error doesn't stop the processing
        TestItem broken = new TestItem(new byte[100]);
        broken.failUnexpectedly = true;
        assertFalse(ZeroFilledTask.isZeroFilled(process(broken)));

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

    private static void resetConfigurationManager() throws Exception {
        Field singletonField = ConfigurationManager.class.getDeclaredField("singleton");
        singletonField.setAccessible(true);
        singletonField.set(null, null);
    }

    private static ZeroFilledTask initTask(boolean parsing, boolean parseUnknownFiles) throws Exception {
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
        EnableTaskProperty enable = new EnableTaskProperty(ZeroFilledTask.ENABLE_PARAM);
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

        ZeroFilledTask task = new ZeroFilledTask();
        task.init(cm);
        return task;
    }

    @Test
    public void testBigItemsNotReadIfNothingReadsThem() throws Exception {
        try {
            int max = (int) ZeroFilledTask.MAX_LEN_NOT_READ_ANYWAY;

            // like triage: unknown files are not parsed and carving is off
            ZeroFilledTask triage = initTask(true, false);
            assertTrue(triage.isEnabled());
            TestItem small = new TestItem(new byte[max]);
            triage.process(small);
            assertTrue(ZeroFilledTask.isZeroFilled(small));
            TestItem big = new TestItem(new byte[max + 1]);
            triage.process(big);
            assertFalse(ZeroFilledTask.isZeroFilled(big));
            assertEquals(0, big.opened);

            // flagged anyway if HashTask read it
            big.setTempAttribute(ZeroFilledTask.ZERO_SCAN_RESULT, true);
            triage.process(big);
            assertTrue(ZeroFilledTask.isZeroFilled(big));

            // fragments and other items typed before: nothing would read them
            TestItem typed = new TestItem(new byte[1024]);
            typed.setMediaType(MediaTypes.UNALLOCATED);
            triage.process(typed);
            assertFalse(ZeroFilledTask.isZeroFilled(typed));
            assertEquals(0, typed.opened);

            // strings of unknown files extracted: the whole content is read anyway
            TestItem big2 = new TestItem(new byte[max + 1]);
            initTask(true, true).process(big2);
            assertTrue(ZeroFilledTask.isZeroFilled(big2));
        } finally {
            resetConfigurationManager();
        }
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
