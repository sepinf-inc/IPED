package iped.engine.task.video;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Reads a video or audio file that FFmpeg refuses because a part of its header
 * is damaged, with that part repaired or hidden, if the rest can be seen or heard
 * without it:
 * <ul>
 * <li>MP4, MOV and 3GP: if the chain of boxes does not reach the movie box, as
 * when some bytes of the file were lost, the last good box is made to end at it.
 * An error in the tables of any track makes the whole file be refused: the
 * metadata and the tracks that are neither video nor sound are hidden, and, if it
 * still is, the sound too.
 * <li>ASF and WMV: an unknown type of stream makes the whole file be refused. The
 * identifiers of which a few bytes changed are put back, and the objects of an
 * impossible size end where the next one starts.
 * </ul>
 * The bytes are changed after they are read: the file is not.
 */
final class HeaderRepair implements FFmpegLibs.Reader {

    /**
     * Most bytes where a lost movie box is looked for, after the last good box and
     * at the end of the file.
     */
    private static final int MAX_SEARCH = 32 << 20;

    /**
     * Bytes read at once: each read may cost a round trip to the process that has
     * the video, and the memory of this one is small.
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
     * What may be in a movie box and is not hidden, besides the tracks of video and
     * sound.
     */
    private static final Set<String> MOVIE_BOXES = Set.of("mvhd", "mvex", "cmov");

    /**
     * Kinds of tracks.
     */
    private static final String VIDEO = "vide";
    private static final String SOUND = "soun";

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
    // Of video and of sound
    private static final byte[][] ASF_STREAMS = { id("c0ef19bc4d5bcf11a8fd00805f5c442b"),
            id("409e69f84d5bcf11a8fd00805f5c442b") };
    // Of no known type: it is skipped by its size
    private static final byte[] ASF_HIDDEN = new byte[16];

    private final FFmpegLibs.Reader reader;
    private final long size;
    private final long deadline;

    /**
     * The bytes that are others, by their positions.
     */
    private final TreeMap<Long, byte[]> changes;

    private record Box(long start, long end, int headerLength, String type) {
    }

    private HeaderRepair(FFmpegLibs.Reader reader, long deadline, TreeMap<Long, byte[]> changes) {
        this.reader = reader;
        this.deadline = deadline;
        this.changes = changes;
        size = reader.size();
    }

    private static byte[] id(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    /**
     * @param deadline
     *            for what it reads now, from {@link FFmpegLibs#deadline}.
     * @return readers of the file with its header repaired, to be tried in this
     *         order: each one changes more of it than the one before. None if there
     *         is nothing to repair or the file is not of these formats.
     */
    static List<FFmpegLibs.Reader> repair(FFmpegLibs.Reader reader, long deadline) {
        try {
            HeaderRepair repair = new HeaderRepair(reader, deadline, new TreeMap<>());
            return repair.repairAsf() ? List.of(repair) : repair.repairMovie();
        } catch (IOException | RuntimeException e) {
            FFmpegLibs.log("Header not repaired", e);
            return List.of();
        }
    }

    /**
     * @return a reader of the file with what was changed until now.
     */
    private FFmpegLibs.Reader copy() {
        return new HeaderRepair(reader, deadline, new TreeMap<>(changes));
    }

    @Override
    public long size() {
        return size;
    }

    @Override
    public int read(long position, byte[] buffer, int length) throws IOException {
        int n = reader.read(position, buffer, length);
        for (Map.Entry<Long, byte[]> change : changes.headMap(position + Math.max(0, n)).entrySet()) {
            long from = Math.max(position, change.getKey());
            long to = Math.min(position + n, change.getKey() + change.getValue().length);
            if (from < to) {
                System.arraycopy(change.getValue(), (int) (from - change.getKey()), buffer, (int) (from - position),
                        (int) (to - from));
            }
        }
        return n;
    }

    /**
     * @return the bytes from a position on, fewer at the end of the file.
     */
    private byte[] get(long position, int length) throws IOException {
        byte[] bytes = new byte[(int) Math.max(0, Math.min(length, size - position))];
        byte[] part = new byte[Math.min(bytes.length, READ_SIZE)];
        int total = 0;
        while (total < bytes.length) {
            if (FFmpegLibs.mustStop(deadline)) {
                throw new IOException("No time left");
            }
            int n = read(position + total, part, Math.min(part.length, bytes.length - total));
            if (n <= 0) {
                return Arrays.copyOf(bytes, total);
            }
            System.arraycopy(part, 0, bytes, total, n);
            total += n;
        }
        return bytes;
    }

    // MP4, MOV and 3GP

    /**
     * @return the file with the movie box where it is, if it was lost, then without
     *         what is neither video nor sound, and at last without the sound.
     */
    private List<FFmpegLibs.Reader> repairMovie() throws IOException {
        List<FFmpegLibs.Reader> repaired = new ArrayList<>();
        long position = 0;
        long last = -1;
        Box movie = null;
        while (movie == null) {
            Box box = getBox(position, size);
            if (box == null || !TOP_BOXES.contains(box.type)) {
                break;
            }
            if (box.type.equals("moov")) {
                movie = box;
            } else {
                last = position;
                position = box.end;
            }
        }
        if (movie == null) {
            long start = last < 0 ? -1 : findMovie(last + 8);
            if (start < 0 || !setEnd(last, start)) {
                return repaired;
            }
            repaired.add(copy());
            movie = getBox(start, size);
        }
        boolean video = false;
        boolean others = false;
        List<Box> sounds = new ArrayList<>();
        long end = movie == null ? 0 : movie.end;
        Box box = movie == null ? null : getBox(movie.start + movie.headerLength, end);
        int count = 0;
        while (box != null) {
            if (++count > MAX_BOXES) {
                return repaired;
            }
            String kind = box.type.equals("trak") ? getKind(box) : "";
            if (kind.equals(VIDEO)) {
                video = true;
            } else if (kind.equals(SOUND)) {
                sounds.add(box);
            } else if (!MOVIE_BOXES.contains(box.type)) {
                hide(box);
                others = true;
            }
            box = getBox(box.end, end);
        }
        if (others && (video || !sounds.isEmpty())) {
            repaired.add(copy());
        }
        if (video && !sounds.isEmpty()) {
            sounds.forEach(this::hide);
            repaired.add(copy());
        }
        return repaired;
    }

    private void hide(Box box) {
        // Its type is none that FFmpeg knows
        changes.put(box.start + 4, "free".getBytes(StandardCharsets.ISO_8859_1));
    }

    /**
     * @return the box at a position, which may end after the limit if the file was
     *         cut, or null if there is none.
     */
    private Box getBox(long position, long limit) throws IOException {
        if (position + 8 > Math.min(limit, size)) {
            return null;
        }
        byte[] header = get(position, 16);
        ByteBuffer buffer = ByteBuffer.wrap(header);
        long length = buffer.getInt() & 0xFFFFFFFFL;
        String type = new String(header, 4, 4, StandardCharsets.ISO_8859_1);
        int headerLength = 8;
        if (length == 1 && header.length == 16) {
            length = buffer.getLong(8);
            headerLength = 16;
        } else if (length == 0) {
            length = limit - position;
        }
        if (length < headerLength || position + length < 0) {
            return null;
        }
        return new Box(position, position + length, headerLength, type);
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
     * @return the kind of a track, as its handler tells it. If that is damaged, it is
     *         known by the header of its media.
     */
    private String getKind(Box track) throws IOException {
        byte[] bytes = get(track.start, (int) Math.min(TRACK_START, track.end - track.start));
        int handler = indexOf(bytes, "hdlr".getBytes(StandardCharsets.ISO_8859_1), 0);
        String kind = handler < 0 || handler + 16 > bytes.length ? ""
                : new String(bytes, handler + 12, 4, StandardCharsets.ISO_8859_1);
        if (kind.equals(VIDEO) || kind.equals(SOUND)) {
            return kind;
        }
        return indexOf(bytes, "vmhd".getBytes(StandardCharsets.ISO_8859_1), 0) >= 0 ? VIDEO
                : indexOf(bytes, "smhd".getBytes(StandardCharsets.ISO_8859_1), 0) >= 0 ? SOUND : kind;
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
        byte[] bytes = get(0, MAX_ASF_HEADER);
        if (bytes.length < 54 || countChanged(bytes, 0, ASF_HEADER) > MAX_CHANGED) {
            return false;
        }
        byte[] original = bytes.clone();
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(0, ASF_HEADER);
        // If there is any stream of video or sound
        boolean media = false;
        int position = 30;
        while (position + 24 <= bytes.length) {
            byte[] type = findSimilar(bytes, position, ASF_OBJECTS);
            if (type != null) {
                buffer.put(position, type);
            }
            if (type == ASF_DATA) {
                if (media && !Arrays.equals(bytes, original)) {
                    changes.put(0L, Arrays.copyOf(bytes, position + 16));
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
