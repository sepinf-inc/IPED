package iped.engine.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.apache.tika.mime.MediaType;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.configuration.Configurable;
import iped.data.IItem;
import iped.engine.config.AnalysisConfig;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.IndexTaskConfig;
import iped.engine.config.LocalConfig;
import iped.engine.config.ProcessingPriorityConfig;
import iped.engine.config.TaskInstallerConfig;
import iped.engine.data.CaseData;
import iped.engine.data.Item;
import iped.engine.task.AbstractTask;

public class WorkerTest {

    private static final BlockingQueue<IItem> processed = new LinkedBlockingQueue<>();
    private static volatile boolean finished;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final AtomicInteger queueEndPolls = new AtomicInteger();
    private ProcessingQueues queues;
    private Worker worker;
    private volatile boolean finishing;

    public static class RecordTask extends AbstractTask {
        @Override
        public List<Configurable<?>> getConfigurables() {
            return Collections.emptyList();
        }

        @Override
        public void init(ConfigurationManager configurationManager) {
        }

        @Override
        public void finish() {
            finished = true;
        }

        @Override
        protected void process(IItem evidence) {
            processed.add(evidence);
        }
    }

    @Before
    public void setUp() throws Exception {
        processed.clear();
        finished = false;
        File xml = tmp.newFile("TaskInstaller.xml");
        Files.writeString(xml.toPath(), "<tasks><task class=\"" + RecordTask.class.getName() + "\"></task></tasks>");
        TaskInstallerConfig tasks = new TaskInstallerConfig();
        tasks.processConfig(xml.toPath());

        ConfigurationManager config = ConfigurationManager.createInstance(null);
        config.addObject(tasks);
        config.addObject(new LocalConfig());
        config.addObject(new AnalysisConfig());
        config.addObject(new IndexTaskConfig());
        config.addObject(new ProcessingPriorityConfig());

        CaseData caseData = new CaseData();
        queues = new ProcessingQueues(caseData) {
            @Override
            public Integer getCurrentQueuePriority() {
                return finishing ? null : super.getCurrentQueuePriority();
            }

            @Override
            public synchronized void addToCurrentQueue(IItem item) throws InterruptedException {
                if (item.isQueueEnd()) {
                    queueEndPolls.incrementAndGet();
                    if (finishing) {
                        Thread.currentThread().interrupt();
                    }
                }
                super.addToCurrentQueue(item);
            }
        };
        File output = tmp.newFolder("iped");
        Manager manager = new Manager(Collections.emptyList(), output, null) {
            @Override
            public ProcessingQueues getProcessingQueues() {
                return queues;
            }
        };
        worker = new Worker(1, caseData, null, output, manager);
        worker.init();

        Item queueEnd = new Item();
        queueEnd.setQueueEnd(true);
        queues.addToCurrentQueue(queueEnd);
        // an item being processed by another worker
        queues.incItemsBeingProcessed();
        queueEndPolls.set(0);
    }

    @After
    public void tearDown() throws Exception {
        worker.exception = new Exception("test finished");
        worker.interrupt();
        worker.processNextQueue();
        worker.join(5000);
        Field singleton = ConfigurationManager.class.getDeclaredField("singleton");
        singleton.setAccessible(true);
        singleton.set(null, null);
    }

    private static boolean waitFor(BooleanSupplier condition) throws InterruptedException {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < limit) {
            Thread.sleep(10);
        }
        return condition.getAsBoolean();
    }

    @Test
    public void testIdleWorkerDoesNotBusyWait() throws Exception {
        worker.start();
        Thread.sleep(1000);
        int polls = queueEndPolls.get();
        assertTrue("polls: " + polls, polls > 0);
        assertTrue("polls: " + polls, polls <= 1000);
    }

    @Test
    public void testIdleWorkerProcessesNewItems() throws Exception {
        worker.start();
        assertTrue(waitFor(() -> queueEndPolls.get() > 0));
        Item item = new Item();
        item.setId(1);
        item.setName("new item");
        item.setPath("new item");
        item.setMediaType(MediaType.TEXT_PLAIN);
        queues.addToCurrentQueue(item);
        assertEquals(item, processed.poll(5, TimeUnit.SECONDS));
        assertNull(worker.exception);
    }

    @Test
    public void testIdleWorkerWaitsForTheNextQueueWhenAllItemsFinish() throws Exception {
        worker.start();
        assertTrue(waitFor(() -> queueEndPolls.get() > 0));
        assertFalse(worker.isWaiting());
        queues.decItemsBeingProcessed();
        assertTrue(waitFor(worker::isWaiting));
        assertTrue(queues.peekItemFromCurrentQueue().isQueueEnd());
    }

    @Test
    public void testIdleWorkerFinishesItsTasks() throws Exception {
        worker.start();
        assertTrue(waitFor(() -> queueEndPolls.get() > 0));
        // like Worker.finish(), but always interrupts the pause
        synchronized (worker) {
            finishing = true;
            worker.wait(5000);
        }
        assertTrue(finished);
        worker.join(5000);
        assertFalse(worker.isAlive());
        assertNull(worker.exception);
    }

    @Test
    public void testIdleWorkerStopsWhenInterrupted() throws Exception {
        worker.start();
        assertTrue(waitFor(() -> queueEndPolls.get() > 0));
        worker.interrupt();
        worker.join(5000);
        assertFalse(worker.isAlive());
    }
}
