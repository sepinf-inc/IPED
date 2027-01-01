package iped.engine.graph;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.GZIPInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.arcadedb.database.Database;
import com.arcadedb.database.DatabaseFactory;
import com.arcadedb.integration.importer.ImportCancelledException;
import com.arcadedb.integration.importer.Neo4jAdminCsvImporter;
import com.arcadedb.integration.importer.Neo4jAdminCsvImporter.Stats;

/**
 * Creates the graph database from the CSVs written by {@link GraphFileWriter}.
 * Each input folder has files that list its CSVs, with a line for each pair of
 * header and data files: "--nodes=header,data" or
 * "--relationships=header,data". These are arguments of the import tool of
 * neo4j, used by previous versions, so the CSVs of cases processed by them are
 * also read. The files may be compressed, as they are after the processing
 * finishes.
 */
public class GraphImportRunner {

    private static Logger LOGGER = LoggerFactory.getLogger(GraphImportRunner.class);

    public static final String ARGS_FILE_NAME = "import-tool-args";

    private static final String NODES_ARG = "--nodes=";
    private static final String RELATIONSHIPS_ARG = "--relationships=";

    private File[] inputs;
    private ImportListener listener;
    private volatile Neo4jAdminCsvImporter importer;
    private volatile boolean cancelled;

    public GraphImportRunner(ImportListener listener, File... inputFolders) {
        super();
        this.inputs = inputFolders;
        this.listener = listener;
    }

    public static interface ImportListener {

        public void output(String line);
    }

    /**
     * Creates the database and imports the CSVs of the input folders into it. A
     * node found again, in the same folder or in another one, is skipped.
     *
     * @param dbDir
     *            folder of the database, which must not exist
     * @return false if the import was cancelled: the database has a part of the
     *         graph and must be discarded
     */
    public boolean run(File dbDir) throws IOException {
        if (dbDir.exists()) {
            throw new IOException("Graph database already exists: " + dbDir.getAbsolutePath());
        }
        // checked before the database is created
        File[][] argsFiles = new File[inputs.length][];
        for (int i = 0; i < inputs.length; i++) {
            argsFiles[i] = inputs[i].listFiles(new ArgsFileFilter());
            if (argsFiles[i] == null) {
                throw new IOException("Could not list the graph CSVs in " + inputs[i].getAbsolutePath());
            }
        }
        output("Importing graph nodes and relationships...");
        try (DatabaseFactory factory = GraphDatabase.getFactory(dbDir);
                Database database = factory.create()) {

            Neo4jAdminCsvImporter importer = new Neo4jAdminCsvImporter(database) //
                    .charset(StandardCharsets.UTF_8) //
                    .ignoreEmptyStrings(true) //
                    .skipDuplicateNodes(true) //
                    // a relationship to a missing node is an error
                    .skipBadRelationships(false);
            this.importer = importer;
            if (cancelled) {
                importer.cancel();
            }

            int groups = 0;
            for (int i = 0; i < inputs.length; i++) {
                File input = inputs[i];
                for (File argsFile : argsFiles[i]) {
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(open(argsFile), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            line = line.trim();
                            if (line.startsWith(NODES_ARG)) {
                                importer.nodes(getFiles(input, line.substring(NODES_ARG.length())));
                                groups++;
                            } else if (line.startsWith(RELATIONSHIPS_ARG)) {
                                importer.relationships(getFiles(input, line.substring(RELATIONSHIPS_ARG.length())));
                                groups++;
                            }
                        }
                    }
                }
            }
            if (groups == 0) {
                LOGGER.warn("No graph CSV found, an empty graph database was created.");
                return !cancelled;
            }

            Stats stats = importer.run();
            output("Imported " + stats.nodes() + " nodes and " + stats.relationships() + " relationships in "
                    + stats.elapsedMillis() + "ms. Skipped " + stats.duplicateNodesSkipped() + " duplicate nodes, "
                    + stats.badNodesSkipped() + " bad nodes and " + stats.badRelationshipsSkipped()
                    + " bad relationships.");
            return true;

        } catch (ImportCancelledException e) {
            output("Graph import cancelled.");
            return false;
        } catch (RuntimeException e) {
            throw new IOException("Could not import graph database.", e);
        }
    }

    /**
     * Stops the import, running or not started yet, and returns without waiting
     * for it: {@link #run(File)} returns false. Relationships already written are
     * still linked to their nodes, which may take some seconds.
     */
    public void cancel() {
        cancelled = true;
        Neo4jAdminCsvImporter importer = this.importer;
        if (importer != null) {
            importer.cancel();
        }
    }

    private void output(String line) {
        LOGGER.info(line);
        if (listener != null) {
            listener.output(line);
        }
    }

    /**
     * @param names
     *            comma separated file names, relative to the folder
     */
    private static File[] getFiles(File folder, String names) throws IOException {
        String[] split = names.split(",");
        File[] files = new File[split.length];
        for (int i = 0; i < split.length; i++) {
            files[i] = new File(folder, split[i].trim());
            if (!files[i].exists()) {
                files[i] = new File(folder, split[i].trim() + GraphFileWriter.COMPRESSED_EXT);
            }
            if (!files[i].exists()) {
                throw new IOException("Graph CSV not found: " + new File(folder, split[i].trim()).getAbsolutePath());
            }
        }
        return files;
    }

    private static InputStream open(File file) throws IOException {
        InputStream in = Files.newInputStream(file.toPath());
        return file.getName().endsWith(GraphFileWriter.COMPRESSED_EXT) ? new GZIPInputStream(in) : in;
    }

    private static class ArgsFileFilter implements FileFilter {

        @Override
        public boolean accept(File pathname) {
            return pathname.isFile() && pathname.getName().startsWith(ARGS_FILE_NAME)
                    && !pathname.getName().equals(ARGS_FILE_NAME + ".txt");
        }

    }

}
