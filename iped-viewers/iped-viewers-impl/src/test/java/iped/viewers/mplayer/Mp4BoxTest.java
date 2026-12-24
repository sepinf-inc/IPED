package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.HexFormat;

import org.junit.Test;

public class Mp4BoxTest {

    /**
     * Reads the box at 1000, in something that ends at 5000.
     */
    private static Mp4Box read(String hex) {
        return Mp4Box.read(HexFormat.of().parseHex(hex), 1000, 5000);
    }

    @Test
    public void testSizes() {
        assertEquals(new Mp4Box("moov", 1000, 1008, 1100), read("000000646d6f6f76" + "0000006c6d766864"));
        // With nothing in it
        assertEquals(new Mp4Box("free", 1000, 1008, 1008), read("0000000866726565" + "0000006c6d766864"));
        // With a size of 64 bits, and up to the end
        assertEquals(new Mp4Box("mdat", 1000, 1016, 1300), read("000000016d646174" + "000000000000012c"));
        assertEquals(new Mp4Box("mdat", 1000, 1008, 5000), read("000000006d646174" + "000000000000012c"));
        // Just its first bytes are there
        assertEquals(new Mp4Box("free", 1000, 1008, 1010), read("0000000a66726565"));
    }

    /**
     * The file was cut, or it is damaged.
     */
    @Test
    public void testWrongSizes() {
        assertEquals(new Mp4Box("mdat", 1000, 1008, 5000), read("ffffffff6d646174" + "0000000000000000"));
        assertEquals(new Mp4Box("mdat", 1000, 1016, 5000), read("000000016d646174" + "7fffffffffffffff"));
        for (String hex : new String[] { "000000076d646174", "000000016d646174" + "000000000000000f",
                "000000016d646174" + "ffffffffffffffff", "000000016d646174", "0000006c6d7668", "" }) {
            assertNull(hex, read(hex));
        }
        byte[] box = HexFormat.of().parseHex("0000000866726565");
        assertNull(Mp4Box.read(Arrays.copyOf(box, 16), 4993, 5000));
        assertEquals(5000, Mp4Box.read(Arrays.copyOf(box, 16), 4992, 5000).end());
    }
}
