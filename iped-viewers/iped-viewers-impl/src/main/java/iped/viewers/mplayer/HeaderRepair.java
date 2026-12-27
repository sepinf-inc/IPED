package iped.viewers.mplayer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;

/**
 * Reads a video or audio file that FFmpeg refuses because a part of its header
 * is damaged, with that part repaired or hidden, if the rest can be seen or heard
 * without it:
 * <ul>
 * <li>MP4, MOV and 3GP: an error in the tables of any track makes the whole file
 * be refused, so the tracks that are not video, and the metadata, are hidden. If
 * the chain of boxes does not reach the movie box, as when some bytes of the
 * file were lost, the last good box is made to end at it.
 * <li>ASF and WMV: an unknown type of stream makes the whole file be refused.
 * The identifiers of which a few bytes changed are put back, and the objects of
 * an impossible size end where the next one starts.
 * </ul>
 * The bytes are changed after they are read: the file is not.
 */
final class HeaderRepair {

    private static final Logger LOGGER = LoggerFactory.getLogger(HeaderRepair.class);

    /**
     * Most bytes where a lost movie box is looked for, after the last good box and
     * at the end of the file.
     */
    private static final int MAX_SEARCH = 32 << 20;

    /**
     * Bytes read at once.
     */
    private static final int READ_SIZE = 1 << 18;

    /**
     * Most boxes in a movie box: usual ones have less than 10.
     */
    private static final int MAX_BOXES = 1000;

    /**
     * Bytes of a track read to know its kind: it comes before the tables.
     */
    private static final int TRACK_START = 16 << 10;

    /**
     * Most bytes of the header of an ASF file.
     */
    private static final int MAX_ASF_HEADER = 1 << 20;

    /**
     * Most bytes changed of an identifier of 16 to take it as a known one.
     */
    private static final int MAX_CHANGED = 4;

    private static final Set<String> TOP_BOXES = Set.of("ftyp", "moov", "mdat", "free", "skip", "wide", "pnot", "uuid",
            "styp", "sidx", "moof", "meta", "udta");

    /**
     * What may be in a movie box and is not hidden, besides the video tracks.
     */
    private static final Set<String> MOVIE_BOXES = Set.of("mvhd", "mvex", "cmov");

    private static final byte[] ASF_HEADER = id("3026b2758e66cf11a6d900aa0062ce6c");
    private static final byte[] ASF_DATA = id("3626b2758e66cf11a6d900aa0062ce6c");
    private static final byte[] ASF_FILE = id("a1dcab8c47a9cf118ee400c00c205365");
    private static final byte[] ASF_STREAM = id("9107dcb7b7a9cf118ee600c00c205365");
    private static final byte[][] ASF_OBJECTS = { ASF_DATA, ASF_FILE, ASF_STREAM,
            // Header extension, content description and its extension, codecs, bit rates
            id("b503bf5f2ea9cf118ee300c00c205365"), id("3326b2758e66cf11a6d900aa0062ce6c"),
            id("40a4d0d207e3d21197f000a0c95ea850"), id("4052d1861d31d011a3a400a0c90348f6"),
            id("ce75f87b8d46d1118d82006097c9a2b2"),
            // Error correction, mutual exclusion, markers, commands, padding
            id("3526b2758e66cf11a6d900aa0062ce6c"), id("dc29e2d6da35d111903400a0c90349be"),
            id("01cd87f451a9cf118ee600c00c205365"), id("301afb1e620bd011a39b00a0c90348f6"),
            id("74d40618dfca0945a4ba9aabcb96aae8") };
    private static final byte[] ASF_SOUND = id("409e69f84d5bcf11a8fd00805f5c442b");
    private static final byte[][] ASF_STREAMS = { id("c0ef19bc4d5bcf11a8fd00805f5c442b"), ASF_SOUND };
    // Of no known type: it is skipped by its size
    private static final byte[] ASF_HIDDEN = new byte[16];

    private final SeekableInputStream in;
    private final long size;
    private final BooleanSupplier mustStop;

    /**
     * The bytes that are others, by their positions.
     */
    private final TreeMap<Long, byte[]> changes = new TreeMap<>();
    private boolean soundHidden;

    private HeaderRepair(SeekableInputStream in, BooleanSupplier mustStop) throws IOException {
        this.in = in;
        this.mustStop = mustStop;
        size = in.size();
    }

    private static byte[] id(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    /**
     * @param in
     *            the bytes of the source, as MPlayer got them: with zeros for those
     *            that can't be read, so that they can be repaired too.
     * @param mustStop
     *            tells if it must not go on: it may read some MB of the file.
     * @return a source of the video with its header repaired, or null if there is
     *         nothing to repair or the file is not of these formats.
     */
    static RepairedSource repair(IStreamSource source, SeekableInputStream in, BooleanSupplier mustStop) {
        try {
            HeaderRepair repair = new HeaderRepair(in, mustStop);
            return repair.repairAsf() || repair.repairMovie()
                    ? new RepairedSource(source, repair.changes, repair.soundHidden)
                    : null;
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("Header not repaired: {}", e.toString());
            return null;
        }
    }

    /**
     * An item seen with some of its bytes changed.
     */
    static final class RepairedSource implements IStreamSource {
        private final IStreamSource source;
        private final TreeMap<Long, byte[]> changes;
        private final boolean soundHidden;

        private RepairedSource(IStreamSource source, TreeMap<Long, byte[]> changes, boolean soundHidden) {
            this.source = source;
            this.changes = changes;
            this.soundHidden = soundHidden;
        }

        /**
         * @return if the file has sound that is not seen.
         */
        boolean isSoundHidden() {
            return soundHidden;
        }

        @Override
        public SeekableInputStream getDirectInputStream() throws IOException {
            return new RepairedStream(source.getDirectInputStream(), changes);
        }

        @Override
        public SeekableInputStream getSeekableInputStream() throws IOException {
            return getDirectInputStream();
        }

        @Override
        public SeekableByteChannel getSeekableByteChannel() throws IOException {
            throw new IOException("Just read as a stream");
        }

        @Override
        public File getTempFile() throws IOException {
            throw new IOException("Just read as a stream");
        }
    }

    private static final class RepairedStream extends SeekableInputStream {
        private final SeekableInputStream in;
        private final TreeMap<Long, byte[]> changes;

        RepairedStream(SeekableInputStream in, TreeMap<Long, byte[]> changes) {
            this.in = in;
            this.changes = changes;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            long position = in.position();
            int n = in.read(buffer, offset, length);
            change(changes, position, buffer, offset, n);
            return n;
        }

        @Override
        public void seek(long position) throws IOException {
            in.seek(position);
        }

        @Override
        public long approach(long position) throws IOException {
            return in.approach(position);
        }

        @Override
        public long position() throws IOException {
            return in.position();
        }

        @Override
        public long size() throws IOException {
            return in.size();
        }

        @Override
        public int available() throws IOException {
            return in.available();
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    /**
     * Changes the bytes read from a position.
     */
    private static void change(TreeMap<Long, byte[]> changes, long position, byte[] buffer, int offset, int length) {
        for (Map.Entry<Long, byte[]> change : changes.headMap(position + Math.max(0, length)).entrySet()) {
            long from = Math.max(position, change.getKey());
            long to = Math.min(position + length, change.getKey() + change.getValue().length);
            if (from < to) {
                System.arraycopy(change.getValue(), (int) (from - change.getKey()), buffer,
                        offset + (int) (from - position), (int) (to - from));
            }
        }
    }

    /**
     * @return the bytes from a position on, fewer at the end of the file.
     */
    private byte[] get(long position, int length) throws IOException {
        byte[] bytes = new byte[(int) Math.max(0, Math.min(length, size - position))];
        if (bytes.length > 0) {
            in.seek(position);
        }
        int total = 0;
        while (total < bytes.length) {
            if (mustStop.getAsBoolean()) {
                throw new IOException("Stopped");
            }
            int n = in.read(bytes, total, Math.min(READ_SIZE, bytes.length - total));
            if (n <= 0) {
                bytes = Arrays.copyOf(bytes, total);
                break;
            }
            total += n;
        }
        change(changes, position, bytes, 0, bytes.length);
        return bytes;
    }

    // MP4, MOV and 3GP

    private boolean repairMovie() throws IOException {
        long position = 0;
        long last = -1;
        Mp4Box movie = null;
        while (movie == null) {
            Mp4Box box = getBox(position, size);
            if (box == null || !TOP_BOXES.contains(box.type())) {
                break;
            }
            if (box.type().equals("moov")) {
                movie = box;
            } else {
                last = position;
                position = box.end();
            }
        }
        if (movie == null) {
            long start = last < 0 ? -1 : findMovie(last + 8);
            if (start < 0 || !setEnd(last, start)) {
                return false;
            }
            movie = getBox(start, size);
        }
        boolean video = false;
        long end = movie == null ? 0 : movie.end();
        Mp4Box box = movie == null ? null : getBox(movie.content(), end);
        int count = 0;
        while (box != null) {
            if (++count > MAX_BOXES) {
                return false;
            }
            String kind = box.type().equals("trak") ? getKind(box) : "";
            soundHidden |= kind.equals("soun");
            if (kind.equals("vide")) {
                video = true;
            } else if (!MOVIE_BOXES.contains(box.type())) {
                // Its type is none that FFmpeg knows
                changes.put(box.start() + 4, "free".getBytes(StandardCharsets.ISO_8859_1));
            }
            box = getBox(box.end(), end);
        }
        return video;
    }

    /**
     * @return the box at a position, or null if there is none.
     */
    private Mp4Box getBox(long position, long limit) throws IOException {
        long end = Math.min(limit, size);
        return position >= end ? null : Mp4Box.read(get(position, Mp4Box.HEADER), position, end);
    }

    /**
     * Makes a box end at a position.
     */
    private boolean setEnd(long start, long end) throws IOException {
        byte[] header = get(start, 8);
        boolean big = header[0] == 0 && header[1] == 0 && header[2] == 0 && header[3] == 1;
        long length = end - start;
        if (big && length >= 16) {
            changes.put(start + 8, ByteBuffer.allocate(8).putLong(length).array());
        } else if (!big && length >= 8 && length <= 0xFFFFFFFFL) {
            changes.put(start, ByteBuffer.allocate(4).putInt((int) length).array());
        } else {
            return false;
        }
        return true;
    }

    /**
     * @return where a movie box starts, after a position, or -1.
     */
    private long findMovie(long from) throws IOException {
        long found = findMovie(from, Math.min(size, from + MAX_SEARCH));
        return found >= 0 ? found : findMovie(Math.max(from + MAX_SEARCH, size - MAX_SEARCH), size);
    }

    private long findMovie(long from, long to) throws IOException {
        byte[] movie = "moov".getBytes(StandardCharsets.ISO_8859_1);
        for (long start = from; start < to; start += READ_SIZE) {
            // Its size, its type, and the size and the type of the first box in it
            byte[] bytes = get(start, READ_SIZE + 16);
            for (int i = indexOf(bytes, movie, 4); i >= 0 && i + 12 <= bytes.length; i = indexOf(bytes, movie, i + 1)) {
                String first = new String(bytes, i + 8, 4, StandardCharsets.ISO_8859_1);
                if (first.equals("mvhd") || first.equals("cmov") || first.equals("trak") || first.equals("iods")) {
                    return start + i - 4;
                }
            }
        }
        return -1;
    }

    /**
     * @return "vide", "soun", or that of another track.
     */
    private String getKind(Mp4Box track) throws IOException {
        byte[] bytes = get(track.start(), (int) Math.min(TRACK_START, track.end() - track.start()));
        int handler = indexOf(bytes, "hdlr".getBytes(StandardCharsets.ISO_8859_1), 0);
        String kind = handler < 0 || handler + 16 > bytes.length ? ""
                : new String(bytes, handler + 12, 4, StandardCharsets.ISO_8859_1);
        if (kind.equals("vide") || kind.equals("soun")) {
            return kind;
        }
        // It may be damaged: they have boxes of their own
        return indexOf(bytes, "vmhd".getBytes(StandardCharsets.ISO_8859_1), 0) >= 0 ? "vide"
                : indexOf(bytes, "smhd".getBytes(StandardCharsets.ISO_8859_1), 0) >= 0 ? "soun" : kind;
    }

    private static int indexOf(byte[] bytes, byte[] wanted, int from) {
        for (int i = from; i + wanted.length <= bytes.length; i++) {
            if (Arrays.equals(bytes, i, i + wanted.length, wanted, 0, wanted.length)) {
                return i;
            }
        }
        return -1;
    }

    // ASF and WMV

    private boolean repairAsf() throws IOException {
        if (countChanged(get(0, 16), 0, ASF_HEADER) > MAX_CHANGED) {
            return false;
        }
        byte[] bytes = get(0, MAX_ASF_HEADER);
        byte[] original = bytes.clone();
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(0, ASF_HEADER);
        // If there is any stream of video or sound, and if there is sound
        boolean media = false;
        boolean sound = false;
        int position = 30;
        while (position + 24 <= bytes.length) {
            byte[] type = findSimilar(bytes, position, ASF_OBJECTS);
            if (type != null) {
                buffer.put(position, type);
            }
            if (type == ASF_DATA) {
                if (media && !Arrays.equals(bytes, original)) {
                    changes.put(0L, Arrays.copyOf(bytes, position + 16));
                    soundHidden &= !sound;
                    return true;
                }
                return false;
            }
            long length = buffer.getLong(position + 16);
            if (length < 24 || length > bytes.length - position - 16
                    || findSimilar(bytes, (int) (position + length), ASF_OBJECTS) == null) {
                // What follows is not an object
                int next = findObject(bytes, position + 24);
                if (next < 0) {
                    return false;
                }
                if (type != ASF_STREAM && type != ASF_FILE) {
                    buffer.put(position, ASF_HIDDEN);
                }
                length = next - position;
                buffer.putLong(position + 16, length);
            }
            if (type == ASF_STREAM && length >= 40) {
                byte[] kind = findSimilar(bytes, position + 24, ASF_STREAMS);
                buffer.put(kind == null ? position : position + 24, kind == null ? ASF_HIDDEN : kind);
                media |= kind != null;
                sound |= kind == ASF_SOUND;
                // Of unknown kind, but others than video and sound are rare
                soundHidden |= kind == null;
            }
            position += (int) length;
        }
        return false;
    }

    private static int findObject(byte[] bytes, int from) {
        for (int i = from; i + 16 <= bytes.length; i++) {
            for (byte[] object : ASF_OBJECTS) {
                if (Arrays.equals(bytes, i, i + 16, object, 0, 16)) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * @return the one of some identifiers that is at a position, maybe with a few
     *         bytes changed, or null if it is none of them, or it could be two.
     */
    private static byte[] findSimilar(byte[] bytes, int position, byte[][] identifiers) {
        byte[] similar = null;
        int least = MAX_CHANGED + 1;
        for (byte[] identifier : identifiers) {
            int changed = countChanged(bytes, position, identifier);
            if (changed < least) {
                least = changed;
                similar = identifier;
            } else if (changed == least) {
                similar = null;
            }
        }
        return similar;
    }

    private static int countChanged(byte[] bytes, int position, byte[] identifier) {
        if (position + identifier.length > bytes.length) {
            return Integer.MAX_VALUE;
        }
        int count = 0;
        for (int i = 0; i < identifier.length; i++) {
            count += bytes[position + i] == identifier[i] ? 0 : 1;
        }
        return count;
    }
}
