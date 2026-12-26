package iped.viewers.mplayer;

/**
 * Finds the frames of a raw MPEG-1 or MPEG-2 video stream. The two fields of a
 * frame are kept together, and frames shown for three fields are.
 */
final class MpegVideoParser extends RawVideoParser {

    private static final int PICTURE = 0x00;
    private static final int LAST_SLICE = 0xAF;
    private static final int SEQUENCE = 0xB3;
    private static final int EXTENSION = 0xB5;
    private static final int GROUP = 0xB8;

    private static final int SEQUENCE_EXTENSION = 1;
    private static final int PICTURE_EXTENSION = 8;

    private static final int[][] RATES = { null, { 24000, 1001 }, { 24, 1 }, { 25, 1 }, { 30000, 1001 }, { 30, 1 },
            { 50, 1 }, { 60000, 1001 }, { 60, 1 } };

    private static final int WHOLE_FRAME = 3;

    private boolean mpeg2;
    private boolean sequence;
    private boolean right;
    private boolean progressive;
    private int rate;

    // If the slices of a picture are being read, or were, and nothing after them
    private boolean picture;
    // Header of a picture whose slices did not come yet, and where it begins, or -1
    private long pending = -1;
    private boolean header;
    private int newOrder;
    private int newStructure;
    private boolean newKey;
    private boolean newRepeat;

    // Of the frame being read
    private boolean key;
    private int order;
    private int structure;
    private boolean repeat;
    private boolean secondField;

    @Override
    String getCodec() {
        return mpeg2 ? "mpg2" : "mpg1";
    }

    @Override
    RawVideoParser create() {
        return new MpegVideoParser();
    }

    @Override
    boolean isRight() {
        return right;
    }

    @Override
    void onCode(byte[] block, int code, int to, long position) {
        int type = block[code + 3] & 0xFF;
        if (code + 12 > to || !sequence && type != SEQUENCE) {
            return;
        }
        int at = code + 4;
        if (type == PICTURE) {
            onHeader(position);
            header = true;
            newOrder = (block[at] & 0xFF) << 2 | (block[at + 1] & 0xFF) >> 6;
            newKey = (block[at + 1] >> 3 & 7) == 1;
            newStructure = WHOLE_FRAME;
            newRepeat = false;
        } else if (type <= LAST_SLICE) {
            if (header) {
                onPicture(position);
            }
        } else if (type == SEQUENCE) {
            onHeader(position);
            onSequence(block, at);
        } else if (type == GROUP) {
            onHeader(position);
        } else if (type == EXTENSION && (block[at] & 0xFF) >> 4 == SEQUENCE_EXTENSION && !picture) {
            mpeg2 = true;
            progressive = (block[at + 1] & 8) != 0;
            width |= (block[at + 1] & 1) << 13 | (block[at + 2] & 0x80) << 5;
            height |= (block[at + 2] & 0x60) << 7;
            int more = block[at + 5];
            int[] usual = RATES[rate];
            setTimes((long) usual[0] * ((more >> 5 & 3) + 1), (long) usual[1] * ((more & 31) + 1));
        } else if (type == EXTENSION && (block[at] & 0xFF) >> 4 == PICTURE_EXTENSION && header) {
            int found = block[at + 2] & 3;
            newStructure = found == 0 ? WHOLE_FRAME : found;
            newRepeat = (block[at + 3] & 2) != 0;
        }
    }

    /**
     * Something that is before the slices of a picture.
     */
    private void onHeader(long position) {
        begin(position);
        if (pending < 0) {
            pending = position;
        }
    }

    private void onSequence(byte[] block, int at) {
        int found = block[at + 3] & 15;
        int w = (block[at] & 0xFF) << 4 | (block[at + 1] & 0xF0) >> 4;
        int h = (block[at + 1] & 15) << 8 | block[at + 2] & 0xFF;
        if (sequence || found == 0 || found >= RATES.length || w == 0 || h == 0 || (block[at + 6] & 0x20) == 0) {
            return;
        }
        sequence = true;
        rate = found;
        width = w;
        height = h;
        setTimes(RATES[rate][0], RATES[rate][1]);
    }

    /**
     * The unit of time is that of a field, as some frames are shown for three.
     */
    private void setTimes(long frames, long seconds) {
        setRate(frames, seconds);
        timeScale *= 2;
        frameTime *= 2;
    }

    private void onPicture(long position) {
        long begin = pending >= 0 ? pending : position;
        pending = -1;
        header = false;
        if (picture && !secondField && newStructure != WHOLE_FRAME && structure != WHOLE_FRAME
                && newStructure != structure && newOrder == order) {
            secondField = true;
            return;
        }
        if (picture) {
            next(begin, key, getTime(), order);
        }
        // The first one after a header is a key frame
        right |= newKey;
        picture = true;
        secondField = false;
        key = newKey;
        order = newOrder;
        structure = newStructure;
        repeat = newRepeat;
    }

    private int getTime() {
        return repeat && !progressive && structure == WHOLE_FRAME ? frameTime + frameTime / 2 : 0;
    }

    @Override
    void end(long position) {
        if (picture) {
            finish(position, key, getTime(), order);
        }
    }
}
