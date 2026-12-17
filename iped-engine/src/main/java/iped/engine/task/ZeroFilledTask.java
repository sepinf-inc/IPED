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
import iped.properties.MediaTypes;

/**
 * Flags items whose content is made of zero bytes only, like sparse cloud
 * placeholders (OneDrive files on demand), wiped files, deleted files whose
 * clusters were trimmed by an SSD or zeroed regions of unallocated space. There
 * is nothing to parse, carve or index in them, so the content tasks skip them
 * and only their properties (name, path, size, dates, hashes...) are indexed.
 *
 * Items that got no type from their data source get the type
 * application/x-zero-filled instead of a type guessed from their name, so tasks
 * chosen by type (thumbnails, previews, external tools...) skip them too.
 *
 * HashTask reads the whole content anyway and leaves the result here. The other
 * items (hashing disabled, big unallocated chunks, fragments...) are read until
 * the first non-zero byte, if the following tasks would read them anyway (see
 * MAX_LEN_NOT_READ_ANYWAY).
 */
public class ZeroFilledTask extends AbstractTask {

    private static final Logger LOGGER = LoggerFactory.getLogger(ZeroFilledTask.class);

    public static final String ENABLE_PARAM = "enableZeroFilledDetection";

    /**
     * Temporary attribute left by HashTask after reading the whole content:
     * Boolean.TRUE if it was not empty and all its bytes were zero.
     */
    public static final String ZERO_SCAN_RESULT = "zeroScanResult";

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

    private static final AtomicLong zeroFilledItems = new AtomicLong();
    private static final AtomicLong zeroFilledBytes = new AtomicLong();
    private static final AtomicLong scannedItems = new AtomicLong();
    private static final AtomicLong scannedBytes = new AtomicLong();
    private static final AtomicBoolean logged = new AtomicBoolean();

    private boolean enabled;
    private boolean contentReadAnyway = true;
    private byte[] buf;

    /**
     * @return true if the item was flagged as zero-filled.
     */
    public static boolean isZeroFilled(IItem item) {
        Object value = item.getExtraAttribute(ExtraProperties.ZERO_FILLED);
        return Boolean.TRUE.equals(value) || "true".equals(value);
    }

    /**
     * @return true if len bytes of b starting at off are all zero.
     */
    public static boolean isAllZeros(byte[] b, int off, int len) {
        while (len > 0) {
            int n = Math.min(len, ZEROS.length);
            if (Arrays.mismatch(b, off, off + n, ZEROS, 0, n) != -1) {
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
            LOGGER.info("Zero-filled items: {} ({} bytes). Items read by this task: {} ({} bytes)",
                    zeroFilledItems.get(), zeroFilledBytes.get(), scannedItems.get(), scannedBytes.get());
        }
    }

    @Override
    protected void process(IItem evidence) throws Exception {

        if (isZeroFilled(evidence)) {
            return;
        }

        Object hashResult = evidence.getTempAttribute(ZERO_SCAN_RESULT);
        if (hashResult != null) {
            if (Boolean.TRUE.equals(hashResult)) {
                setZeroFilled(evidence);
            }
            return;
        }

        if (isToScan(evidence) && scan(evidence)) {
            setZeroFilled(evidence);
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

    private void setZeroFilled(IItem item) {
        item.setExtraAttribute(ExtraProperties.ZERO_FILLED, true);
        if (item.getMediaType() == null) {
            item.setMediaType(MediaTypes.ZERO_FILLED);
        }
        zeroFilledItems.incrementAndGet();
        zeroFilledBytes.addAndGet(item.getLength());
    }

    /**
     * @return true if the whole content was read and all its bytes are zero.
     */
    private boolean scan(IItem item) {
        long len = item.getLength();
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
                    if (!isAllZeros(buf, 0, n)) {
                        return false;
                    }
                }
                is.seek(0);
            }
            // most items have non-zero bytes at their start: read little first
            int n, toRead = PROBE_LEN;
            while ((n = is.read(buf, 0, toRead)) != -1) {
                toRead = BUF_LEN;
                if (Thread.currentThread().isInterrupted()) {
                    return false;
                }
                read += n;
                total += n;
                if (!isAllZeros(buf, 0, n)) {
                    return false;
                }
            }
            // content shorter or longer than the item size is not trusted
            return total == len;

        } catch (IOException e) {
            LOGGER.debug("Error reading {} ({} bytes): {}", item.getPath(), len, e.toString());
            return false;

        } catch (Exception e) {
            // not flagged, processed as usual, like HashTask does on any error
            LOGGER.warn("{} Error checking zero bytes of {} ({} bytes)\t{}", Thread.currentThread().getName(),
                    item.getPath(), len, e.toString());
            return false;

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
