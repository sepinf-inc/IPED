package iped.viewers.mplayer;

import java.io.IOException;

import iped.io.SeekableInputStream;
import iped.viewers.mplayer.VideoHeaderReader.Elements;

/**
 * Finds the duration of a Matroska or WebM file that does not tell it, as those
 * recorded by browsers and those of recorders that were interrupted. FFmpeg
 * estimates it by the bits per second, which may be many times wrong.
 */
final class MatroskaDuration {

    private static final int EBML = 0x1A45DFA3;
    private static final int SEGMENT = 0x18538067;
    private static final int INFORMATION = 0x1549A966;
    private static final int TIME_SCALE = 0x2AD7B1;
    private static final int DURATION = 0x4489;
    private static final int CLUSTER = 0x1F43B675;
    private static final int CLUSTER_TIME = 0xE7;
    private static final int BLOCK_GROUP = 0xA0;
    private static final int BLOCK = 0xA1;
    private static final int SIMPLE_BLOCK = 0xA3;

    /**
     * Bytes read of an element: its header, and that of a block.
     */
    private static final int HEADER = 24;
    private static final int MAX_INFORMATION = 1 << 16;

    /**
     * Most elements passed before the first cluster, and in a cluster.
     */
    private static final int MAX_ELEMENTS = 1000;
    private static final int MAX_BLOCKS = 50000;

    /**
     * Where the last cluster is looked for, from the end of the file, and how much
     * of it is read at once.
     */
    private static final int MAX_SEARCH = 64 << 20;
    private static final int WINDOW = 1 << 20;

    private final SeekableInputStream in;
    private final long size;

    // Times of blocks of the last cluster read, in units of the file. They may not
    // be stored in the order in which they are shown
    private long first;
    private long last;
    private long beforeLast;

    private MatroskaDuration(SeekableInputStream in) throws IOException {
        this.in = in;
        this.size = in.size();
    }

    /**
     * @return the duration in seconds, or NaN if the file tells it, or if it is not
     *         found.
     */
    static double read(SeekableInputStream in) {
        try {
            return new MatroskaDuration(in).read();
        } catch (IOException | IndexOutOfBoundsException e) {
            // Damaged, or it can't be read
            return Double.NaN;
        }
    }

    private double read() throws IOException {
        // Usually nanoseconds in a millisecond
        long scale = 1_000_000;
        long position = 0;
        for (int i = 0; i < MAX_ELEMENTS && position < size; i++) {
            Elements element = readHeader(position);
            if (!element.next() || i == 0 && element.id != EBML) {
                return Double.NaN;
            }
            long start = position + element.start;
            if (element.id == CLUSTER) {
                return readCluster(position) ? getDuration(position, first) * scale / 1e9 : Double.NaN;
            }
            if (element.id == INFORMATION) {
                byte[] data = read(start, (int) Math.min(MAX_INFORMATION, element.length));
                Elements information = new Elements(data, 0, data.length);
                while (information.next()) {
                    // Some recorders write zero until they end
                    if (information.id == DURATION && information.getNumber() != 0) {
                        return Double.NaN;
                    }
                    scale = information.id == TIME_SCALE ? information.getValue() : scale;
                }
            }
            // Those of the segment come after its header
            position = element.id == SEGMENT ? start : getEnd(start, element);
        }
        return Double.NaN;
    }

    /**
     * @param firstCluster
     *            its position.
     * @param from
     *            time of the first block.
     * @return the time up to the end of the last block, NaN if it is not found.
     */
    private double getDuration(long firstCluster, long from) throws IOException {
        long limit = Math.max(firstCluster, size - MAX_SEARCH);
        for (long end = size; end > limit; end -= WINDOW) {
            // With the start of the next window, as an identifier may be divided
            long start = Math.max(limit, end - WINDOW);
            byte[] data = read(start, (int) (Math.min(size, end + 3) - start));
            for (int i = data.length - 4; i >= 0; i--) {
                if (data[i] == 0x1F && (data[i + 1] & 0xFF) == 0x43 && (data[i + 2] & 0xFF) == 0xB6
                        && data[i + 3] == 0x75 && readCluster(start + i) && last >= from) {
                    // The last block lasts as the one before it
                    return last - from + Math.max(0, last - beforeLast);
                }
            }
        }
        return Double.NaN;
    }

    /**
     * Finds the times of the first and of the last blocks of a cluster.
     *
     * @return false if it has none: it may not be a cluster.
     */
    private boolean readCluster(long position) throws IOException {
        Elements cluster = readHeader(position);
        if (!cluster.next()) {
            return false;
        }
        long end = getEnd(position + cluster.start, cluster);
        long time = -1;
        boolean found = false;
        position += cluster.start;
        for (int i = 0; i < MAX_BLOCKS && position < end; i++) {
            Elements element = readHeader(position);
            if (!element.next()) {
                break;
            }
            long start = position + element.start;
            if (element.id == CLUSTER_TIME) {
                time = element.getNumber();
            } else if (element.id == SIMPLE_BLOCK || element.id == BLOCK) {
                if (time < 0) {
                    return false;
                }
                long shown = time + element.getBlockTime();
                if (!found) {
                    first = last = beforeLast = shown;
                    found = true;
                } else if (shown > last) {
                    beforeLast = last;
                    last = shown;
                } else if (shown < last) {
                    beforeLast = beforeLast == last ? shown : Math.max(beforeLast, shown);
                }
            }
            // The blocks of a group come after its header
            position = element.id == BLOCK_GROUP ? start : getEnd(start, element);
        }
        return found;
    }

    private long getEnd(long start, Elements element) {
        return element.length > size - start ? size : start + element.length;
    }

    private Elements readHeader(long position) throws IOException {
        byte[] header = read(position, HEADER);
        return new Elements(header, 0, header.length);
    }

    private byte[] read(long position, int length) throws IOException {
        in.seek(position);
        return in.readNBytes((int) Math.min(length, size - position));
    }
}
