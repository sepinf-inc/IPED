package iped.app.timelinegraph;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

public class EventNamesTest {

    private static final String[] NAMES = { "created", "modified", "winevt:1" };

    private final EventNames eventNames = new EventNames();

    @Test(timeout = 60000)
    public void waitsForTheCompleteList() throws Exception {
        CompletableFuture<String[]> names = CompletableFuture.supplyAsync(eventNames::getNames);
        CompletableFuture<String> name = CompletableFuture.supplyAsync(() -> eventNames.getName(2));
        CompletableFuture<Integer> ord = CompletableFuture.supplyAsync(() -> eventNames.getOrd("modified"));

        TimeUnit.MILLISECONDS.sleep(200);
        assertFalse(names.isDone() || name.isDone() || ord.isDone());

        eventNames.setLoaded(NAMES);
        assertArrayEquals(NAMES, names.get());
        assertEquals("winevt:1", name.get());
        assertEquals(Integer.valueOf(1), ord.get());
    }

    @Test(timeout = 60000)
    public void doesNotWaitForeverInACaseWithoutEvents() {
        eventNames.setLoaded(null);
        assertNull(eventNames.getNames());
        assertNull(eventNames.getOrd("created"));
    }
}
