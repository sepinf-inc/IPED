package iped.engine.task.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

import org.junit.Test;

/**
 * Tests the reading of the picture parameter sets of HEVC streams, on raw
 * streams made by x265 with and without wavefronts (64x48, CTUs of 16 pixels).
 */
public class HevcParameterSetsTest {

    private byte[] read(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/video/" + name)) {
            return in.readAllBytes();
        }
    }

    @Test
    public void testStartCodes() throws IOException {
        assertEquals(Boolean.TRUE, HevcParameterSets.hasWavefronts(read("colors_onekey_hevc_wpp.hevc")));
        assertEquals(Boolean.FALSE, HevcParameterSets.hasWavefronts(read("colors_onekey_hevc.hevc")));
    }

    @Test
    public void testNone() {
        assertNull(HevcParameterSets.hasWavefronts(null));
        assertNull(HevcParameterSets.hasWavefronts(new byte[0]));
        // A video parameter set only
        assertNull(HevcParameterSets.hasWavefronts(new byte[] { 0, 0, 1, 0x40, 1, 0x0C, 1 }));
    }

    /**
     * Every start of a stream: a picture parameter set cut short is not read, and
     * nothing is thrown.
     */
    @Test
    public void testTruncated() throws IOException {
        byte[] data = read("colors_onekey_hevc_wpp.hevc");
        for (int length = 0; length <= data.length; length++) {
            Boolean wavefronts = HevcParameterSets.hasWavefronts(Arrays.copyOf(data, length));
            assertTrue(String.valueOf(length), wavefronts == null || wavefronts);
        }
    }
}
