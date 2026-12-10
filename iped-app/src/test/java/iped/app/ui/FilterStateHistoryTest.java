package iped.app.ui;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class FilterStateHistoryTest {
    @Test
    public void capsHistoryAtThirtyAndDiscardsForwardBranch() {
        List<String> entries = new ArrayList<>();
        int position = -1;
        for (int i = 0; i < 35; i++) {
            position = FilterStateHistory.append(entries, position, "state-" + i);
        }
        assertEquals(30, entries.size());
        assertEquals("state-5", entries.get(0));
        assertEquals(29, position);

        position = FilterStateHistory.append(entries, 27, "replacement");
        assertEquals(29, entries.size());
        assertEquals(28, position);
        assertEquals("replacement", entries.get(position));
    }
}
