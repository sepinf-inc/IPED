package iped.viewers.mplayer;

import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import iped.io.SeekableInputStream;

/**
 * Finds how the colors of a video are coded, which MPlayer does not tell. It is
 * in the headers of MP4, QuickTime and Matroska files, and in those of H.264,
 * H.265, AV1, MPEG-4 and MPEG-2 streams, which, but those of AV1, are found in
 * files of any other kind by their start codes.
 * <p>
 * Also finds, in the same headers, what must be told to the decoder so that
 * MPlayer shows all the frames at their times.
 */
final class VideoHeaderReader {

    /**
     * Part read of the beginning of the files of other kinds.
     */
    private static final int BEGINNING = 1 << 20;

    /**
     * Most bytes of a header kept in memory.
     */
    private static final int MAX_HEADER = 4 << 20;

    /**
     * Most boxes or elements passed to find the headers, in the whole file: one made
     * just of them would be read for hours.
     */
    private static final int MAX_ELEMENTS = 10000;

    /**
     * Frames whose times are read to know in which order they are shown.
     */
    private static final int ORDER_FRAMES = 2000;

    // Elements of Matroska
    private static final int EBML = 0x1A45DFA3;
    private static final int SEGMENT = 0x18538067;
    private static final int TRACKS = 0x1654AE6B;
    private static final int CLUSTER = 0x1F43B675;
    private static final int TRACK_ENTRY = 0xAE;
    private static final int TRACK_TYPE = 0x83;
    private static final int CODEC_ID = 0x86;
    private static final int CODEC_PRIVATE = 0x63A2;
    private static final int VIDEO = 0xE0;
    private static final int COLOUR = 0x55B0;
    private static final int MATRIX = 0x55B1;
    private static final int RANGE = 0x55B9;
    private static final int TRANSFER = 0x55BA;
    private static final int PRIMARIES = 0x55BB;

    /**
     * Longest table with the times of the frames that is read, in bytes.
     */
    private static final int MAX_TIMES = 8 << 20;

    /**
     * Added to the end of the video, in seconds: some frames are shown later than
     * their order tells.
     */
    private static final double END_MARGIN = 0.25;

    private final SeekableInputStream in;
    private final long size;
    private int elements;
    // The first sequence of H.264 found in an MP4 file, or null
    private SequenceHeader sequence;
    private int heldFrames;
    private boolean oneFrame;
    private double videoEnd = Double.NaN;

    /**
     * What the headers of a file tell.
     *
     * @param heldFrames
     *            frames that the decoder must hold to show all of them, if it would
     *            hold less, or 0. Some H.264 streams declare fewer than they need,
     *            as those of Ambarella processors, used in many cameras, or nothing:
     *            the decoder leaves out the frames that come later than it expects,
     *            and MPlayer shows others at a wrong time.
     * @param oneFrame
     *            if the decoder must not begin several frames at the same time. To
     *            know the time of a frame, MPlayer counts the packets that the
     *            decoder holds as frames. But those of VP9 may have a second one
     *            that is not shown, and each field of an H.264 frame may be a packet
     *            in MPEG-TS and MPEG-PS, as in most interlaced TV recordings and
     *            AVCHD cameras.
     * @param videoEnd
     *            seconds after which there are no more frames, or NaN if it is not
     *            known. The audio may go on much longer, e.g. with a still picture.
     */
    record Header(VideoColors colors, int heldFrames, boolean oneFrame, double videoEnd) {
    }

    private VideoHeaderReader(SeekableInputStream in) throws IOException {
        this.in = in;
        this.size = in.size();
    }

    /**
     * @return what the file tells, nothing if it can't be read or understood.
     */
    static Header readHeader(SeekableInputStream in) {
        try {
            VideoHeaderReader reader = new VideoHeaderReader(in);
            return new Header(reader.read(), reader.heldFrames, reader.oneFrame, reader.videoEnd);
        } catch (IOException | IndexOutOfBoundsException e) {
            // Damaged, or not what it seemed
            return new Header(VideoColors.UNKNOWN, 0, false, Double.NaN);
        }
    }

    private VideoColors read() throws IOException {
        byte[] start = read(0, (int) Math.min(size, 16));
        if (start.length < 16) {
            return VideoColors.UNKNOWN;
        }
        if (getInt(start, 0) == EBML) {
            return readMatroska();
        }
        String type = getType(start, 4);
        if (type.matches("ftyp|moov|mdat|free|skip|wide|pnot|styp")) {
            return readMp4();
        }
        byte[] beginning = read(0, (int) Math.min(size, BEGINNING));
        return findInStream(getPayload(beginning));
    }

    /**
     * Reads part of the file.
     */
    private byte[] read(long position, int length) throws IOException {
        if (length < 0 || position < 0 || position + length > size) {
            throw new EOFException();
        }
        in.seek(position);
        byte[] data = in.readNBytes(length);
        if (data.length < length) {
            throw new EOFException();
        }
        return data;
    }

    private static int getInt(byte[] data, int at) {
        return getShort(data, at) << 16 | getShort(data, at + 2);
    }

    private static int getShort(byte[] data, int at) {
        return (data[at] & 0xFF) << 8 | data[at + 1] & 0xFF;
    }

    private static String getType(byte[] data, int at) {
        return new String(data, at, 4, StandardCharsets.ISO_8859_1);
    }

    // MP4 and QuickTime

    /**
     * @param limit
     *            end of what has the box.
     * @return null if there is none.
     */
    private Mp4Box readBox(long position, long limit) throws IOException {
        countElement();
        byte[] header = read(position, (int) Math.min(Mp4Box.HEADER, limit - position));
        return Mp4Box.read(header, position, limit);
    }

    /**
     * @return the first box of a type from a position, or null.
     */
    private Mp4Box findBox(String type, long from, long limit) throws IOException {
        Mp4Box box = readBox(from, limit);
        while (box != null && !box.type().equals(type)) {
            box = readBox(box.end(), limit);
        }
        return box;
    }

    private Mp4Box findBox(String type, Mp4Box parent) throws IOException {
        return findBox(type, parent.content(), parent.end());
    }

    private void countElement() throws IOException {
        if (++elements > MAX_ELEMENTS) {
            throw new IOException("Too many boxes or elements");
        }
    }

    private VideoColors readMp4() throws IOException {
        Mp4Box movie = findBox("moov", 0, size);
        long position = movie == null ? size : movie.content();
        for (Mp4Box track; movie != null
                && (track = findBox("trak", position, movie.end())) != null; position = track.end()) {
            Mp4Box media = findBox("mdia", track);
            Mp4Box handler = media == null ? null : findBox("hdlr", media);
            if (handler == null || !getType(read(handler.content() + 8, 4), 0).equals("vide")) {
                continue;
            }
            Mp4Box tables = media;
            for (String type : new String[] { "minf", "stbl" }) {
                tables = tables == null ? null : findBox(type, tables);
            }
            Mp4Box box = tables == null ? null : findBox("stsd", tables);
            if (box != null) {
                VideoColors colors = readSampleDescription(readContent(box, MAX_HEADER));
                if (sequence != null) {
                    readHeldFrames(tables);
                }
                readVideoEnd(movie, track, media, tables);
                return colors;
            }
        }
        return VideoColors.UNKNOWN;
    }

    private byte[] readContent(Mp4Box box, int most) throws IOException {
        return read(box.content(), (int) Math.min(most, box.end() - box.content()));
    }

    /**
     * @param tables
     *            those with the times of the frames.
     */
    private void readHeldFrames(Mp4Box tables) {
        try {
            int[] later = readTimes(tables, "ctts");
            int[] durations = readTimes(tables, "stts");
            int needed = getHeldFrames(durations, later);
            heldFrames = needed > sequence.heldFrames ? needed : 0;
        } catch (IOException | IndexOutOfBoundsException e) {
            // As if it was not told
        }
    }

    /**
     * Finds the end of the video: the sum of the times of all its frames, or of the
     * parts of it that are shown, whatever is later, as the frames that are not
     * shown must not be missed if one of them is wrong.
     */
    private void readVideoEnd(Mp4Box movie, Mp4Box track, Mp4Box media, Mp4Box tables) {
        try {
            Mp4Box times = findBox("stts", tables);
            if (times == null || times.end() - times.content() > MAX_TIMES || findBox("mvex", movie) != null) {
                // Of a file in fragments the times are in each one
                return;
            }
            byte[] data = readContent(times, MAX_TIMES);
            int pairs = getInt(data, 4);
            if (pairs <= 0 || pairs > data.length / 8 - 1) {
                return;
            }
            double sum = 0;
            for (int i = 0; i < pairs; i++) {
                sum += (getInt(data, 8 + 8 * i) & 0xFFFFFFFFL) * (double) (getInt(data, 12 + 8 * i) & 0xFFFFFFFFL);
            }
            double end = sum / readTimeScale("mdhd", media);
            Mp4Box edits = findBox("edts", track);
            Mp4Box list = edits == null ? null : findBox("elst", edits);
            if (list != null) {
                data = readContent(list, MAX_HEADER);
                int length = data[0] == 1 ? 20 : 12;
                double shown = 0;
                for (int i = 0; i < getInt(data, 4); i++) {
                    int at = 8 + length * i;
                    shown += data[0] == 1 ? getInt(data, at) * 4294967296.0 + (getInt(data, at + 4) & 0xFFFFFFFFL)
                            : getInt(data, at) & 0xFFFFFFFFL;
                }
                end = Math.max(end, shown / readTimeScale("mvhd", movie));
            }
            if (end > 0 && end < 1e7) {
                videoEnd = end + END_MARGIN;
            }
        } catch (IOException | IndexOutOfBoundsException e) {
            // As if it was not told
        }
    }

    /**
     * @return units per second of the times told in a box.
     */
    private double readTimeScale(String type, Mp4Box parent) throws IOException {
        Mp4Box box = findBox(type, parent);
        if (box == null) {
            throw new EOFException();
        }
        byte[] data = read(box.content(), 24);
        int scale = getInt(data, data[0] == 1 ? 20 : 12);
        if (scale <= 0) {
            throw new EOFException();
        }
        return scale;
    }

    /**
     * Reads a table with pairs of numbers: of frames, and the one that they have.
     *
     * @return the number of each one of the first frames, none if there is no table.
     */
    private int[] readTimes(Mp4Box tables, String type) throws IOException {
        Mp4Box box = findBox(type, tables);
        if (box == null) {
            return new int[0];
        }
        byte[] data = readContent(box, 8 + 8 * ORDER_FRAMES);
        int[] times = new int[ORDER_FRAMES];
        int count = 0;
        int pairs = Math.min(getInt(data, 4), data.length / 8 - 1);
        for (int i = 0; i < pairs && count < times.length; i++) {
            int frames = getInt(data, 8 + 8 * i);
            for (int k = 0; k < frames && count < times.length; k++) {
                times[count++] = getInt(data, 12 + 8 * i);
            }
        }
        return Arrays.copyOf(times, count);
    }

    /**
     * @param durations
     *            of each frame, in the order in which they are decoded.
     * @param later
     *            how much later than in that order each one is shown.
     * @return the most frames that are decoded before another one and shown after
     * it.
     */
    private static int getHeldFrames(int[] durations, int[] later) {
        int count = Math.min(durations.length, later.length);
        long[] shown = new long[count];
        long time = 0;
        int most = 0;
        for (int i = 0; i < count; i++) {
            shown[i] = time + later[i];
            time += durations[i];
            int held = 0;
            for (int k = Math.max(0, i - SequenceHeader.MAX_HELD); k < i; k++) {
                held += shown[k] > shown[i] ? 1 : 0;
            }
            most = Math.max(most, held);
        }
        return most;
    }

    /**
     * @param data
     *            content of a stsd box: version, number of descriptions, and them.
     */
    private VideoColors readSampleDescription(byte[] data) {
        VideoColors ofFile = VideoColors.UNKNOWN;
        VideoColors ofStream = VideoColors.UNKNOWN;
        oneFrame = getType(data, 12).equals("vp09");
        int end = Math.min(data.length, 8 + getInt(data, 8));
        // The boxes come after 86 bytes of the first one
        for (int at = 8 + 86; at + 8 <= end;) {
            int length = getInt(data, at);
            if (length < 8 || length > end - at) {
                break;
            }
            byte[] content = Arrays.copyOfRange(data, at + 8, at + length);
            switch (getType(data, at + 4)) {
                case "colr":
                    String kind = getType(content, 0);
                    if (kind.equals("nclx") || kind.equals("nclc")) {
                        ofFile = new VideoColors(getShort(content, 4), getShort(content, 6), getShort(content, 8),
                                kind.equals("nclx") && content.length > 10 ? (content[10] & 0xFF) >> 7 : -1);
                    }
                    break;
                case "vpcC":
                    // After version, profile and level
                    ofFile = new VideoColors(content[7] & 0xFF, content[8] & 0xFF, content[9] & 0xFF, content[6] & 1);
                    break;
                case "avcC":
                    sequence = readAvcConfiguration(content);
                    ofStream = getColors(sequence);
                    break;
                case "hvcC":
                    ofStream = readHevcConfiguration(content);
                    break;
                case "av1C":
                    ofStream = readAv1Configuration(content);
                    break;
                case "esds":
                    ofStream = findInStream(content);
                    break;
                default:
            }
            at += length;
        }
        return ofStream.or(ofFile);
    }

    private static VideoColors getColors(SequenceHeader sequence) {
        return sequence == null ? VideoColors.UNKNOWN : sequence.colors;
    }

    /**
     * @param data
     *            AVCDecoderConfigurationRecord.
     * @return its first sequence, or null if it has none.
     */
    private static SequenceHeader readAvcConfiguration(byte[] data) {
        return data.length < 8 || (data[5] & 0x1F) == 0 ? null
                : SequenceHeader.readAvc(
                        new BitReader(data, 9, Math.min(data.length, 8 + getShort(data, 6)), true));
    }

    /**
     * @param data
     *            HEVCDecoderConfigurationRecord.
     */
    private static VideoColors readHevcConfiguration(byte[] data) {
        int at = 23;
        for (int arrays = data.length > 22 ? data[22] & 0xFF : 0; arrays > 0; arrays--) {
            boolean sequence = (data[at] & 0x3F) == 33;
            int count = getShort(data, at + 1);
            at += 3;
            for (; count > 0; count--) {
                int length = getShort(data, at);
                if (sequence) {
                    return SequenceHeader.readHevc(
                            new BitReader(data, at + 4, Math.min(data.length, at + 2 + length), true)).colors;
                }
                at += 2 + length;
            }
        }
        return VideoColors.UNKNOWN;
    }

    // Matroska and WebM

    /**
     * Reads the elements of a part of a Matroska file.
     */
    static final class Elements {
        private final byte[] data;
        private final int end;
        private int next;
        int id;
        int start;
        // Longest number if it is not known
        long length;

        Elements(byte[] data, int start, int end) {
            this.data = data;
            this.next = start;
            this.end = Math.min(end, data.length);
        }

        /**
         * Goes to the next element.
         */
        boolean next() {
            if (next >= end) {
                return false;
            }
            int bytes = Integer.numberOfLeadingZeros(data[next] & 0xFF) - 23;
            if (bytes > 4 || next + bytes >= end) {
                return false;
            }
            id = (int) getNumber(next, bytes);
            next += bytes;
            bytes = Integer.numberOfLeadingZeros(data[next] & 0xFF) - 23;
            if (bytes > 8 || next + bytes > end) {
                return false;
            }
            long mask = (1L << 7 * bytes) - 1;
            length = getNumber(next, bytes) & mask;
            if (length == mask) {
                length = Long.MAX_VALUE;
            }
            start = next + bytes;
            next = length > end - start ? end : start + (int) length;
            return true;
        }

        private long getNumber(int at, int bytes) {
            long value = 0;
            for (int i = 0; i < bytes; i++) {
                value = value << 8 | data[at + i] & 0xFF;
            }
            return value;
        }

        int getEnd() {
            return next;
        }

        int getValue() {
            return (int) getNumber();
        }

        long getNumber() {
            return getNumber(start, (int) Math.min(8, next - start));
        }

        /**
         * @return the time of a block, from that of its cluster: it is after the number
         *         of its track.
         */
        int getBlockTime() {
            return (short) getShort(data, start + Integer.numberOfLeadingZeros(data[start] & 0xFF) - 23);
        }
    }

    private VideoColors readMatroska() throws IOException {
        long position = 0;
        while (position < size) {
            countElement();
            byte[] header = read(position, (int) Math.min(12, size - position));
            Elements element = new Elements(header, 0, header.length);
            if (!element.next() || element.id == CLUSTER) {
                break;
            }
            long start = position + element.start;
            if (element.id == TRACKS) {
                return readTracks(read(start, (int) Math.min(MAX_HEADER, Math.min(element.length, size - start))));
            }
            // Those of the segment come after its header
            position = element.id == SEGMENT ? start
                    : element.length > size - start ? size : start + element.length;
        }
        return VideoColors.UNKNOWN;
    }

    private VideoColors readTracks(byte[] data) {
        Elements entries = new Elements(data, 0, data.length);
        while (entries.next()) {
            if (entries.id != TRACK_ENTRY) {
                continue;
            }
            int type = 0;
            String codec = "";
            VideoColors ofFile = VideoColors.UNKNOWN;
            byte[] configuration = {};
            Elements track = new Elements(data, entries.start, entries.getEnd());
            while (track.next()) {
                if (track.id == TRACK_TYPE) {
                    type = track.getValue();
                } else if (track.id == CODEC_ID) {
                    codec = new String(data, track.start, track.getEnd() - track.start, StandardCharsets.ISO_8859_1);
                } else if (track.id == CODEC_PRIVATE) {
                    configuration = Arrays.copyOfRange(data, track.start, track.getEnd());
                } else if (track.id == VIDEO) {
                    ofFile = readVideo(data, track.start, track.getEnd());
                }
            }
            if (type == 1) {
                oneFrame = codec.equals("V_VP9");
                VideoColors ofStream = VideoColors.UNKNOWN;
                if (codec.startsWith("V_MPEG4/ISO/AVC")) {
                    ofStream = getColors(readAvcConfiguration(configuration));
                } else if (codec.startsWith("V_MPEGH/ISO/HEVC")) {
                    ofStream = readHevcConfiguration(configuration);
                } else if (codec.startsWith("V_AV1")) {
                    ofStream = readAv1Configuration(configuration);
                } else if (codec.startsWith("V_MPEG")) {
                    ofStream = findInStream(configuration);
                }
                return ofStream.or(ofFile);
            }
        }
        return VideoColors.UNKNOWN;
    }

    private static VideoColors readVideo(byte[] data, int start, int end) {
        int primaries = VideoColors.UNSPECIFIED;
        int transfer = VideoColors.UNSPECIFIED;
        int matrix = VideoColors.UNSPECIFIED;
        int range = -1;
        Elements video = new Elements(data, start, end);
        while (video.next()) {
            if (video.id != COLOUR) {
                continue;
            }
            Elements colour = new Elements(data, video.start, video.getEnd());
            while (colour.next()) {
                switch (colour.id) {
                    case PRIMARIES:
                        primaries = colour.getValue();
                        break;
                    case TRANSFER:
                        transfer = colour.getValue();
                        break;
                    case MATRIX:
                        matrix = colour.getValue();
                        break;
                    case RANGE:
                        // 1 is limited, 2 is full
                        int value = colour.getValue();
                        range = value == 1 || value == 2 ? value - 1 : -1;
                        break;
                    default:
                }
            }
        }
        return new VideoColors(primaries, transfer, matrix, range);
    }

    // Streams

    /**
     * @return the content of the packets of an MPEG-TS, or the same data if it is
     *         not one. Those of all its streams are together: the header of the
     *         video is in one packet, or in two that usually are one after the
     *         other.
     */
    private static byte[] getPayload(byte[] data) {
        // Packets of 188 bytes, with 4 bytes before them in AVCHD or 16 after them
        for (int length : new int[] { 188, 192, 204 }) {
            for (int first = 0; first < length && first + 5 * length < data.length; first++) {
                boolean packets = true;
                for (int i = 0; i < 5 && packets; i++) {
                    packets = data[first + i * length] == 0x47;
                }
                if (!packets) {
                    continue;
                }
                byte[] payload = new byte[data.length];
                int count = 0;
                for (int at = first; at + 188 <= data.length;) {
                    if (data[at] != 0x47) {
                        // Damaged, or other data between them, as in network captures
                        at++;
                        continue;
                    }
                    int control = data[at + 3] >> 4 & 3;
                    int start = at + 4 + (control > 1 ? 1 + (data[at + 4] & 0xFF) : 0);
                    if (control % 2 != 0 && start < at + 188) {
                        System.arraycopy(data, start, payload, count, at + 188 - start);
                        count += at + 188 - start;
                    }
                    at += length;
                }
                return Arrays.copyOf(payload, count);
            }
        }
        return data;
    }

    private VideoColors findInStream(byte[] data) {
        for (int at = 0; at + 12 < data.length; at++) {
            if (data[at] == 1 && (data[at + 4] & 0xFC) == 0xFC && (data[at + 5] & 0xFF) == 0xE1
                    && (data[at + 8] & 0x1F) == 7 && data[at + 9] == data[at + 1] && data[at + 11] == data[at + 3]) {
                // The configuration of H.264, e.g. in FLV
                return getColors(
                        readAvcConfiguration(Arrays.copyOfRange(data, at, Math.min(data.length, at + 1024))));
            }
            if (data[at] != 0 || data[at + 1] != 0 || data[at + 2] != 1) {
                continue;
            }
            int code = data[at + 3] & 0xFF;
            int start = at + 3;
            if (code == 0xB3) {
                return findInMpeg2(data, start);
            }
            if (code == 0xB0) {
                return findInMpeg4(data, start);
            }
            int end = Math.min(data.length, start + 1024);
            if ((code & 0x9F) == 7 && SequenceHeader.isAvcProfile(data[start + 1] & 0xFF)) {
                SequenceHeader sequence = SequenceHeader.readAvc(new BitReader(data, start + 1, end, true));
                oneFrame = !sequence.framesOnly && hasTimedFields(data, sequence);
                return sequence.colors;
            }
            if (code == 0x42 && data[start + 1] == 1) {
                VideoColors colors = SequenceHeader.readHevc(new BitReader(data, start + 2, end, true)).colors;
                int transfer = findHevcTransfer(data, start);
                return transfer < 0 ? colors
                        : new VideoColors(colors.primaries(), transfer, colors.matrix(), colors.range());
            }
        }
        return VideoColors.UNKNOWN;
    }

    /**
     * @param data
     *            the packets of video of an MPEG-TS or MPEG-PS file.
     * @return if there are frames of H.264 whose two fields have a time each.
     */
    private static boolean hasTimedFields(byte[] data, SequenceHeader sequence) {
        // If a packet with a time began after the last slice, and what this one told:
        // the number of its frame, and if it is a field and which one
        boolean timed = false;
        int last = 0;
        for (int at = 0; at + 7 < data.length; at++) {
            int code = data[at + 3] & 0xFF;
            if (data[at] != 0 || data[at + 1] != 0 || data[at + 2] != 1) {
                continue;
            }
            if (code >> 4 == 0xE) {
                timed |= data[at + 7] < 0;
            } else if (code < 0x80 && ((code & 0x1F) == 1 || (code & 0x1F) == 5)) {
                BitReader bits = new BitReader(data, at + 4, Math.min(data.length, at + 1024), true);
                int slice;
                try {
                    bits.skipNumbers(3);
                    bits.skip(sequence.separatePlanes ? 2 : 0);
                    slice = bits.read(sequence.numberBits) << 2;
                    slice |= bits.readFlag() ? 2 | bits.read(1) : 0;
                } catch (IndexOutOfBoundsException e) {
                    // Damaged, or cut
                    slice = 0;
                }
                if (timed && (slice & 2) != 0 && slice == (last ^ 1)) {
                    return true;
                }
                last = slice;
                timed = false;
            }
        }
        return false;
    }

    /**
     * Finds the message after a sequence header of H.265 with which TV channels tell
     * that the video is HLG, hidden from the receivers that do not know it.
     *
     * @return its transfer characteristics, or -1.
     */
    private static int findHevcTransfer(byte[] data, int from) {
        for (int at = from; at + 7 < data.length && at < from + 4096; at++) {
            // A message of type 147 and length 1
            if (data[at] == 0 && data[at + 1] == 0 && data[at + 2] == 1 && data[at + 3] == 0x4E
                    && (data[at + 5] & 0xFF) == 147 && data[at + 6] == 1) {
                return data[at + 7] & 0xFF;
            }
        }
        return -1;
    }

    /**
     * Finds the extension with the colors after a sequence header of MPEG-2.
     */
    private static VideoColors findInMpeg2(byte[] data, int from) {
        for (int at = from; at + 8 < data.length && at < from + 1024; at++) {
            if (data[at] == 0 && data[at + 1] == 0 && data[at + 2] == 1 && (data[at + 3] & 0xFF) == 0xB5
                    && (data[at + 4] & 0xF1) == 0x21) {
                return new VideoColors(data[at + 5] & 0xFF, data[at + 6] & 0xFF, data[at + 7] & 0xFF,
                        VideoColors.LIMITED);
            }
        }
        return VideoColors.UNKNOWN;
    }

    /**
     * Finds the header with the colors, that of the visual object, after the start
     * of a MPEG-4 stream (DivX, Xvid and others).
     */
    private static VideoColors findInMpeg4(byte[] data, int from) {
        for (int at = from; at + 8 < data.length && at < from + 256; at++) {
            if (data[at] == 0 && data[at + 1] == 0 && data[at + 2] == 1 && (data[at + 3] & 0xFF) == 0xB5) {
                BitReader bits = new BitReader(data, at + 4, Math.min(data.length, at + 32), false);
                if (bits.readFlag()) {
                    bits.skip(7);
                }
                // Of video, with the type of its signal
                return bits.read(4) == 1 && bits.readFlag() ? SequenceHeader.readColors(bits) : VideoColors.UNKNOWN;
            }
        }
        return VideoColors.UNKNOWN;
    }

    /**
     * @param data
     *            AV1CodecConfigurationRecord: 4 bytes, and the headers of the
     *            stream.
     */
    private static VideoColors readAv1Configuration(byte[] data) {
        int at = 4;
        while (at + 2 < data.length) {
            int type = data[at] >> 3 & 15;
            boolean extension = (data[at] & 4) != 0;
            boolean withLength = (data[at] & 2) != 0;
            at += extension ? 2 : 1;
            int length = data.length - at;
            if (withLength) {
                length = 0;
                for (int shift = 0; shift < 28; shift += 7) {
                    int b = data[at++];
                    length |= (b & 0x7F) << shift;
                    if (b >= 0) {
                        break;
                    }
                }
            }
            if (type == 1) {
                return readAv1Sequence(new BitReader(data, at, data.length, false));
            }
            at += length;
        }
        return VideoColors.UNKNOWN;
    }

    /**
     * Reads a sequence header of AV1.
     */
    private static VideoColors readAv1Sequence(BitReader bits) {
        int profile = bits.read(3);
        bits.skip(1);
        boolean reduced = bits.readFlag();
        if (reduced) {
            bits.skip(5);
        } else {
            boolean model = false;
            int delayBits = 0;
            if (bits.readFlag()) {
                // Times between the pictures, and the decoder model
                bits.skip(64);
                if (bits.readFlag()) {
                    bits.skipNumbers(1);
                }
                model = bits.readFlag();
                if (model) {
                    delayBits = bits.read(5) + 1;
                    bits.skip(32 + 5 + 5);
                }
            }
            boolean delays = bits.readFlag();
            for (int points = bits.read(5); points >= 0; points--) {
                bits.skip(12);
                if (bits.read(5) > 7) {
                    bits.skip(1);
                }
                if (model && bits.readFlag()) {
                    bits.skip(2 * delayBits + 1);
                }
                if (delays && bits.readFlag()) {
                    bits.skip(4);
                }
            }
        }
        int widthBits = bits.read(4) + 1;
        int heightBits = bits.read(4) + 1;
        bits.skip(widthBits + heightBits);
        if (!reduced && bits.readFlag()) {
            bits.skip(4 + 3);
        }
        bits.skip(3);
        if (!reduced) {
            bits.skip(4);
            boolean order = bits.readFlag();
            if (order) {
                bits.skip(2);
            }
            // Tools for the contents of screens, chosen for each picture or not
            boolean screen = bits.readFlag() || bits.readFlag();
            if (screen && !bits.readFlag()) {
                bits.skip(1);
            }
            if (order) {
                bits.skip(3);
            }
        }
        bits.skip(3);
        // The colors
        boolean deep = bits.readFlag();
        if (profile == 2 && deep) {
            bits.skip(1);
        }
        if (profile != 1) {
            // Without colors
            bits.skip(1);
        }
        int primaries = VideoColors.UNSPECIFIED;
        int transfer = VideoColors.UNSPECIFIED;
        int matrix = VideoColors.UNSPECIFIED;
        if (bits.readFlag()) {
            primaries = bits.read(8);
            transfer = bits.read(8);
            matrix = bits.read(8);
        }
        return new VideoColors(primaries, transfer, matrix, matrix == 0 ? VideoColors.FULL : bits.read(1));
    }
}
