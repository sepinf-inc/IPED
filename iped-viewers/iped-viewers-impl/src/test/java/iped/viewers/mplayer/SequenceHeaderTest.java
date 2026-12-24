package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.HexFormat;

import org.junit.Test;

/**
 * With headers of real videos, but for what they do not have. What they have was
 * told by FFmpeg.
 */
public class SequenceHeaderTest {

    private static SequenceHeader avc(String hex) {
        byte[] b = HexFormat.of().parseHex(hex);
        return SequenceHeader.readAvc(new BitReader(b, 1, b.length));
    }

    @Test
    public void testAvc() {
        // Of an Ambarella processor
        SequenceHeader s = avc("274d00289a6280a00b76022000007d20003a981d0c002dc8000337ff77971a18005b9000066ffeef2e1f08"
                + "8451e00000");
        assertEquals(1, s.heldFrames);
        assertTrue(s.framesOnly);
        assertEquals(9, s.numberBits);
        // Of a camera, without the frames held
        s = avc("27640029ac1b2b01e0089f97016e020202040000");
        assertEquals(0, s.heldFrames);
        // Of x264
        s = avc("6764001eacd940a02ff9701100001c5800069e560f162d96");
        assertEquals(2, s.heldFrames);
    }

    /**
     * What no header of the others has: matrices, colors of planes of their own,
     * times by differences, parts not shown and fields.
     */
    @Test
    public void testAvcWithAll() {
        RawVideoWriter.BitWriter b = RawVideoWriter.bits().bits(244, 8).bits(0, 8).bits(41, 8).golomb(5, 3);
        b.flag(true).golomb(2, 2).flag(false).flag(true);
        // Matrices: of 16 numbers, one that ends after the second one, the usual ones,
        // and of 64
        b.flag(true).golomb(new int[16]).flag(true).golomb(1).golomb(18).flag(false).flag(false).flag(false)
                .flag(false);
        b.flag(true).golomb(new int[64]).flag(false).flag(false).flag(false).flag(false).flag(false);
        // Two bits of the number more, and the order by differences
        b.golomb(2, 1).flag(true).golomb(3, 4, 2, 7, 8).golomb(4).flag(false).golomb(44, 33).flag(false).flag(true);
        b.flag(true).flag(true).golomb(1, 2, 3, 1);
        // Shape of the points, overscan, colors, their position, times, and the buffers
        b.flag(true).flag(true).bits(255, 8).bits(0x00040003, 32).flag(true).flag(true);
        b.flag(true).bits(5, 3).flag(true).flag(true).bits(9, 8).bits(16, 8).bits(9, 8).flag(true).golomb(1, 1);
        b.flag(true).bits(1, 32).bits(50, 32).flag(true);
        b.flag(true).golomb(1).bits(0, 8).golomb(5, 6).flag(true).golomb(7, 8).flag(true).bits(0, 20);
        b.flag(true).golomb(0).bits(0, 8).golomb(5, 6).flag(true).bits(0, 20).flag(true).flag(true);
        b.flag(true).flag(true).golomb(0, 0, 10, 10, 3, 4).flag(true);
        byte[] bytes = b.toBytes();
        SequenceHeader s = SequenceHeader.readAvc(new BitReader(bytes, 0, bytes.length));
        assertEquals(3, s.heldFrames);
        assertTrue(s.separatePlanes);
        assertFalse(s.framesOnly);
        assertEquals(6, s.numberBits);
        // Cut at any place: it can't be read, or what is after its size is not known
        int notRead = 0;
        for (int length = 0; length < bytes.length; length++) {
            try {
                s = SequenceHeader.readAvc(new BitReader(bytes, 0, length));
            } catch (IndexOutOfBoundsException e) {
                assertEquals(length, notRead++);
                continue;
            }
            assertEquals(6, s.numberBits);
            assertEquals(0, s.heldFrames);
        }
        assertTrue(String.valueOf(notRead), notRead > 20);
    }

    /**
     * Numbers that can't be right are not used as such.
     */
    @Test
    public void testDamaged() {
        RawVideoWriter.BitWriter number = RawVideoWriter.bits().bits(66, 8).bits(0, 16).golomb(0, 13, 2, 1).flag(false)
                .golomb(9, 9).flag(true).bits(0, 3);
        RawVideoWriter.BitWriter order = RawVideoWriter.bits().bits(66, 8).bits(0, 16).golomb(0, 0, 3, 1).flag(false)
                .golomb(9, 9).flag(true).bits(0, 3);
        for (RawVideoWriter.BitWriter bits : new RawVideoWriter.BitWriter[] { number, order }) {
            byte[] bytes = bits.toBytes();
            assertThrows(IndexOutOfBoundsException.class,
                    () -> SequenceHeader.readAvc(new BitReader(bytes, 0, bytes.length)));
        }
    }
}
