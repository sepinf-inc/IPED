package iped.viewers.mplayer;

/**
 * Reads the numbers in the header of a video, which do not begin at whole bytes.
 * An {@link IndexOutOfBoundsException} tells that there is no more of it, or
 * that a number can't be right: it is cut or damaged.
 */
final class BitReader {

    private final byte[] bytes;
    private final int end;
    private final boolean escaped;
    private int next;
    private int zeros;
    private int current;
    private int left;

    /**
     * @param escaped
     *            if a byte 3 after two zeros is not part of the header, as in H.264
     *            and H.265: it is there so that nothing is taken as a start code.
     */
    BitReader(byte[] bytes, int start, int end, boolean escaped) {
        this.bytes = bytes;
        this.end = end;
        this.escaped = escaped;
        next = start;
    }

    /**
     * @param bits
     *            up to 32.
     */
    int read(int bits) {
        int value = 0;
        for (int i = 0; i < bits; i++) {
            if (left == 0) {
                if (escaped && zeros >= 2 && next < end && bytes[next] == 3) {
                    next++;
                    zeros = 0;
                }
                if (next >= end) {
                    throw new IndexOutOfBoundsException();
                }
                current = bytes[next++];
                zeros = current == 0 ? zeros + 1 : 0;
                left = 8;
            }
            value = value << 1 | current >> --left & 1;
        }
        return value;
    }

    /**
     * Reads a number of 32 bits without sign.
     */
    long readLong() {
        return read(32) & 0xFFFFFFFFL;
    }

    boolean readFlag() {
        return read(1) != 0;
    }

    void skip(int bits) {
        for (int i = 0; i < bits; i++) {
            read(1);
        }
    }

    /**
     * Reads a number of variable length (Exp-Golomb), without sign.
     */
    private long readNumber() {
        int length = 0;
        while (!readFlag()) {
            if (++length > 31) {
                throw new IndexOutOfBoundsException();
            }
        }
        return (1L << length) - 1 + read(length);
    }

    /**
     * Reads a number of variable length, without sign.
     *
     * @param most
     *            what it can't be more than in a valid header.
     */
    int readNumber(int most) {
        long number = readNumber();
        if (number > most) {
            throw new IndexOutOfBoundsException();
        }
        return (int) number;
    }

    /**
     * Reads a number of variable length, with sign.
     */
    int readSigned() {
        long number = readNumber();
        return (int) (number % 2 == 0 ? -number / 2 : (number + 1) / 2);
    }

    void skipNumbers(int count) {
        for (int i = 0; i < count; i++) {
            readNumber();
        }
    }
}
