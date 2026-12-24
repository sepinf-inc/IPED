package iped.engine.task.video;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlayerPacketsTest {

    private static PlayerPackets getPackets(double start, double interval, double seconds) {
        PlayerPackets packets = new PlayerPackets();
        for (int i = 0; i < 20; i++) {
            packets.add(new PlayerPackets.Entry(null, 1, start + i * interval, seconds));
        }
        return packets;
    }

    @Test
    public void testGoOnFrom() {
        // A wrong timestamp, after which the others go on as if it was right
        assertTrue(getPackets(10.02, 0.02, 0.02).goOnFrom(10.02, 0.1));
        // They jumped for good
        assertFalse(getPackets(50, 0.02, 0.02).goOnFrom(10.02, 0.1));
        assertFalse(new PlayerPackets().goOnFrom(10.02, 0.1));
    }

    /**
     * After a seek, the packets may start long before the time asked, and go on to
     * it: if it is not told how long they last, as in ASF files, one of them is there,
     * but it does not mean that they are in their places.
     */
    @Test
    public void testGoOnFromUnknownDurations() {
        assertFalse(getPackets(7.2, 0.15, 0).goOnFrom(8.25, 0.1));
        assertFalse(getPackets(7.2, 0.15, 0.15).goOnFrom(8.25, 0.1));
        assertTrue(getPackets(8.25, 0.15, 0).goOnFrom(8.25, 0.1));
    }
}
