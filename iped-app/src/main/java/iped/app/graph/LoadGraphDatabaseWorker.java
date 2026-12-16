package iped.app.graph;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Collectors;

import javax.swing.JOptionPane;
import javax.swing.SwingWorker;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.neo4j.kernel.impl.storemigration.UnableToMigrateException;

import iped.app.ui.App;
import iped.app.ui.Messages;
import iped.engine.config.ConfigurationManager;
import iped.engine.data.IPEDSource;
import iped.engine.graph.GraphFileWriter;
import iped.engine.graph.GraphGenerator;
import iped.engine.graph.GraphImportRunner.ImportListener;
import iped.engine.graph.GraphService;
import iped.engine.graph.GraphServiceFactoryImpl;
import iped.engine.graph.GraphTask;
import iped.engine.graph.GraphTaskConfig;
import iped.utils.IOUtil;
import iped.viewers.api.CancelableWorker;
import iped.viewers.util.ProgressDialog;

class LoadGraphDatabaseWorker extends SwingWorker<Void, Void> {

    private final AppGraphAnalytics app;
    private volatile boolean loaded = false;
    private volatile boolean awaitingProcessing = false;

    LoadGraphDatabaseWorker(AppGraphAnalytics appGraphAnalytics) {
        app = appGraphAnalytics;
    }

    @Override
    protected Void doInBackground() throws Exception {
        long t = System.currentTimeMillis();
        app.setEnabled(false);
        // GraphTask builds the database during finalization, after the preview opens.
        if (App.get().getProcessingManager() != null
                && !App.get().getProcessingManager().isProcessingFinished()) {
            awaitingProcessing = true;
            AppGraphAnalytics.LOGGER.info("Graph preview deferred until processing has finished.");
            return null;
        }
        GraphTaskConfig config = ConfigurationManager.get().findObject(GraphTaskConfig.class);
        if (!config.isEnabled()) {
            return null;
        }
        List<IPEDSource> cases = App.get().appCase.getAtomicSources();
        File caseGraphHome = cases.size() == 1 ? new File(cases.get(0).getModuleDir(), GraphTask.DB_HOME_DIR) : null;
        if (caseGraphHome != null && !hasOldStoreFormat(caseGraphHome)) {
            loaded = initGraphService(caseGraphHome);
        } else {
            if (caseGraphHome != null) {
                // Rare: a case is usually opened by the IPED version in its own folder. Its graph
                // is recreated from its CSVs, like the graph of multiple cases.
                AppGraphAnalytics.LOGGER.warn("Graph database of the case created by an older version, "
                        + "a new one will be created like for multiple cases: {}", caseGraphHome.getAbsolutePath());
            }
            String caseNames = cases.stream().map(c -> c.getCaseDir().getName()).sorted()
                    .collect(Collectors.joining("-"));
            String hash = DigestUtils.md5Hex(caseNames);
            String suffix = "iped-multicases/multicase-" + hash + "/graph";
            File multiCaseGraphPath = new File(App.get().casesPathFile.getParentFile(), suffix);
            if (!multiCaseGraphPath.getParentFile().exists() && !multiCaseGraphPath.getParentFile().mkdirs()) {
                multiCaseGraphPath = new File(System.getProperty("java.io.basetmpdir"), suffix);
            }
            File graphDataDir = new File(multiCaseGraphPath, GraphTask.DB_DATA_DIR);
            if (graphDataDir.exists() && hasOldStoreFormat(multiCaseGraphPath)) {
                // created by an older neo4j version, it is recreated from the CSVs of the cases
                AppGraphAnalytics.LOGGER.warn("Multicase graph created by an older version, it will be recreated: {}",
                        multiCaseGraphPath.getAbsolutePath());
                IOUtil.deleteDirectory(graphDataDir, false);
            }
            if (graphDataDir.exists() && !new File(multiCaseGraphPath, GraphTask.CSVS_DIR).exists()) {
                IOUtil.deleteDirectory(graphDataDir, false);
            }
            createMultiCaseGraph(cases, multiCaseGraphPath);
            if (multiCaseGraphPath.exists()) {
                try {
                    loaded = initGraphService(multiCaseGraphPath);
                } catch (RuntimeException e) {
                    if (!isOutdatedDatabase(e)) {
                        throw e;
                    }
                    // The cached multicase graph was created by an older neo4j version, which
                    // can't be opened or migrated. It is recreated from the CSVs of the cases.
                    AppGraphAnalytics.LOGGER.warn("Multicase graph created by an older version, it will be recreated: {}",
                            multiCaseGraphPath.getAbsolutePath());
                    IOUtil.deleteDirectory(multiCaseGraphPath, false);
                    createMultiCaseGraph(cases, multiCaseGraphPath);
                    if (multiCaseGraphPath.exists()) {
                        loaded = initGraphService(multiCaseGraphPath);
                    }
                }
            }
        }
        AppGraphAnalytics.LOGGER.info("Init graph database took {}s", (System.currentTimeMillis() - t) / 1000);
        return null;
    }

    /**
     * Neo4j 5+ can't open the stores of older versions, and starting it with such
     * a store may hang: the system database fails to start (UnableToMigrateException)
     * and the startup waits for it forever. So the format is checked before.
     * <p>
     * Up to neo4j 4.4, the 5th record of the neostore file of each database is the
     * store version: an "in use" byte followed by a long with the version string
     * (e.g. "AF4.3.0") in its upper bytes and its length in the lowest byte. Newer
     * stores have other content there.
     *
     * @return if a database of this neo4j home has the format of neo4j 4.4 or older
     */
    static boolean hasOldStoreFormat(File neo4jHome) {
        File[] dbs = new File(neo4jHome, GraphTask.DB_DATA_DIR + "/databases").listFiles(File::isDirectory);
        if (dbs == null) {
            return false;
        }
        for (File db : dbs) {
            File neostore = new File(db, "neostore");
            if (!neostore.isFile()) {
                continue;
            }
            try (InputStream in = Files.newInputStream(neostore.toPath())) {
                byte[] record = new byte[9];
                if (in.skip(4 * 9) == 4 * 9 && in.readNBytes(record, 0, 9) == 9 && isOldStoreVersion(record)) {
                    return true;
                }
            } catch (IOException e) {
                AppGraphAnalytics.LOGGER.warn("Error reading " + neostore.getAbsolutePath(), e);
            }
        }
        return false;
    }

    static boolean isOldStoreVersion(byte[] record) {
        int length = record[8];
        if (record[0] != 1 || length < 1 || length > 7) {
            return false;
        }
        // the version string, from the byte above the length upwards
        for (int i = 0; i < length; i++) {
            int c = record[7 - i] & 0xff;
            if (c < 0x20 || c > 0x7e) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return if the database was created by an older neo4j version, which can't be
     *         opened or migrated. Other failures, like a database locked by another
     *         running instance, must not be handled as an outdated database.
     */
    private static boolean isOutdatedDatabase(Throwable e) {
        return ExceptionUtils.indexOfType(e, UnableToMigrateException.class) != -1;
    }

    private void createMultiCaseGraph(List<IPEDSource> cases, File multiCaseGraphPath) {
        File graphDataDir = new File(multiCaseGraphPath, GraphTask.DB_DATA_DIR);
        if (!graphDataDir.exists()) {
            int option = JOptionPane.showConfirmDialog(App.get(), Messages.getString("GraphAnalysis.CreateMultiGraph"));
            if (option != JOptionPane.YES_OPTION)
                return;
            try {
                if (multiCaseGraphPath.exists())
                    IOUtil.deleteDirectory(multiCaseGraphPath, false);
                File graphHomeTemp = new File(multiCaseGraphPath.getAbsolutePath() + "_temp");
                // neo4j needs canonical path, see #1288
                graphHomeTemp = graphHomeTemp.getCanonicalFile();
                if (graphHomeTemp.exists())
                    IOUtil.deleteDirectory(graphHomeTemp, false);
                ImportWorker importer = new ImportWorker(cases, graphHomeTemp);
                importer.execute();
                if (importer.get()) {
                    Files.move(graphHomeTemp.toPath(), multiCaseGraphPath.toPath());
                    JOptionPane.showMessageDialog(App.get(), Messages.getString("GraphAnalysis.MultiGraphOk"));
                    return;
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
            JOptionPane.showMessageDialog(App.get(), Messages.getString("GraphAnalysis.MultiGraphError"), "Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private class ImportWorker extends CancelableWorker<Boolean, Void> implements ImportListener {

        List<IPEDSource> cases;
        File graphHome;
        ProgressDialog progress;

        private ImportWorker(List<IPEDSource> cases, File graphHome) {
            this.cases = cases;
            this.graphHome = graphHome;
            this.progress = new ProgressDialog(App.get(), this);
            progress.setIndeterminate(true);
            progress.setExtraWidth(100);
        }

        @Override
        public void output(String line) {
            if (!line.trim().isEmpty())
                progress.setNote(line.trim());
            else
                progress.setNote("Importing...");
        }

        @Override
        protected Boolean doInBackground() throws Exception {
            try {
                List<File> csvParents = cases.stream().map(c -> new File(c.getModuleDir(), GraphTask.CSVS_PATH))
                        .collect(Collectors.toList());
                File preparedCSVs = new File(graphHome, GraphTask.CSVS_DIR);
                GraphFileWriter.prepareMultiCaseCSVs(preparedCSVs, csvParents);
                GraphGenerator graphGenerator = new GraphGenerator();
                return graphGenerator.generate(this, graphHome, preparedCSVs.listFiles());
            } finally {
                progress.close();
            }
        }
    }

    private boolean initGraphService(File neo4jHome) {
        app.setStatus(Messages.getString("GraphAnalysis.Preparing"));
        app.setProgress(50);

        final ClassLoader classLoader = this.getClass().getClassLoader();
        Thread.currentThread().setContextClassLoader(classLoader);
        GraphService graphService = GraphServiceFactoryImpl.getInstance().getGraphService();
        try {
            File dbDataDir = new File(neo4jHome, GraphTask.DB_DATA_DIR);
            if (!dbDataDir.exists()) {
                AppGraphAnalytics.LOGGER.error("Graph database not found: " + dbDataDir.getAbsolutePath());
                return false;
            }
            if (IPEDSource.isReadOnlyView() || !IOUtil.canWrite(dbDataDir)) {
                neo4jHome = copyToTempFolder(dbDataDir);
            }
            // neo4j needs canonical path, see #1288
            neo4jHome = neo4jHome.getCanonicalFile();
            graphService.start(neo4jHome);
            return true;
        } catch (Throwable e) {
            AppGraphAnalytics.LOGGER.error(e.getMessage(), e);
            throw new RuntimeException(e);
        }
    }

    private File copyToTempFolder(File dataDir) throws IOException {
        File tmpDb = new File(System.getProperty("java.io.tmpdir"), "iped-graph" + dataDir.lastModified());
        IOUtil.copyDirectory(dataDir, new File(tmpDb, GraphTask.DB_DATA_DIR), true);
        return tmpDb;
    }

    @Override
    protected void done() {
        app.setStatus(Messages.getString(awaitingProcessing
                ? "GraphAnalysis.AwaitingProcessing" : "GraphAnalysis.Ready"));
        app.setProgress(awaitingProcessing ? 0 : 100);
        app.setEnabled(loaded);
        app.setDatabaseLoaded(loaded);
    }
}