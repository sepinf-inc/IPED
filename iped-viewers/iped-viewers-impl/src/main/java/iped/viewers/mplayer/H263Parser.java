package iped.viewers.mplayer;

/**
 * Finds the frames of a raw H.263 stream. Each frame tells how much later than
 * the last one it is shown.
 */
final class H263Parser extends RawVideoParser {

    private static final int[][] SIZES = { null, { 128, 96 }, { 176, 144 }, { 352, 288 }, { 704, 576 },
            { 1408, 1152 } };
    private static final int EXTENDED = 7;

    private boolean frame;
    private boolean wrong;
    private boolean key;
    private int time;

    H263Parser() {
        setRate(30000, 1001);
    }

    @Override
    String getCodec() {
        return "h263";
    }

    @Override
    RawVideoParser create() {
        return new H263Parser();
    }

    @Override
    boolean isRight() {
        return frame && !wrong;
    }

    /**
     * 22 bits: 0000 0000 0000 0000 1000 00.
     */
    @Override
    int findCode(byte[] block, int from, int to) {
        int i = from + 2;
        while (i < to) {
            int b = block[i];
            if (b == 0) {
                i++;
            } else if ((b & 0xFC) == 0x80 && block[i - 1] == 0 && block[i - 2] == 0) {
                return i - 2;
            } else {
                i += 3;
            }
        }
        return -1;
    }

    @Override
    void onCode(byte[] block, int code, int to, long position) {
        if (code + 8 > to) {
            return;
        }
        int number = (block[code + 2] & 3) << 6 | (block[code + 3] & 0xFF) >> 2;
        int format = block[code + 4] >> 2 & 7;
        if ((block[code + 3] & 3) != 2 || format == 0 || format == 6) {
            // Not a picture
            wrong |= !frame;
            return;
        }
        if (frame) {
            int after = number - time & 0xFF;
            next(position, key, after == 0 ? frameTime : after * frameTime, count);
        } else {
            begin(position);
            frame = true;
            if (format < SIZES.length) {
                width = SIZES[format][0];
                height = SIZES[format][1];
            }
        }
        time = number;
        if (format == EXTENDED) {
            BitReader bits = new BitReader(block, code + 4, to, false);
            bits.skip(6);
            if (bits.read(3) == 1) {
                bits.skip(18);
            }
            key = bits.read(3) == 0;
        } else {
            key = (block[code + 4] & 2) == 0;
        }
    }

    @Override
    void end(long position) {
        if (frame) {
            finish(position, key, 0, count);
        }
    }
}
