package iped.viewers.mplayer;

/**
 * Finds the frames of a raw H.264 stream (annex B of the standard), as many
 * video recorders export. The two fields of a frame are kept together.
 */
final class H264Parser extends RawVideoParser {

    private static final int SLICE = 1;
    private static final int PARTITION = 2;
    private static final int KEY_SLICE = 5;
    private static final int SEI = 6;
    private static final int SEQUENCE = 7;
    private static final int PICTURE = 8;
    private static final int DELIMITER = 9;

    /**
     * High bits of the code with which packets of video start in MPEG-TS and
     * MPEG-PS.
     */
    private static final int PACKET = 0xE;

    /**
     * Message of a SEI: the pictures can be decoded from here. And what comes after
     * the last message.
     */
    private static final int RECOVERY_POINT = 6;
    private static final int MESSAGES_END = 0x80;

    private static final int INTRA = 2;

    /**
     * @param redundant
     *            if a part of a picture may come again.
     */
    private record Picture(int sequence, boolean bottomOrder, int references, boolean redundant) {
    }

    /**
     * What tells a picture from the next one, in the headers of its slices.
     */
    private record Slice(int block, boolean key, int reference, int type, int picture, int number, boolean field,
            boolean bottom, int keyId, int order, int delta0, int delta1) {

        /**
         * @see "7.4.1.2.4 of the standard"
         */
        boolean isOtherPicture(Slice s) {
            return number != s.number || picture != s.picture || field != s.field || bottom != s.bottom
                    || reference != s.reference && (reference == 0 || s.reference == 0) || key != s.key
                    || key && keyId != s.keyId || order != s.order || delta0 != s.delta0 || delta1 != s.delta1;
        }

        boolean isSecondField(Slice first) {
            return field && first.field && bottom != first.bottom && number == first.number;
        }
    }

    private final SequenceHeader[] sequences = new SequenceHeader[32];
    private final Picture[] pictures = new Picture[256];

    // Last slice read, or null, and where the picture it is part of begins
    private Slice last;
    private int firstBlock;
    private boolean secondField;
    // Where the headers of the next picture begin, or -1
    private long pending = -1;
    private boolean recovery;

    // Of the frame being read
    private boolean key;
    private long order;

    // To find the order of the pictures
    private int previousHigh;
    private int previousLow;

    private boolean right;

    // If a packet with a time began after the last slice, and if some did between
    // the two fields of a frame
    private boolean timeTold;
    private boolean timedFields;

    /**
     * @param data
     *            the packets of video of an MPEG-TS or MPEG-PS file.
     * @return if there are frames whose two fields have a time each.
     */
    static boolean hasTimedFields(byte[] data) {
        H264Parser parser = new H264Parser();
        parser.read(data, data.length, 0, true);
        return parser.timedFields;
    }

    @Override
    String getCodec() {
        return "avc1";
    }

    @Override
    RawVideoParser create() {
        return new H264Parser();
    }

    @Override
    boolean isRight() {
        return right;
    }

    @Override
    void onCode(byte[] block, int code, int to, long position) {
        int header = block[code + 3] & 0xFF;
        if (code + 4 >= to || header >= 0x80) {
            timeTold |= header >> 4 == PACKET && code + 7 < to && block[code + 7] < 0;
            return;
        }
        // What is always there, so that the frames found do not depend on the blocks
        BitReader bits = new BitReader(block, code + 4, Math.min(to, code + LOOK_AHEAD), true);
        switch (header & 0x1F) {
            case SLICE:
            case PARTITION:
            case KEY_SLICE:
                onSlice(readSlice(bits, header), position);
                break;
            case SEI:
                onHeader(position);
                recovery |= hasRecoveryPoint(bits);
                break;
            case SEQUENCE:
                onHeader(position);
                SequenceHeader sequence = SequenceHeader.readAvc(bits);
                sequences[sequence.id] = sequence;
                if (last == null) {
                    setSequence(sequence);
                }
                break;
            case PICTURE:
                onHeader(position);
                onPicture(bits);
                break;
            case DELIMITER:
            case 14:
            case 15:
            case 16:
            case 17:
            case 18:
                onHeader(position);
                break;
            default:
                // Part of the picture being read
        }
    }

    /**
     * Something that is before the slices of a picture.
     */
    private void onHeader(long position) {
        if (last != null && pending < 0) {
            pending = position;
        } else if (last == null) {
            begin(position);
        }
    }

    private void onSlice(Slice slice, long position) {
        if (slice == null) {
            if (last == null) {
                // Of a stream that was cut before its headers: it can't be decoded
                forget();
            }
            return;
        }
        right = true;
        if (last == null) {
            begin(position);
            startPicture(slice);
        } else if (slice.isOtherPicture(last) || slice.block == firstBlock && !pictures[slice.picture].redundant) {
            // Some recorders do not tell a key frame from the next one, but it begins again
            if (!secondField && slice.isSecondField(last)) {
                secondField = true;
                timedFields |= timeTold;
                firstBlock = slice.block;
                order = Math.min(order, getOrder(slice));
                key |= recovery;
            } else {
                next(pending >= 0 ? pending : position, key, 0, order);
                startPicture(slice);
            }
        }
        last = slice;
        pending = -1;
        recovery = false;
        timeTold = false;
    }

    private void startPicture(Slice slice) {
        secondField = false;
        firstBlock = slice.block;
        Picture picture = pictures[slice.picture];
        // The last ones: key frames that are not marked, as FFmpeg finds them
        key = slice.key || recovery || slice.type == INTRA && picture.references <= 1
                && sequences[picture.sequence].references <= 1;
        order = getOrder(slice);
    }

    /**
     * @return the header of a slice, or null if the headers it needs were not found.
     */
    private Slice readSlice(BitReader bits, int header) {
        boolean keySlice = (header & 0x1F) == KEY_SLICE;
        int block = bits.readNumber(Integer.MAX_VALUE);
        int type = bits.readNumber(9) % 5;
        int id = bits.readNumber(pictures.length - 1);
        Picture picture = pictures[id];
        SequenceHeader sequence = picture == null ? null : sequences[picture.sequence];
        if (sequence == null) {
            return null;
        }
        if (sequence.separatePlanes) {
            bits.skip(2);
        }
        int number = bits.read(sequence.numberBits);
        boolean field = !sequence.framesOnly && bits.readFlag();
        boolean bottom = field && bits.readFlag();
        int keyId = keySlice ? bits.readNumber(Integer.MAX_VALUE) : 0;
        int low = 0;
        int delta0 = 0;
        int delta1 = 0;
        if (sequence.orderType == 0) {
            low = bits.read(sequence.orderBits);
            delta0 = picture.bottomOrder && !field ? bits.readSigned() : 0;
        } else if (sequence.orderType == 1 && !sequence.withoutOrder) {
            delta0 = bits.readSigned();
            delta1 = picture.bottomOrder && !field ? bits.readSigned() : 0;
        }
        return new Slice(block, keySlice, header >> 5, type, id, number, field, bottom, keyId, low, delta0, delta1);
    }

    /**
     * @return the order in which a picture is shown, from the last key one. Just the
     *         usual type of order is read, for the others the pictures are taken in
     *         the order of the stream.
     * @see "8.2.1.1 of the standard"
     */
    private long getOrder(Slice slice) {
        SequenceHeader sequence = sequences[pictures[slice.picture].sequence];
        if (sequence.orderType != 0) {
            return count;
        }
        if (slice.key) {
            previousHigh = 0;
            previousLow = 0;
        }
        int size = 1 << sequence.orderBits;
        int high = previousHigh;
        if (slice.order < previousLow && previousLow - slice.order >= size / 2) {
            high += size;
        } else if (slice.order > previousLow && slice.order - previousLow > size / 2) {
            high -= size;
        }
        if (slice.reference != 0) {
            previousHigh = high;
            previousLow = slice.order;
        }
        return high + slice.order + Math.min(0, slice.delta0);
    }

    @Override
    void end(long position) {
        if (last != null) {
            finish(position, key, 0, order);
        }
    }

    private static boolean hasRecoveryPoint(BitReader messages) {
        for (int type = readSum(messages); type != MESSAGES_END; type = readSum(messages)) {
            if (type == RECOVERY_POINT) {
                return true;
            }
            messages.skip(8 * readSum(messages));
        }
        return false;
    }

    /**
     * Reads the type or the size of a message: a sum of bytes, up to one that is not
     * the largest one.
     */
    private static int readSum(BitReader messages) {
        int sum = 0;
        int b;
        do {
            b = messages.read(8);
            sum += b;
        } while (b == 255);
        return sum;
    }

    private void onPicture(BitReader bits) {
        int id = bits.readNumber(pictures.length - 1);
        int sequence = bits.readNumber(sequences.length - 1);
        bits.skip(1);
        boolean bottomOrder = bits.readFlag();
        // Not known if there are groups of slices
        int references = 2;
        boolean redundant = true;
        if (bits.readNumber(7) == 0) {
            references = bits.readNumber(31) + 1;
            bits.skipNumbers(1);
            bits.skip(3);
            bits.skipNumbers(3);
            bits.skip(2);
            redundant = bits.readFlag();
        }
        pictures[id] = new Picture(sequence, bottomOrder, references, redundant);
    }
}
