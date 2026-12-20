package iped.engine.task;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.configuration.Configurable;
import iped.data.IItem;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.EnableTaskProperty;
import iped.engine.config.ParsingTaskConfig;
import iped.engine.task.carver.CarverTaskConfig;
import iped.io.SeekableInputStream;
import iped.properties.ExtraProperties;

/**
 * Finds items whose content is a single repeated byte, 0x00 or 0xFF, like
 * sparse cloud placeholders (OneDrive files on demand), wiped files, deleted
 * files whose clusters were trimmed by an SSD, erased flash memory (chip dumps,
 * some memory cards) or unused regions of unallocated space. The property
 * "filledByte" tells the byte. There is nothing to parse, carve or index in
 * them, so the content tasks skip them and only their properties (name, path,
 * size, dates, hashes...) are indexed.
 *
 * They keep the type and categories given by their name or data source, so
 * they can still be found by them; RefineCategoryTask.js adds the category
 * "Files Filled with 00 or FF". Tasks chosen by type that would read the
 * content (thumbnails, previews, transcription, embedded disks...) skip them.
 *
 * HashTask reads the whole content anyway and leaves the result here. The other
 * items (hashing disabled, big unallocated chunks, fragments...) are read until
 * the first different byte, if the following tasks would read them anyway (see
 * MAX_LEN_NOT_READ_ANYWAY).
 */
public class FilledByteTask extends AbstractTask {

    private static final Logger LOGGER = LoggerFactory.getLogger(FilledByteTask.class);

    public static final String ENABLE_PARAM = "enableFilledByteDetection";

    /**
     * Temporary attribute left by HashTask after reading the whole content: the
     * byte repeated in all of it (0x00 or 0xFF) or NOT_FILLED.
     */
    public static final String FILL_SCAN_RESULT = "fillScanResult";

    public static final int NOT_FILLED = -1;

    private static final int BUF_LEN = 1 << 20;

    private static final int PROBE_LEN = 64 << 10;

    private static final int NUM_PROBES = 16;

    /**
     * Big items are probed at a few places before being read from the start, so a
     * chunk of unallocated space with data far from its start is not read twice.
     */
    private static final long MIN_LEN_TO_PROBE = 64L << 20;

    /**
     * If neither the strings of unknown files are extracted nor carving is
     * enabled (e.g. triage profile), the content of an item that HashTask did
     * not read could be read here only to save tasks that would read little or
     * nothing of it. Then only items that will be typed by their signature and
     * are not bigger than this are read: not fragments or other items whose
     * type was given before.
     */
    static final long MAX_LEN_NOT_READ_ANYWAY = 16L << 20;

    private static final byte[] ZEROS = new byte[PROBE_LEN];
    private static final byte[] ONES = new byte[PROBE_LEN];
    static {
        Arrays.fill(ONES, (byte) 0xFF);
    }

    private static final AtomicLong zeroItems = new AtomicLong();
    private static final AtomicLong zeroBytes = new AtomicLong();
    private static final AtomicLong ffItems = new AtomicLong();
    private static final AtomicLong ffBytes = new AtomicLong();
    private static final AtomicLong scannedItems = new AtomicLong();
    private static final AtomicLong scannedBytes = new AtomicLong();
    private static final AtomicBoolean logged = new AtomicBoolean();

    private boolean enabled;
    private boolean contentReadAnyway = true;
    private byte[] buf;

    /**
     * Checks if a content, given as a sequence of buffers, is the same byte (0x00
     * or 0xFF) repeated. After a different byte, the next buffers are not checked.
     */
    static class FillChecker {

        private static final int NOTHING_READ = -2;

        private int fill = NOTHING_READ;

        void reset() {
            fill = NOTHING_READ;
        }

        /**
         * @return false if a different byte was found, now or before.
         */
        boolean update(byte[] b, int off, int len) {
            if (len > 0 && fill != NOT_FILLED) {
                if (fill == NOTHING_READ) {
                    fill = b[off] == 0 ? 0 : b[off] == (byte) 0xFF ? 0xFF : NOT_FILLED;
                }
                if (fill != NOT_FILLED && !isFilledWith(fill == 0 ? ZEROS : ONES, b, off, len)) {
                    fill = NOT_FILLED;
                }
            }
            return fill != NOT_FILLED;
        }

        /**
         * @return the repeated byte, 0x00 or 0xFF, or NOT_FILLED.
         */
        int getFill() {
            return fill == NOTHING_READ ? NOT_FILLED : fill;
        }
    }

    /**
     * @return true if the content was found to be only 0x00 or only 0xFF: there is
     *         nothing to read in it.
     */
    public static boolean isFilled(IItem item) {
        return item.getExtraAttribute(ExtraProperties.FILLED_BYTE) != null;
    }

    private static boolean isFilledWith(byte[] pattern, byte[] b, int off, int len) {
        while (len > 0) {
            int n = Math.min(len, pattern.length);
            if (Arrays.mismatch(b, off, off + n, pattern, 0, n) != -1) {
                return false;
            }
            off += n;
            len -= n;
        }
        return true;
    }

    @Override
    public List<Configurable<?>> getConfigurables() {
        return Arrays.asList(new EnableTaskProperty(ENABLE_PARAM));
    }

    @Override
    public void init(ConfigurationManager configurationManager) throws Exception {
        enabled = configurationManager.getEnableTaskProperty(ENABLE_PARAM);
        ParsingTaskConfig parsingConfig = configurationManager.findObject(ParsingTaskConfig.class);
        CarverTaskConfig carverConfig = configurationManager.findObject(CarverTaskConfig.class);
        contentReadAnyway = (parsingConfig != null && parsingConfig.isEnabled()
                && parsingConfig.isParseUnknownFiles()) || (carverConfig != null && carverConfig.isEnabled());
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void finish() throws Exception {
        if (!logged.getAndSet(true)) {
            LOGGER.info("Items filled with 00: {} ({} bytes), with FF: {} ({} bytes). Items read by this task: {} ({} bytes)",
                    zeroItems.get(), zeroBytes.get(), ffItems.get(), ffBytes.get(), scannedItems.get(),
                    scannedBytes.get());
        }
    }

    @Override
    protected void process(IItem evidence) throws Exception {

        if (isFilled(evidence)) {
            return;
        }

        Object hashResult = evidence.getTempAttribute(FILL_SCAN_RESULT);
        if (hashResult != null) {
            setFilledByte(evidence, (Integer) hashResult);

        } else if (isToScan(evidence)) {
            setFilledByte(evidence, scan(evidence));
        }
    }

    private boolean isToScan(IItem item) {
        Long len = item.getLength();
        if (!contentReadAnyway && (item.getMediaType() != null || len == null || len > MAX_LEN_NOT_READ_ANYWAY)) {
            return false;
        }
        return len != null && len > 0 && !item.isDir() && !item.isRoot()
                && (caseData == null || !caseData.isIpedReport())
                && (item.getInputStreamFactory() == null || !item.getInputStreamFactory().returnsEmptyInputStream())
                && item.getExtraAttribute(IgnoreHardLinkTask.IGNORE_HARDLINK_ATTR) == null
                // HashTask could not read it: don't read a damaged item again
                && item.getExtraAttribute("ioError") == null;
    }

    private void setFilledByte(IItem item, int fill) {
        if (fill == NOT_FILLED) {
            return;
        }
        item.setExtraAttribute(ExtraProperties.FILLED_BYTE, String.format("%02X", fill));
        (fill == 0 ? zeroItems : ffItems).incrementAndGet();
        (fill == 0 ? zeroBytes : ffBytes).addAndGet(item.getLength());
    }

    /**
     * @return 0x00 or 0xFF if the whole content was read and is this byte repeated,
     *         NOT_FILLED otherwise.
     */
    private int scan(IItem item) {
        long len = item.getLength();
        FillChecker checker = new FillChecker();
        if (buf == null) {
            buf = new byte[BUF_LEN];
        }
        long read = 0, total = 0;
        try (SeekableInputStream is = item.getSeekableInputStream()) {
            if (len >= MIN_LEN_TO_PROBE) {
                for (int i = 0; i < NUM_PROBES; i++) {
                    is.seek((len - PROBE_LEN) * i / (NUM_PROBES - 1));
                    int n = readFully(is, PROBE_LEN);
                    read += n;
                    if (!checker.update(buf, 0, n)) {
                        return NOT_FILLED;
                    }
                }
                is.seek(0);
            }
            // most items have different bytes at their start: read little first
            int n, toRead = PROBE_LEN;
            while ((n = is.read(buf, 0, toRead)) != -1) {
                toRead = BUF_LEN;
                if (Thread.currentThread().isInterrupted()) {
                    return NOT_FILLED;
                }
                read += n;
                total += n;
                if (!checker.update(buf, 0, n)) {
                    return NOT_FILLED;
                }
            }
            // content shorter or longer than the item size is not trusted
            return total == len ? checker.getFill() : NOT_FILLED;

        } catch (IOException e) {
            LOGGER.debug("Error reading {} ({} bytes): {}", item.getPath(), len, e.toString());
            return NOT_FILLED;

        } catch (Exception e) {
            // not flagged, processed as usual, like HashTask does on any error
            LOGGER.warn("{} Error checking the bytes of {} ({} bytes)\t{}", Thread.currentThread().getName(),
                    item.getPath(), len, e.toString());
            return NOT_FILLED;

        } finally {
            scannedItems.incrementAndGet();
            scannedBytes.addAndGet(read);
        }
    }

    private int readFully(SeekableInputStream is, int len) throws IOException {
        int off = 0, n;
        while (off < len && (n = is.read(buf, off, len - off)) != -1) {
            off += n;
        }
        return off;
    }

}
