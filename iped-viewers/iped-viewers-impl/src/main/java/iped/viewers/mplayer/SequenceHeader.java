package iped.viewers.mplayer;

import java.util.Set;

/**
 * What the header of a sequence of pictures of H.264 tells (its "sequence
 * parameter set").
 */
final class SequenceHeader {

    /**
     * Most frames that a decoder can hold.
     */
    static final int MAX_HELD = 16;

    /**
     * Profiles that tell the format of the colors.
     */
    private static final Set<Integer> WITH_FORMAT = Set.of(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134,
            135);

    // To read the headers of the pictures
    boolean separatePlanes;
    int numberBits;
    boolean framesOnly;

    // Frames that the decoder must hold. If it is not told, it finds it by itself,
    // but leaves out some of the first frames until it does
    int heldFrames;

    private SequenceHeader() {
    }

    static boolean isAvcProfile(int profile) {
        return profile == 66 || profile == 77 || profile == 88 || WITH_FORMAT.contains(profile);
    }

    /**
     * Reads it, after its first byte.
     */
    static SequenceHeader readAvc(BitReader bits) {
        SequenceHeader s = new SequenceHeader();
        int profile = bits.read(8);
        bits.skip(16);
        bits.skipNumbers(1);
        if (WITH_FORMAT.contains(profile)) {
            int format = bits.readNumber(3);
            s.separatePlanes = format == 3 && bits.readFlag();
            bits.skipNumbers(2);
            bits.skip(1);
            if (bits.readFlag()) {
                for (int i = 0; i < (format == 3 ? 12 : 8); i++) {
                    if (bits.readFlag()) {
                        skipScaling(bits, i < 6 ? 16 : 64);
                    }
                }
            }
        }
        s.numberBits = bits.readNumber(12) + 4;
        // The order of the pictures
        int order = bits.readNumber(2);
        if (order == 0) {
            bits.skipNumbers(1);
        } else if (order == 1) {
            bits.skip(1);
            bits.skipNumbers(2);
            bits.skipNumbers(bits.readNumber(255));
        }
        bits.skipNumbers(1);
        bits.skip(1);
        // Their size, and the parts that are not shown
        bits.skipNumbers(2);
        s.framesOnly = bits.readFlag();
        bits.skip(s.framesOnly ? 1 : 2);
        if (bits.readFlag()) {
            bits.skipNumbers(4);
        }
        try {
            s.readUse(bits);
        } catch (IndexOutOfBoundsException e) {
            // What was read before is enough to decode it
        }
        return s;
    }

    /**
     * Reads the information about the use of the video.
     */
    private void readUse(BitReader bits) {
        if (!bits.readFlag()) {
            return;
        }
        // Shape of the points
        if (bits.readFlag() && bits.read(8) == 255) {
            bits.skip(32);
        }
        // Overscan
        if (bits.readFlag()) {
            bits.skip(1);
        }
        // Format, range and colors
        if (bits.readFlag()) {
            bits.skip(4);
            bits.skip(bits.readFlag() ? 24 : 0);
        }
        // Position of the colors, and the frames per second
        if (bits.readFlag()) {
            bits.skipNumbers(2);
        }
        if (bits.readFlag()) {
            bits.skip(65);
        }
        boolean buffers = false;
        for (int i = 0; i < 2; i++) {
            if (bits.readFlag()) {
                buffers = true;
                skipBuffers(bits);
            }
        }
        bits.skip(buffers ? 2 : 1);
        if (bits.readFlag()) {
            bits.skip(1);
            bits.skipNumbers(4);
            heldFrames = bits.readNumber(MAX_HELD);
        }
    }

    /**
     * Skips what it tells about the buffers of a decoder.
     */
    private static void skipBuffers(BitReader bits) {
        int count = bits.readNumber(31) + 1;
        bits.skip(8);
        for (int i = 0; i < count; i++) {
            bits.skipNumbers(2);
            bits.skip(1);
        }
        bits.skip(20);
    }

    private static void skipScaling(BitReader bits, int size) {
        int last = 8;
        int next = 8;
        for (int i = 0; i < size && next != 0; i++) {
            next = last + bits.readSigned() & 0xFF;
            last = next;
        }
    }
}
