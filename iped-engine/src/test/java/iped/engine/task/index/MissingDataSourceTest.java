package iped.engine.task.index;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.AWTEvent;
import java.awt.EventQueue;
import java.awt.Toolkit;
import java.awt.event.InvocationEvent;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.StringField;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.data.IItem;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.utils.FileInputStreamFactory;
import iped.utils.UTF8Properties;

/**
 * Items of an evidence that was moved or is not accessible.
 */
public class MissingDataSourceTest {

    private static final String CONTENT = "content";

    /** Detects the dialogs, and does not show them. */
    public static class DialogDetector extends EventQueue {
        private final CountDownLatch asked = new CountDownLatch(1);

        @Override
        protected void dispatchEvent(AWTEvent event) {
            if (event instanceof InvocationEvent) {
                asked.countDown();
            } else {
                super.dispatchEvent(event);
            }
        }

        public void install() {
            Toolkit.getDefaultToolkit().getSystemEventQueue().push(this);
        }

        public void uninstall() {
            pop();
        }

        public boolean wasAsked(long timeout, TimeUnit unit) throws InterruptedException {
            return asked.await(timeout, unit);
        }
    }

    /** Case without index. */
    private static class TestSource extends IPEDMultiSource {
        private final File moduleDir;

        private TestSource(File moduleDir) {
            super(Collections.emptyList());
            this.moduleDir = moduleDir;
        }

        @Override
        public void init() {
        }

        @Override
        public File getModuleDir() {
            return moduleDir;
        }
    }

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final DialogDetector dialog = new DialogDetector();
    private File moduleDir;
    private Path missing;

    @Before
    public void setUp() throws Exception {
        moduleDir = tmp.newFolder("case", "iped");
        missing = tmp.getRoot().toPath().resolve("missing");
        dialog.install();
    }

    @After
    public void tearDown() {
        dialog.uninstall();
    }

    private IItem getItem(boolean ask) {
        Document doc = new Document();
        doc.add(new StringField(IndexItem.NAME, "file.txt", Store.YES));
        doc.add(new StringField(IndexItem.ID, "1", Store.YES));
        doc.add(new StringField(IndexItem.LENGTH, String.valueOf(CONTENT.length()), Store.YES));
        doc.add(new StringField(IndexItem.ID_IN_SOURCE, "file.txt", Store.YES));
        doc.add(new StringField(IndexItem.SOURCE_PATH, missing.toString(), Store.YES));
        doc.add(new StringField(IndexItem.SOURCE_DECODER, FileInputStreamFactory.class.getName(), Store.YES));
        IPEDSource source = new TestSource(moduleDir);
        source.setAskDataSourcePathIfNotFound(ask);
        return IndexItem.getItem(doc, source, false);
    }

    private static String read(IItem item) throws Exception {
        try (InputStream is = item.getBufferedInputStream()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void asksByDefault() {
        assertTrue(new TestSource(moduleDir).isAskDataSourcePathIfNotFound());
    }

    @Test(timeout = 30000)
    public void userIsAsked() throws Exception {
        Thread thread = new Thread(() -> getItem(true));
        thread.start();
        assertTrue(dialog.wasAsked(20, TimeUnit.SECONDS));
        thread.interrupt();
        thread.join();
    }

    @Test(timeout = 30000)
    public void userIsNotAsked() throws Exception {
        IItem item = getItem(false);
        assertEquals("file.txt", item.getName());
        assertEquals("", read(item));
        assertFalse(dialog.wasAsked(0, TimeUnit.SECONDS));
    }

    @Test(timeout = 30000)
    public void pathAlreadyChosenIsUsed() throws Exception {
        Path moved = tmp.newFolder("moved").toPath();
        Files.writeString(moved.resolve("file.txt"), CONTENT);
        File locations = new File(moduleDir, "data/newDataSourceLocations.txt");
        assertTrue(locations.getParentFile().mkdirs());
        UTF8Properties props = new UTF8Properties();
        props.setProperty(missing.toString(), moved.toString());
        props.store(locations);

        assertEquals(CONTENT, read(getItem(false)));
        assertFalse(dialog.wasAsked(0, TimeUnit.SECONDS));
    }

    @Test(timeout = 30000)
    public void evidenceAccessibleAgainIsRead() throws Exception {
        IItem item = getItem(false);
        assertEquals("", read(item));
        Files.createDirectory(missing);
        Files.writeString(missing.resolve("file.txt"), CONTENT);
        assertEquals(CONTENT, read(getItem(false)));
    }
}
