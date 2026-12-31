package iped.viewers.mplayer;

/**
 * Finds the frames of a raw HEVC (H.265) stream (annex B of the standard), as
 * newer video recorders export.
 */
final class HevcParser extends RawVideoParser {

    private static final int FIRST_KEY = 16;
    private static final int FIRST_IDR = 19;
    private static final int LAST_IDR = 20;
    private static final int LAST_KEY = 23;
    private static final int VIDEO = 32;
    private static final int SEQUENCE = 33;
    private static final int PICTURE = 34;
    private static final int DELIMITER = 35;
    private static final int PREFIX_SEI = 39;

    private record Picture(int sequence, boolean outputFlag, int extraBits) {
    }

    private final SequenceHeader[] sequences = new SequenceHeader[16];
    private final Picture[] pictures = new Picture[64];

    // If a picture is being read
    private boolean picture;
    // Where the headers of the next picture begin, or -1
    private long pending = -1;
    private boolean key;
    private long order;

    // To find the order of the pictures
    private int previousHigh;
    private int previousLow;

    @Override
    String getCodec() {
        return "hev1";
    }

    @Override
    RawVideoParser create() {
        return new HevcParser();
    }

    @Override
    boolean isRight() {
        return picture;
    }

    @Override
    void onCode(byte[] block, int code, int to, long position) {
        if (code + 5 >= to) {
            return;
        }
        int first = block[code + 3] & 0xFF;
        int second = block[code + 4] & 0xFF;
        int type = first >> 1;
        int layer = (first & 1) << 5 | second >> 3;
        if (type >= 64 || layer != 0 || (second & 7) == 0) {
            // Not of the base layer, or damaged
            return;
        }
        // What is always there, so that the frames found do not depend on the blocks
        BitReader bits = new BitReader(block, code + 5, Math.min(to, code + LOOK_AHEAD), true);
        if (type < VIDEO) {
            // Pictures: the first bit tells their first slice
            if (block[code + 5] < 0 && (type < 10 || type >= FIRST_KEY && type <= LAST_KEY)) {
                onPicture(bits, type, second & 7, position);
            }
            return;
        }
        if (type <= DELIMITER || type == PREFIX_SEI || type >= 41 && type <= 44 || type >= 48 && type <= 55) {
            if (!picture) {
                begin(position);
            } else if (pending < 0) {
                pending = position;
            }
        }
        if (type == SEQUENCE) {
            SequenceHeader sequence = SequenceHeader.readHevc(bits);
            sequences[sequence.id] = sequence;
            if (!picture) {
                setSequence(sequence);
            }
        } else if (type == PICTURE) {
            int id = bits.readNumber(pictures.length - 1);
            int sequence = bits.readNumber(sequences.length - 1);
            bits.skip(1);
            pictures[id] = new Picture(sequence, bits.readFlag(), bits.read(3));
        }
    }

    private void onPicture(BitReader bits, int type, int layer, long position) {
        bits.skip(1);
        boolean isKey = type >= FIRST_KEY;
        if (isKey) {
            bits.skip(1);
        }
        Picture header = pictures[bits.readNumber(pictures.length - 1)];
        SequenceHeader sequence = header == null ? null : sequences[header.sequence];
        if (sequence == null) {
            if (!picture) {
                // Of a stream that was cut before its headers: it can't be decoded
                forget();
            }
            return;
        }
        boolean first = type >= FIRST_IDR && type <= LAST_IDR;
        int low = 0;
        if (!first) {
            bits.skip(header.extraBits);
            // Type of the slice
            bits.readNumber(2);
            if (header.outputFlag) {
                bits.skip(1);
            }
            if (sequence.separatePlanes) {
                bits.skip(2);
            }
            low = bits.read(sequence.orderBits);
        }
        if (!picture) {
            begin(position);
            picture = true;
        } else {
            next(pending >= 0 ? pending : position, key, 0, order);
        }
        pending = -1;
        key = isKey;
        order = 0;
        if (first) {
            previousHigh = 0;
            previousLow = 0;
            return;
        }
        // 8.3.1 of the standard
        int size = 1 << sequence.orderBits;
        int high = previousHigh;
        if (type < FIRST_IDR && isKey && type != 21) {
            // Broken link: nothing before it counts
            high = 0;
        } else if (low < previousLow && previousLow - low >= size / 2) {
            high += size;
        } else if (low > previousLow && low - previousLow > size / 2) {
            high -= size;
        }
        // Not the pictures of higher layers, nor those that can be left out
        if (layer == 1 && (isKey || type < 6 && type % 2 == 1)) {
            previousHigh = high;
            previousLow = low;
        }
        order = high + low;
    }

    @Override
    void end(long position) {
        if (picture) {
            finish(position, key, 0, order);
        }
    }
}
