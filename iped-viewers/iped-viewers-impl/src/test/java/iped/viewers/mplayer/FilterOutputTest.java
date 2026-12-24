package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import iped.viewers.mplayer.FilterOutput.View;

/**
 * Tests what is asked to MPlayer to show a video.
 */
public class FilterOutputTest {

    private static final View NORMAL = new View(0, false, false);

    @Test
    public void testFilters() {
        List<String> sent = new ArrayList<>();
        FilterOutput output = new FilterOutput(true, 7, NORMAL, sent::add);
        assertEquals(List.of("-wid", "7", "-vo", "direct3d,gl,", "-vf", "eq2"), output.getArgs());
        // The colors are removed when it starts, or then
        assertTrue(output.setView(new View(0, true, false)));
        assertEquals(List.of(), sent);
        output.started();
        assertEquals(List.of("saturation -100 1"), sent);
        assertTrue(output.setView(NORMAL));
        assertEquals(List.of("saturation -100 1", "saturation 0 1"), sent);
        // Needs to be started again
        assertFalse(output.setView(new View(0, false, true)));
        assertFalse(output.setView(new View(1, false, false)));
        assertEquals(NORMAL, output.getView());
        assertEquals("rotate=1,eq2", FilterOutput.getFilters(new View(1, false, false)));
        assertEquals("flip,mirror,eq2=1:1:0:0", FilterOutput.getFilters(new View(2, true, false)));
        assertEquals("rotate=2,eq2,scale=64:-2,boxblur=1:1", FilterOutput.getFilters(new View(3, false, true)));
        // In other systems MPlayer chooses the output
        assertEquals(List.of("-wid", "7", "-vf", "eq2"), new FilterOutput(false, 7, NORMAL, sent::add).getArgs());
    }
}
