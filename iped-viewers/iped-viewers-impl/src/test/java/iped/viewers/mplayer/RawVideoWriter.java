package iped.viewers.mplayer;

import java.io.ByteArrayOutputStream;

/**
 * Writes raw video streams for the tests, with just the headers that are read,
 * and other bytes in the place of the pictures.
 */
final class RawVideoWriter {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    /**
     * The bits of a header.
     */
    static final class BitWriter {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private int current;
        private int used;

        BitWriter bits(long value, int n) {
            for (int i = n - 1; i >= 0; i--) {
                current = current << 1 | (int) (value >> i & 1);
                if (++used == 8) {
                    bytes.write(current);
                    current = 0;
                    used = 0;
                }
            }
            return this;
        }

        BitWriter flag(boolean value) {
            return bits(value ? 1 : 0, 1);
        }

        /**
         * Exponential Golomb codes.
         */
        BitWriter golomb(int... values) {
            for (int value : values) {
                int n = 32 - Integer.numberOfLeadingZeros(value + 1);
                bits(0, n - 1).bits(value + 1L, n);
            }
            return this;
        }

        /**
         * @return the bytes, the last one filled with ones, never zeros.
         */
        byte[] toBytes() {
            while (used > 0) {
                bits(1, 1);
            }
            return bytes.toByteArray();
        }
    }

    static BitWriter bits() {
        return new BitWriter();
    }

    long position() {
        return out.size();
    }

    byte[] toBytes() {
        return out.toByteArray();
    }

    RawVideoWriter raw(int... bytes) {
        for (int b : bytes) {
            out.write(b);
        }
        return this;
    }

    /**
     * A start code, its type, a header and more bytes.
     */
    RawVideoWriter code(int type, BitWriter header, int more) {
        raw(0, 0, 1, type);
        return write(header, false, more);
    }

    private RawVideoWriter write(BitWriter header, boolean escaped, int more) {
        int zeros = 0;
        for (byte b : header.toBytes()) {
            if (escaped && zeros >= 2 && (b & 0xFC) == 0) {
                out.write(3);
                zeros = 0;
            }
            out.write(b);
            zeros = b == 0 ? zeros + 1 : 0;
        }
        for (int i = 0; i < more; i++) {
            out.write(0x55 + i % 100);
        }
        return this;
    }

    // H.264

    /**
     * Header of the sequence: 320x240, or 320x480 if it has fields, 4 bits for the
     * number and the order of the frames, and 30000/1001 frames per second.
     */
    RawVideoWriter h264Sequence(int orderType, boolean fields, int references) {
        BitWriter b = bits().bits(66, 8).bits(0, 8).bits(30, 8).golomb(0, 0, orderType);
        if (orderType == 0) {
            b.golomb(0);
        }
        b.golomb(references).flag(false).golomb(19, 14).flag(!fields);
        if (fields) {
            b.flag(false);
        }
        b.flag(true).flag(false);
        // The information about its use
        b.flag(true).flag(false).flag(false).flag(false).flag(false).flag(true).bits(1001, 32).bits(60000, 32)
                .flag(true);
        raw(0, 0, 0, 1, 0x67);
        return write(b, true, 0);
    }

    RawVideoWriter h264Picture(int references) {
        BitWriter b = bits().golomb(0, 0).bits(0, 2).golomb(0, references - 1, 0).bits(0, 3).golomb(0, 0, 0)
                .bits(0, 3);
        raw(0, 0, 0, 1, 0x68);
        return write(b, true, 0);
    }

    /**
     * @param type
     *            5 for a key frame, 1 for others.
     * @param sliceType
     *            0 for P, 1 for B, 2 for I.
     * @param field
     *            0 if there are just frames, 1 for a frame, 2 and 3 for its fields.
     * @param order
     *            -1 if it is not told.
     */
    RawVideoWriter h264Slice(int type, int reference, int block, int sliceType, int number, int field, int order,
            int size) {
        BitWriter b = bits().golomb(block, sliceType, 0).bits(number, 4);
        if (field > 0) {
            b.flag(field > 1);
            if (field > 1) {
                b.flag(field == 3);
            }
        }
        if (type == 5) {
            b.golomb(0);
        }
        if (order >= 0) {
            b.bits(order, 4);
        }
        raw(0, 0, 1, reference << 5 | type);
        return write(b, true, size);
    }

    /**
     * Key frames of 300 bytes with some frames of 100 after each one, all shown in
     * the order of the stream, at 30000/1001 per second.
     */
    static byte[] h264(int keys, int others) {
        RawVideoWriter w = new RawVideoWriter();
        for (int k = 0; k < keys; k++) {
            w.h264Sequence(2, false, 1).h264Picture(1).h264Slice(5, 3, 0, 2, 0, 0, -1, 300);
            for (int i = 1; i <= others; i++) {
                w.h264Slice(1, 2, 0, 0, i & 15, 0, -1, 100);
            }
        }
        return w.toBytes();
    }

    // HEVC

    /**
     * Header of the sequence: 640x360, 8 bits for the order of the frames, and 50
     * frames per second.
     */
    RawVideoWriter hevcSequence() {
        BitWriter b = bits().bits(0, 4).bits(0, 3).flag(true).bits(0x0160000000L, 48).bits(0x5D, 48);
        b.golomb(0, 1, 640, 368).flag(true).golomb(0, 0, 0, 4).golomb(0, 0, 4).flag(true).golomb(4, 2, 0);
        b.golomb(0, 3, 0, 3, 0, 0).flag(false).bits(3, 2).flag(false);
        // Sets of reference pictures: one, and another one coded from it
        b.golomb(2).golomb(1, 1).golomb(0).flag(true).golomb(0).flag(true);
        b.flag(true).flag(false).golomb(0).flag(true).flag(true).flag(true);
        b.flag(false).bits(3, 2).flag(true);
        // The information about its use
        b.flag(true).bits(1, 8).flag(false).flag(true).bits(0xB, 4).flag(true).bits(0x010101, 24).flag(false).bits(0, 3)
                .flag(false).flag(true).bits(1, 32).bits(50, 32);
        raw(0, 0, 0, 1, 33 << 1, 1);
        return write(b, true, 0);
    }

    RawVideoWriter hevcPicture() {
        raw(0, 0, 0, 1, 34 << 1, 1);
        return write(bits().golomb(0, 0).flag(false).flag(false).bits(0, 3).bits(7, 3), true, 0);
    }

    /**
     * @param type
     *            19 for a key frame, 1 for those that others need, 0 for the others.
     */
    RawVideoWriter hevcSlice(int type, boolean first, int order, int size) {
        BitWriter b = bits().flag(first);
        if (type >= 16) {
            b.flag(false);
        }
        b.golomb(0);
        if (!first) {
            b.bits(5, 6);
        }
        b.golomb(type >= 16 ? 2 : 0);
        if (type != 19) {
            b.bits(order, 8);
        }
        raw(0, 0, 1, type << 1, 1);
        return write(b, true, size);
    }

    // MPEG-1 and MPEG-2

    /**
     * Header of the sequence: 720x576.
     */
    RawVideoWriter mpegSequence(int rate, boolean mpeg2, boolean progressive) {
        code(0xB3, bits().bits(720, 12).bits(576, 12).bits(2, 4).bits(rate, 4).bits(5000, 18).bits(1, 1).bits(112, 10)
                .bits(0, 3), 0);
        if (mpeg2) {
            code(0xB5, bits().bits(1, 4).bits(0x48, 8).flag(progressive).bits(1, 2).bits(0, 4).bits(0, 12).bits(1, 1)
                    .bits(0, 8).bits(0, 1).bits(0, 7), 0);
        }
        return this;
    }

    RawVideoWriter mpegGroup() {
        return code(0xB8, bits().bits(0x80000, 27).bits(0, 5), 0);
    }

    /**
     * @param type
     *            1 for I, 2 for P, 3 for B.
     * @param structure
     *            0 for MPEG-1, 1 and 2 for the fields, 3 for a frame.
     */
    RawVideoWriter mpegPicture(int type, int order, int structure, boolean repeat, int size) {
        code(0, bits().bits(order, 10).bits(type, 3).bits(0xFFFF, 16).bits(0, 3).bits(0xFFFFFF, 24), 0);
        if (structure > 0) {
            code(0xB5, bits().bits(8, 4).bits(0xFFFF, 16).bits(0, 2).bits(structure, 2).bits(0, 6).flag(repeat).flag(true)
                    .bits(0, 8), 0);
        }
        code(1, bits().bits(1, 5), size / 2);
        return code(2, bits().bits(1, 5), size / 2);
    }

    // MPEG-4

    /**
     * Header of the layer: 352x288.
     */
    RawVideoWriter mpeg4Layer(int resolution, int shape) {
        code(0xB0, bits().bits(1, 8), 0);
        code(0xB5, bits().bits(9, 8), 0);
        code(0, bits(), 0);
        return code(0x20, bits().bits(1, 9).flag(false).bits(1, 4).flag(false).bits(shape, 2).flag(true)
                .bits(resolution, 16).flag(true).flag(false).flag(true).bits(352, 13).flag(true).bits(288, 13).flag(true), 0);
    }

    /**
     * @param type
     *            0 for I, 1 for P, 2 for B.
     * @param seconds
     *            passed since the last frame that is not B.
     */
    RawVideoWriter mpeg4Frame(int type, int seconds, int time, int timeBits, int size) {
        return code(0xB6, bits().bits(type, 2).bits((1L << seconds) - 1, seconds).flag(false).flag(true)
                .bits(time, timeBits).flag(true).flag(true), size);
    }

    // H.263

    /**
     * A frame of 176x144.
     */
    RawVideoWriter h263Frame(boolean key, int time, int size) {
        raw(0, 0);
        return write(bits().bits(0x20, 6).bits(time, 8).bits(2, 2).bits(0, 3).bits(2, 3).flag(!key).bits(0, 4).bits(8, 5),
                false, size);
    }
}
