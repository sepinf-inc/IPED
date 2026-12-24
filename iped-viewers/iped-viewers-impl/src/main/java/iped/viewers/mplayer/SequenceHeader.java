package iped.viewers.mplayer;

import java.util.Set;

/**
 * What the header of a sequence of pictures of H.264 or H.265 tells (its
 * "sequence parameter set").
 */
final class SequenceHeader {

    /**
     * Most frames that a decoder can hold.
     */
    static final int MAX_HELD = 16;

    /**
     * Profiles of H.264 that tell the format of the colors.
     */
    private static final Set<Integer> WITH_FORMAT = Set.of(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134,
            135);

    // To read the headers of the pictures of H.264
    boolean separatePlanes;
    int numberBits;
    boolean framesOnly;

    // About the use of the video
    VideoColors colors = VideoColors.UNKNOWN;
    // Frames that the decoder of H.264 must hold. If it is not told, it finds it by
    // itself, but leaves out some of the first frames until it does
    int heldFrames;

    private SequenceHeader() {
    }

    static boolean isAvcProfile(int profile) {
        return profile == 66 || profile == 77 || profile == 88 || WITH_FORMAT.contains(profile);
    }

    /**
     * Reads that of H.264, after its first byte.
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
            s.readUse(bits, true);
        } catch (IndexOutOfBoundsException e) {
            // What was read before is enough to decode it
        }
        return s;
    }

    /**
     * Reads that of H.265, after its first two bytes.
     */
    static SequenceHeader readHevc(BitReader bits) {
        SequenceHeader s = new SequenceHeader();
        bits.skip(4);
        int layers = bits.read(3);
        bits.skip(1);
        // Profile and level, also of each layer
        bits.skip(96);
        int skipped = 0;
        for (int i = 0; i < layers; i++) {
            skipped += (bits.readFlag() ? 88 : 0) + (bits.readFlag() ? 8 : 0);
        }
        bits.skip((layers > 0 ? 2 * (8 - layers) : 0) + skipped);
        bits.skipNumbers(1);
        if (bits.readNumber(3) == 3) {
            bits.skip(1);
        }
        // The size of the pictures, and the parts that are not shown
        bits.skipNumbers(2);
        if (bits.readFlag()) {
            bits.skipNumbers(4);
        }
        bits.skipNumbers(2);
        int orderBits = bits.readNumber(12) + 4;
        try {
            bits.skipNumbers(3 * (bits.readFlag() ? layers + 1 : 1));
            bits.skipNumbers(6);
            if (bits.readFlag() && bits.readFlag()) {
                skipScaling(bits);
            }
            bits.skip(2);
            if (bits.readFlag()) {
                bits.skip(8);
                bits.skipNumbers(2);
                bits.skip(1);
            }
            skipReferences(bits);
            if (bits.readFlag()) {
                bits.skip(bits.readNumber(32) * (orderBits + 1));
            }
            bits.skip(2);
            s.readUse(bits, false);
        } catch (IndexOutOfBoundsException e) {
            // What was read before is enough to decode it
        }
        return s;
    }

    /**
     * Reads the information about the use of the video.
     */
    private void readUse(BitReader bits, boolean avc) {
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
        if (bits.readFlag()) {
            colors = readColors(bits);
        }
        if (!avc) {
            return;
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
     * Reads the type of the signal, which is the same in MPEG-4: its format, range,
     * and colors.
     */
    static VideoColors readColors(BitReader bits) {
        bits.skip(3);
        int range = bits.read(1);
        if (!bits.readFlag()) {
            return new VideoColors(VideoColors.UNSPECIFIED, VideoColors.UNSPECIFIED, VideoColors.UNSPECIFIED, range);
        }
        return new VideoColors(bits.read(8), bits.read(8), bits.read(8), range);
    }

    /**
     * Skips what a sequence of H.264 tells about the buffers of a decoder.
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

    private static void skipScaling(BitReader bits) {
        for (int size = 0; size < 4; size++) {
            for (int matrix = 0; matrix < 6; matrix += size == 3 ? 3 : 1) {
                bits.skipNumbers(bits.readFlag() ? Math.min(64, 1 << 4 + 2 * size) + (size > 1 ? 1 : 0) : 1);
            }
        }
    }

    /**
     * Skips the sets of short-term reference pictures.
     */
    private static void skipReferences(BitReader bits) {
        int sets = bits.readNumber(64);
        int pictures = 0;
        for (int set = 0; set < sets; set++) {
            if (set > 0 && bits.readFlag()) {
                // Told by the differences to the one before it
                bits.skip(1);
                bits.skipNumbers(1);
                int before = pictures;
                pictures = 0;
                for (int i = 0; i <= before; i++) {
                    // Used by the current picture, or by the next ones
                    if (bits.readFlag() || bits.readFlag()) {
                        pictures++;
                    }
                }
            } else {
                pictures = bits.readNumber(MAX_HELD) + bits.readNumber(MAX_HELD);
                for (int i = 0; i < pictures; i++) {
                    bits.skipNumbers(1);
                    bits.skip(1);
                }
            }
        }
    }
}
