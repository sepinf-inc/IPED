package iped.app.graph;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.lang.reflect.Field;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import iped.app.ui.App;
import iped.engine.core.Manager;
import sun.misc.Unsafe;

public class LoadGraphDatabaseWorkerTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    /** Beginning of the 5th record of neostore files written by neo4j 4.4 and 2026.10 */
    private static final byte[] NEO4J_4_4 = { 1, 0x30, 0x2e, 0x33, 0x2e, 0x34, 0x46, 0x41, 7 }; // "AF4.3.0"
    private static final byte[] NEO4J_2026 = { 1, (byte) 0xcf, 0x1b, (byte) 0xbc, (byte) 0xdc, (byte) 0xb7,
            (byte) 0xa5, 0x64, 0x63 };

    private File neo4jHome(byte[] record) throws Exception {
        File home = folder.newFolder();
        File db = new File(home, "data/databases/graph.db");
        db.mkdirs();
        byte[] neostore = new byte[8192];
        System.arraycopy(record, 0, neostore, 4 * 9, record.length);
        Files.write(new File(db, "neostore").toPath(), neostore);
        return home;
    }

    @Test
    public void detectsOldStoreFormat() throws Exception {
        assertTrue(LoadGraphDatabaseWorker.hasOldStoreFormat(neo4jHome(NEO4J_4_4)));
        assertFalse(LoadGraphDatabaseWorker.hasOldStoreFormat(neo4jHome(NEO4J_2026)));
        // no database
        assertFalse(LoadGraphDatabaseWorker.hasOldStoreFormat(folder.newFolder()));
    }
    private static class Probe extends AppGraphAnalytics {
        boolean disabled;
        @Override
        public void setEnabled(boolean enabled) {
            disabled = !enabled;
        }
    }

    @Test
    public void activeProcessingDefersDatabaseInitialization() throws Exception {
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Unsafe unsafe = (Unsafe) unsafeField.get(null);
        // Model an early processing preview without starting Swing or a processing job.
        App app = (App) unsafe.allocateInstance(App.class);
        Manager manager = (Manager) unsafe.allocateInstance(Manager.class);
        manager.setProcessingFinished(false);
        Field managerField = App.class.getDeclaredField("processingManager");
        managerField.setAccessible(true);
        managerField.set(app, manager);
        Field singleton = App.class.getDeclaredField("app");
        singleton.setAccessible(true);
        Object previous = singleton.get(null);
        try {
            singleton.set(null, app);
            Probe probe = (Probe) unsafe.allocateInstance(Probe.class);
            LoadGraphDatabaseWorker worker = new LoadGraphDatabaseWorker(probe);
            // There is deliberately no configuration or database available here.
            worker.doInBackground();
            Field awaiting = LoadGraphDatabaseWorker.class.getDeclaredField("awaitingProcessing");
            awaiting.setAccessible(true);
            assertTrue(awaiting.getBoolean(worker));
            assertTrue(probe.disabled);
        } finally {
            singleton.set(null, previous);
        }
    }
}
