package iped.engine.graph;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.arcadedb.database.Database;

import iped.engine.config.ConfigurationManager;
import iped.engine.graph.GraphImportRunner.ImportListener;
import iped.utils.IOUtil;

public class GraphGenerator {

    private static Logger LOGGER = LoggerFactory.getLogger(GraphGenerator.class);

    /**
     * Prefix of the temporary folder where the database is created, next to its
     * final folder, which only exists after the database is complete.
     */
    static final String STAGING_PREFIX = "graph-import-";

    private static final String CYPHER = "opencypher";
    private volatile GraphImportRunner runner;
    private volatile boolean cancelled;

    /**
     * Creates the graph database from the CSVs of the input folders.
     *
     * @param output
     *            folder of the database, which must not exist
     * @return if the database was created: false if {@link #cancel()} was called
     */
    public boolean generate(File output, File... input) throws IOException {
        return this.generate(null, output, input);
    }

    public boolean generate(ImportListener listener, File output, File... input) throws IOException {
        Path target = output.toPath().toAbsolutePath();
        if (Files.exists(target)) {
            throw new IOException("Graph database already exists: " + target);
        }
        Path parent = Files.createDirectories(target.getParent());
        // left by an import that was interrupted, like when the process was killed
        File[] leftovers = parent.toFile().listFiles(f -> f.isDirectory() && f.getName().startsWith(STAGING_PREFIX));
        if (leftovers != null) {
            for (File leftover : leftovers) {
                IOUtil.deleteDirectory(leftover, false);
            }
        }
        Path staging = Files.createTempDirectory(parent, STAGING_PREFIX);
        File db = staging.resolve("db").toFile();
        try {
            GraphImportRunner runner = new GraphImportRunner(listener, input);
            this.runner = runner;
            if (cancelled) {
                runner.cancel();
            }
            if (!runner.run(db) || cancelled) {
                return false;
            }
            runPostImportOps(db);
            setDefaultPermissions(db);
            Files.move(db.toPath(), target, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } finally {
            try {
                IOUtil.deleteDirectory(staging.toFile(), false);
            } catch (IOException e) {
                LOGGER.warn("Could not remove temporary graph directory " + staging, e);
            }
        }
    }

    /**
     * Gives to the files of the database the permissions that a file created by
     * this process has. ArcadeDB creates some of them without permissions for
     * the group and for the other users, who then can't open the graph of a case
     * that they can read.
     */
    private static void setDefaultPermissions(File db) {
        try {
            if (Files.getFileAttributeView(db.toPath(), PosixFileAttributeView.class) == null) {
                return;
            }
            Path sample = Files.createFile(db.toPath().resolveSibling("permissions"));
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(sample);
            Files.delete(sample);
            File[] files = db.listFiles(File::isFile);
            if (files != null) {
                for (File file : files) {
                    if (!Files.getPosixFilePermissions(file.toPath()).containsAll(permissions)) {
                        Files.setPosixFilePermissions(file.toPath(), permissions);
                    }
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Could not set the permissions of the graph database files in " + db, e);
        }
    }

    /**
     * Stops the import of the CSVs and returns without waiting for it:
     * {@link #generate(ImportListener, File, File...)} removes what it created and
     * returns false. It has no effect after the CSVs were imported.
     */
    public void cancel() {
        cancelled = true;
        GraphImportRunner runner = this.runner;
        if (runner != null) {
            runner.cancel();
        }
    }

    void runPostImportOps(File output) throws IOException {
        GraphService graphService = null;
        try {
            graphService = GraphServiceFactoryImpl.getInstance().getGraphService();
            graphService.start(output, false);
            GraphConfiguration config = (GraphConfiguration) ConfigurationManager.get()
                    .findObject(GraphTaskConfig.class)
                    .getConfiguration();

            runPostGenerationStatements(graphService, config);

        } finally {
            if (graphService != null) {
                graphService.stop();
            }
        }
    }

    public void runPostGenerationStatements(GraphService graphService, GraphConfiguration config) {
        long start = System.currentTimeMillis();
        LOGGER.info("Running post generation statements.");
        Database database = ((GraphServiceImpl) graphService).getDatabase();
        for (String stmt : config.getPostGenerationStatements()) {
            LOGGER.info("Running {}", stmt);
            database.command(CYPHER, stmt).close();
        }
        LOGGER.info("Finished running post generation statements in " + (System.currentTimeMillis() - start) + "ms.");
    }

}
