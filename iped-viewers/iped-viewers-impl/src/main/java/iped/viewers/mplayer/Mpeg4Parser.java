package iped.viewers.mplayer;

/**
 * Finds the frames of a raw MPEG-4 (part 2) video stream, as some cameras and
 * video recorders export. Each frame tells when it is shown.
 */
final class Mpeg4Parser extends RawVideoParser {

    private static final int LAST_LAYER = 0x2F;
    private static final int FIRST_LAYER = 0x20;
    private static final int VISUAL_SEQUENCE = 0xB0;
    private static final int GROUP = 0xB3;
    private static final int VISUAL_OBJECT = 0xB5;
    private static final int FRAME = 0xB6;

    private static final int KEY_FRAME = 0;
    private static final int BIDIRECTIONAL = 2;

    /**
     * Shape of the pictures. FFmpeg does not decode others.
     */
    private static final int RECTANGULAR = 0;
    private static final int EXTENDED_ASPECT = 15;

    // Units of time in a second, 0 until the header is found
    private int resolution;
    private int timeBits;

    // If there are codes of other formats
    private boolean other;
    private boolean frame;
    // Where the headers of the next frame begin, or -1
    private long pending = -1;
    private boolean key;
    private long order;

    // Seconds of the last frames that are not bidirectional
    private long seconds;
    private long lastSeconds;

    @Override
    String getCodec() {
        return "mp4v";
    }

    @Override
    RawVideoParser create() {
        return new Mpeg4Parser();
    }

    @Override
    boolean isRight() {
        return resolution > 0 && frame && !other;
    }

    @Override
    boolean isTimed() {
        return true;
    }

    @Override
    void onCode(byte[] block, int code, int to, long position) {
        int type = block[code + 3] & 0xFF;
        int from = code + 4;
        other |= type > LAST_LAYER && type < VISUAL_SEQUENCE;
        if (type == FRAME) {
            onFrame(new BitReader(block, from, to, false), position);
        } else if (type <= LAST_LAYER || type == VISUAL_SEQUENCE || type == GROUP || type == VISUAL_OBJECT) {
            begin(position);
            if (pending < 0) {
                pending = position;
            }
            // It has just a byte. That of the Chinese AVS standard has the same code
            other |= type == VISUAL_SEQUENCE && !frame && resolution == 0 && from + 4 <= to
                    && (block[from + 1] != 0 || block[from + 2] != 0);
            if (type >= FIRST_LAYER && type <= LAST_LAYER && resolution == 0) {
                onLayer(new BitReader(block, from, to, false));
            }
        }
    }

    private void onLayer(BitReader bits) {
        bits.skip(9);
        if (bits.readFlag()) {
            bits.skip(7);
        }
        if (bits.read(4) == EXTENDED_ASPECT) {
            bits.skip(16);
        }
        if (bits.readFlag()) {
            bits.skip(3);
            if (bits.readFlag()) {
                bits.skip(79);
            }
        }
        int shape = bits.read(2);
        // Before each field there is a bit that is always 1, but some encoders forget
        // it
        bits.skip(1);
        int units = bits.read(16);
        bits.skip(1);
        int n = Math.max(1, 32 - Integer.numberOfLeadingZeros(units - 1));
        int fixed = bits.readFlag() ? bits.read(n) : 0;
        bits.skip(1);
        width = bits.read(13);
        bits.skip(1);
        height = bits.read(13);
        if (shape != RECTANGULAR || units == 0 || width == 0 || height == 0) {
            // Another kind of MPEG-4
            return;
        }
        resolution = units;
        timeBits = n;
        timeScale = units;
        // Without a fixed rate, the times of the frames tell it
        frameTime = fixed > 0 ? fixed : Math.max(1, units / 25);
    }

    private void onFrame(BitReader bits, long position) {
        if (resolution == 0) {
            forget();
            pending = -1;
            return;
        }
        int type = bits.read(2);
        int more = 0;
        while (bits.readFlag() && more < 3600) {
            more++;
        }
        bits.skip(1);
        long part = bits.read(timeBits);
        long time;
        if (type == BIDIRECTIONAL) {
            time = (lastSeconds + more) * resolution + part;
        } else {
            lastSeconds = seconds;
            seconds += more;
            time = seconds * resolution + part;
        }
        if (frame) {
            next(pending >= 0 ? pending : position, key, 0, order);
        } else {
            begin(position);
            frame = true;
        }
        pending = -1;
        key = type == KEY_FRAME;
        order = time;
    }

    @Override
    void end(long position) {
        if (frame) {
            finish(position, key, 0, order);
        }
    }
}
