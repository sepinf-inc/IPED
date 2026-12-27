package iped.app.graph;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    /** File of the folder of a graph that is locked by the applications that have it open. */
    static final String IN_USE_LOCK = "in-use.lock";

    private static final Map<File, FileChannel> IN_USE = new HashMap<>();

    private final AppGraphAnalytics app;
    private volatile boolean loaded = false;
    private volatile boolean awaitingProcessing = false;
    /** If the user cancelled the creation of a graph. */
    private volatile boolean cancelled = false;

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
        // cases whose graph database could not be created by the processing, which left its CSVs
        List<File> withoutGraph = cases.stream().map(IPEDSource::getModuleDir).filter(LoadGraphDatabaseWorker::canCreateCaseGraph)
                .collect(Collectors.toList());
        boolean asked = false;
        if (caseGraphDb != null && !caseGraphDb.exists() && !withoutGraph.isEmpty()) {
            asked = true;
            if (askToCreate(false) && createCaseGraph(withoutGraph.get(0), false)) {
                JOptionPane.showMessageDialog(App.get(), Messages.getString("GraphAnalysis.CaseGraphOk"));
            }
        }
        if (caseGraphDb != null && caseGraphDb.exists()) {
            loaded = initGraphService(caseGraphDb);
        } else if (!asked) {
            File[] csvDirs = getCsvDirs(cases);
            if (csvDirs.length == 0) {
                AppGraphAnalytics.LOGGER.error("Graph data not found in {}",
                        cases.size() == 1 ? cases.get(0).getModuleDir() : "any case");
                return null;
            }
            if (caseGraphDb != null) {
                // A case processed by a version that used another graph database, which can't be
                // opened, or a case in a folder where its graph can't be created. The graph is
                // created from the CSVs of the case, like the graph of multiple cases.
                AppGraphAnalytics.LOGGER.warn("Graph database not found in the case, which was created by an older "
                        + "version or can't be written. Its graph will be created like for multiple cases: {}",
                        cases.get(0).getModuleDir());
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
            File graphDb = new File(multiCaseGraphPath, GraphTask.DB_DATA_DIR);
            if (caseGraphDb != null) {
                withoutGraph.clear();
            }
            // the messages of a single case don't talk about multiple cases
            boolean multi = caseGraphDb == null;
            if ((!graphDb.exists() || !withoutGraph.isEmpty()) && askToCreate(multi)) {
                // the graph of each case that does not have it is created in the case too
                boolean created = false, failed = false;
                for (File moduleDir : withoutGraph) {
                    if (createCaseGraph(moduleDir, multi)) {
                        created = true;
                    } else {
                        failed = true;
                    }
                }
                if (!graphDb.exists()) {
                    if (createGraph(csvDirs, multiCaseGraphPath, multi)) {
                        created = true;
                        markInUse(multiCaseGraphPath.getParentFile());
                        deleteOldCaches(multiCaseGraphPath.getParentFile(), prefix);
                    } else if (!graphDb.exists()) {
                        failed = true;
                    }
                }
                if (created && !failed && !cancelled) {
                    JOptionPane.showMessageDialog(App.get(),
                            Messages.getString(multi ? "GraphAnalysis.MultiGraphOk" : "GraphAnalysis.CaseGraphOk"));
                }
            }
            if (graphDb.exists()) {
                markInUse(multiCaseGraphPath.getParentFile());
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
                    if (isInUse(folder)) {
                        AppGraphAnalytics.LOGGER.info("Old graph of the cases kept, it is in use: {}", folder);
                        continue;
                    }
                    IOUtil.deleteDirectory(folder, false);
                    AppGraphAnalytics.LOGGER.info("Removed old graph of the cases: {}", folder);
                } catch (IOException e) {
                    AppGraphAnalytics.LOGGER.warn("Could not remove old graph of the cases: " + folder, e);
                }
            }
        }
    }

    /**
     * Keeps a shared lock on a file of the folder of a graph while this process
     * runs, so that an application that creates a newer graph of the same cases
     * does not remove the one that this application has open.
     */
    static void markInUse(File cacheFolder) {
        synchronized (IN_USE) {
            if (IN_USE.containsKey(cacheFolder)) {
                return;
            }
            try {
                FileChannel channel = FileChannel.open(new File(cacheFolder, IN_USE_LOCK).toPath(),
                        StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
                if (channel.tryLock(0, Long.MAX_VALUE, true) != null) {
                    IN_USE.put(cacheFolder, channel);
                } else {
                    channel.close();
                }
            } catch (IOException | OverlappingFileLockException e) {
                // like in a read-only folder, from where nothing is removed
                AppGraphAnalytics.LOGGER.debug("Could not mark the graph as in use: " + cacheFolder, e);
            }
        }
    }

    private static boolean isInUse(File cacheFolder) throws IOException {
        File lockFile = new File(cacheFolder, IN_USE_LOCK);
        if (!lockFile.exists()) {
            return false;
        }
        try (FileChannel channel = FileChannel.open(lockFile.toPath(), StandardOpenOption.WRITE);
                FileLock lock = channel.tryLock()) {
            return lock == null;
        } catch (OverlappingFileLockException e) {
            return true;
        }
    }

    /**
     * @return if the case has the graph CSVs of this version without the graph
     *         database, which then can be created in the case
     */
    static boolean canCreateCaseGraph(File moduleDir) {
        File csvDir = new File(moduleDir, GraphTask.CSVS_PATH);
        File graphDb = new File(moduleDir, GraphTask.DB_DATA_PATH);
        return csvDir.isDirectory() && !graphDb.exists() && Files.isWritable(graphDb.getParentFile().toPath());
    }

    private boolean askToCreate(boolean multi) {
        return !cancelled && JOptionPane.showConfirmDialog(App.get(), Messages.getString(
                multi ? "GraphAnalysis.CreateMultiGraph" : "GraphAnalysis.CreateCaseGraph")) == JOptionPane.YES_OPTION;
    }

    /**
     * Creates the graph database of a case from its CSVs, in the case, as the
     * processing does.
     */
    private boolean createCaseGraph(File moduleDir, boolean multi) {
        AppGraphAnalytics.LOGGER.info("Creating the graph database that the case does not have: {}", moduleDir);
        return createGraph(new File[] { new File(moduleDir, GraphTask.CSVS_PATH) },
                new File(moduleDir, GraphTask.DB_DATA_PATH).getParentFile(), multi);
    }

    /**
     * Creates a graph from the CSVs of cases.
     *
     * @return if the graph was created now
     */
    private boolean createGraph(File[] csvDirs, File graphHome, boolean multi) {
        File graphDb = new File(graphHome, GraphTask.DB_DATA_DIR);
        if (cancelled) {
            return false;
        }
        try {
            // the database is created in a temporary folder of its own and only gets its
            // name when it is complete: nothing of another creation, which may be still
            // running or stopping after a cancel, is removed here
            ImportWorker importer = new ImportWorker(csvDirs, graphHome);
            importer.execute();
            if (importer.get()) {
                return true;
            }
        } catch (CancellationException e) {
            // cancelled by the user: nothing else is created
            cancelled = true;
            return false;
        } catch (Exception e) {
            if (graphDb.exists()) {
                // created meanwhile by another application, that was creating it too
                AppGraphAnalytics.LOGGER.info("Graph created by another application: {}", graphDb);
                return false;
            }
            AppGraphAnalytics.LOGGER.error("Could not create the graph " + graphDb, e);
        }
        JOptionPane.showMessageDialog(App.get(),
                Messages.getString(multi ? "GraphAnalysis.MultiGraphError" : "GraphAnalysis.CaseGraphError"), "Error",
                JOptionPane.ERROR_MESSAGE);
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
                return graphGenerator.generate(this, new File(graphHome, GraphTask.DB_DATA_DIR), csvDirs);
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
