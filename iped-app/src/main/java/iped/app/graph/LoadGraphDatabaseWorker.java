package iped.app.graph;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

import javax.swing.JOptionPane;
import javax.swing.SwingWorker;

import org.apache.commons.codec.binary.Hex;
import org.apache.commons.codec.digest.DigestUtils;

import iped.app.ui.App;
import iped.app.ui.Messages;
import iped.engine.config.ConfigurationManager;
import iped.engine.data.IPEDSource;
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
        File caseGraphDb = cases.size() == 1 ? new File(cases.get(0).getModuleDir(), GraphTask.DB_DATA_PATH) : null;
        if (caseGraphDb != null && caseGraphDb.exists()) {
            loaded = initGraphService(caseGraphDb);
        } else {
            File[] csvDirs = getCsvDirs(cases);
            if (csvDirs.length == 0) {
                AppGraphAnalytics.LOGGER.error("Graph data not found in {}",
                        cases.size() == 1 ? cases.get(0).getModuleDir() : "any case");
                return null;
            }
            if (caseGraphDb != null) {
                // A case processed by a version that used another graph database, which can't
                // be opened. Its graph is created from its CSVs, like the graph of multiple cases.
                AppGraphAnalytics.LOGGER.warn("Graph database of the case created by an older version, "
                        + "a new one will be created like for multiple cases: {}", cases.get(0).getModuleDir());
            }
            // the name used by the versions that had another graph database, followed by the key
            String caseNames = cases.stream().map(c -> c.getCaseDir().getName()).sorted()
                    .collect(Collectors.joining("-"));
            String prefix = "multicase-" + DigestUtils.md5Hex(caseNames);
            String suffix = "iped-multicases/" + prefix + "-" + cacheKey(csvDirs) + "/graph";
            File multiCaseGraphPath = new File(App.get().casesPathFile.getParentFile(), suffix);
            if (!multiCaseGraphPath.getParentFile().exists() && !multiCaseGraphPath.getParentFile().mkdirs()) {
                multiCaseGraphPath = new File(System.getProperty("java.io.basetmpdir"), suffix);
            }
            if (createMultiCaseGraph(csvDirs, multiCaseGraphPath)) {
                deleteOldCaches(multiCaseGraphPath.getParentFile(), prefix);
            }
            File graphDb = new File(multiCaseGraphPath, GraphTask.DB_DATA_DIR);
            if (graphDb.exists()) {
                loaded = initGraphService(graphDb);
            }
        }
        AppGraphAnalytics.LOGGER.info("Init graph database took {}s", (System.currentTimeMillis() - t) / 1000);
        return null;
    }

    /**
     * @return the folders with the graph CSVs of the cases that have them
     */
    private static File[] getCsvDirs(List<IPEDSource> cases) {
        return cases.stream().map(c -> GraphTask.getCsvDir(c.getModuleDir())).filter(File::isDirectory)
                .toArray(File[]::new);
    }

    /**
     * @return a key that changes when the graph CSVs of the cases change, but not
     *         when the cases are moved. The order of the cases matters, as it does
     *         in the import when they have the same node.
     */
    static String cacheKey(File... csvDirs) throws IOException {
        MessageDigest digest = DigestUtils.getSha256Digest();
        for (File dir : csvDirs) {
            digest.update((byte) 1);
            File[] files = dir.listFiles(File::isFile);
            if (files == null) {
                throw new IOException("Cannot list graph inputs in " + dir);
            }
            Arrays.sort(files);
            for (File file : files) {
                digest.update(file.getName().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                try (InputStream in = Files.newInputStream(file.toPath())) {
                    digest.update(DigestUtils.sha256(in));
                }
            }
        }
        // shortened: it is part of the path of the files of the database
        return Hex.encodeHexString(digest.digest()).substring(0, 32);
    }

    /**
     * Removes the other graphs created for cases with the same names: the ones
     * of previous contents of their CSVs, and the one of the versions that used
     * another graph database, which can't be opened.
     *
     * @param current
     *            folder of the graph just created, which is kept
     * @param prefix
     *            start of the name of the folders of the graphs of these cases
     */
    static void deleteOldCaches(File current, String prefix) {
        File[] folders = current.getParentFile()
                .listFiles(f -> f.isDirectory() && !f.equals(current)
                        && (f.getName().equals(prefix) || f.getName().startsWith(prefix + "-")));
        if (folders != null) {
            for (File folder : folders) {
                try {
                    IOUtil.deleteDirectory(folder, false);
                    AppGraphAnalytics.LOGGER.info("Removed old graph of the cases: {}", folder);
                } catch (IOException e) {
                    AppGraphAnalytics.LOGGER.warn("Could not remove old graph of the cases: " + folder, e);
                }
            }
        }
    }

    /**
     * Creates the graph of the cases from their CSVs, if it was not created yet.
     * A graph created by a version that used another graph database is replaced.
     *
     * @return if the graph was created now
     */
    private boolean createMultiCaseGraph(File[] csvDirs, File multiCaseGraphPath) {
        File graphDb = new File(multiCaseGraphPath, GraphTask.DB_DATA_DIR);
        if (!graphDb.exists()) {
            int option = JOptionPane.showConfirmDialog(App.get(), Messages.getString("GraphAnalysis.CreateMultiGraph"));
            if (option != JOptionPane.YES_OPTION)
                return false;
            try {
                if (multiCaseGraphPath.exists())
                    IOUtil.deleteDirectory(multiCaseGraphPath, false);
                File graphHomeTemp = new File(multiCaseGraphPath.getAbsolutePath() + "_temp");
                if (graphHomeTemp.exists())
                    IOUtil.deleteDirectory(graphHomeTemp, false);
                ImportWorker importer = new ImportWorker(csvDirs, graphHomeTemp);
                importer.execute();
                if (importer.get()) {
                    Files.move(graphHomeTemp.toPath(), multiCaseGraphPath.toPath());
                    JOptionPane.showMessageDialog(App.get(), Messages.getString("GraphAnalysis.MultiGraphOk"));
                    return true;
                }
            } catch (CancellationException e) {
                // cancelled by the user
                return false;
            } catch (Exception e) {
                e.printStackTrace();
            }
            JOptionPane.showMessageDialog(App.get(), Messages.getString("GraphAnalysis.MultiGraphError"), "Error",
                    JOptionPane.ERROR_MESSAGE);
        }
        return false;
    }

    private class ImportWorker extends CancelableWorker<Boolean, Void> implements ImportListener {

        final File[] csvDirs;
        File graphHome;
        ProgressDialog progress;
        final GraphGenerator graphGenerator = new GraphGenerator();

        private ImportWorker(File[] csvDirs, File graphHome) {
            this.csvDirs = csvDirs;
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
        public boolean doCancel(boolean mayInterrupt) {
            // the import stops by itself and removes what it created: interrupting its
            // thread would not stop it
            graphGenerator.cancel();
            return super.doCancel(false);
        }

        @Override
        protected Boolean doInBackground() throws Exception {
            try {
                // the CSVs are read from the cases, where they are not changed
                boolean created = graphGenerator.generate(this, new File(graphHome, GraphTask.DB_DATA_DIR), csvDirs);
                if (!created) {
                    IOUtil.deleteDirectory(graphHome, false);
                }
                return created;
            } finally {
                progress.close();
            }
        }
    }

    private boolean initGraphService(File graphDb) {
        app.setStatus(Messages.getString("GraphAnalysis.Preparing"));
        app.setProgress(50);

        final ClassLoader classLoader = this.getClass().getClassLoader();
        Thread.currentThread().setContextClassLoader(classLoader);
        GraphService graphService = GraphServiceFactoryImpl.getInstance().getGraphService();
        try {
            if (!graphDb.exists()) {
                AppGraphAnalytics.LOGGER.error("Graph database not found: " + graphDb.getAbsolutePath());
                return false;
            }
            // the graph is only read while it is analysed
            graphService.start(graphDb, true);
            return true;
        } catch (Throwable e) {
            AppGraphAnalytics.LOGGER.error(e.getMessage(), e);
            throw new RuntimeException(e);
        }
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
