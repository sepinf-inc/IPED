package iped.engine.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.data.IItem;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.ProcessingPriorityConfig;
import iped.engine.data.CaseData;
import iped.engine.data.Item;
import iped.engine.task.index.IndexItem;

public class ProcessingQueuesTest {

    private static final int MAX = 2;

    private ProcessingQueues queues;

    @Before
    public void setUp() {
        ConfigurationManager.createInstance(null).addObject(new ProcessingPriorityConfig());
        queues = new ProcessingQueues(new CaseData());
    }

    @After
    public void tearDown() throws Exception {
        Field singleton = ConfigurationManager.class.getDeclaredField("singleton");
        singleton.setAccessible(true);
        singleton.set(null, null);
    }

    @Test
    public void testContainerWaitsOutOfTheQueue() throws Exception {
        assertTrue(queues.startExpanding(MAX));
        assertTrue(queues.startExpanding(MAX));
        assertFalse(queues.startExpanding(MAX));
        Item item = new Item();
        queues.addWaitingContainer(item, MAX);
        assertNull(queues.pollFromCurrentQueue());
        // still counted, to limit the number of new items
        assertEquals(1, queues.getCurrentQueueSize());

        queues.finishExpanding(MAX);
        assertSame(item, queues.pollFromCurrentQueue());
        assertEquals(0, queues.getCurrentQueueSize());
        assertTrue(queues.startExpanding(MAX));
    }

    @Test
    public void testContainerDoesNotWaitIfAnotherFinishedMeanwhile() throws Exception {
        assertTrue(queues.startExpanding(1));
        assertFalse(queues.startExpanding(1));
        queues.finishExpanding(1);
        Item item = new Item();
        queues.addWaitingContainer(item, 1);
        assertSame(item, queues.pollFromCurrentQueue());
    }

    @Test
    public void testWaitingContainersAreNotLeftBehind() throws Exception {
        assertTrue(queues.isNoItemInQueueOrBeingProcessed());
        assertTrue(queues.startExpanding(1));
        Item item = new Item();
        queues.addWaitingContainer(item, 1);
        assertFalse(queues.isNoItemInQueueOrBeingProcessed());
        assertSame(item, queues.pollFromCurrentQueue());
        assertTrue(queues.isNoItemInQueueOrBeingProcessed());
    }

    @Test
    public void testReleasedContainerIsTheNextOne() throws Exception {
        assertTrue(queues.startExpanding(1));
        for (int i = 0; i < 100; i++) {
            queues.addToCurrentQueue(new Item());
        }
        Item item = new Item();
        queues.addWaitingContainer(item, 1);
        queues.finishExpanding(1);
        assertSame(item, queues.pollFromCurrentQueue());
    }

    @Test(timeout = 30000)
    public void testWaitingContainersDoNotBlockTheOneBeingExpanded() throws Exception {
        assertTrue(queues.startExpanding(1));
        // more than any limit based on the heap of the tests
        int max = (int) Math.max(1024, Runtime.getRuntime().maxMemory() >>> 16);
        Item waiting = new Item();
        for (int i = 0; i < max; i++) {
            queues.addWaitingContainer(waiting, 1);
        }
        Item child = new Item();
        child.setId(1);
        child.setExtraAttribute(IndexItem.TRACK_ID, "00");
        queues.addItemFirst(child);
        assertSame(child, queues.pollFromCurrentQueue());
    }

    @Test(timeout = 60000)
    public void testConcurrentWorkers() throws Exception {
        int containers = 300, threads = 8;
        for (int i = 0; i < containers; i++) {
            Item item = new Item();
            item.setId(i);
            queues.addToCurrentQueue(item);
        }
        ConcurrentHashMap<IItem, Integer> expanded = new ConcurrentHashMap<>();
        AtomicInteger active = new AtomicInteger(), maxActive = new AtomicInteger(), polls = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            futures.add(pool.submit(() -> {
                while (true) {
                    IItem item;
                    synchronized (queues) {
                        item = queues.pollFromCurrentQueue();
                        if (item != null) {
                            queues.incItemsBeingProcessed();
                        } else if (queues.isNoItemInQueueOrBeingProcessed()) {
                            return null;
                        }
                    }
                    if (item == null) {
                        Thread.sleep(1);
                        continue;
                    }
                    polls.incrementAndGet();
                    if (queues.startExpanding(MAX)) {
                        maxActive.accumulateAndGet(active.incrementAndGet(), Math::max);
                        Thread.sleep(2);
                        expanded.merge(item, 1, Integer::sum);
                        active.decrementAndGet();
                        queues.finishExpanding(MAX);
                    } else {
                        queues.addWaitingContainer(item, MAX);
                    }
                    queues.decItemsBeingProcessed();
                }
            }));
        }
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(containers, expanded.size());
        assertTrue(expanded.values().stream().allMatch(n -> n == 1));
        assertEquals(MAX, maxActive.get());
        assertTrue("polls: " + polls, polls.get() <= 10 * containers);
    }
}
