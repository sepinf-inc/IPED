package iped.engine.graph;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.arcadedb.database.Database;
import com.arcadedb.database.RID;
import com.arcadedb.graph.MutableVertex;
import com.arcadedb.graph.Vertex;
import com.arcadedb.query.sql.executor.Result;
import com.arcadedb.query.sql.executor.ResultSet;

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
    private static final String EVIDENCE_LABEL = "EVIDENCIA";

    private static final Pattern HASH_LIKE_CONTACT = Pattern
            .compile("[a-zA-Z0-9]{8}-[a-zA-Z0-9]{4}-[a-zA-Z0-9]{4}-[a-zA-Z0-9]{4}-[a-zA-Z0-9]{12}");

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
            groupContacts(graphService, config);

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

    private void groupContacts(GraphService graphService, GraphConfiguration config, String label) {
        Database database = ((GraphServiceImpl) graphService).getDatabase();
        if (!database.getSchema().existsType(label) || !database.getSchema().existsType(EVIDENCE_LABEL)) {
            // no node to group
            return;
        }
        String relationship = config.getDefaultRelationship();
        database.getSchema().getOrCreateVertexType(GraphConfiguration.CONTACT_GROUP_LABEL);
        database.getSchema().getOrCreateEdgeType(relationship);

        String query = "MATCH (c: " + label + ")--(n:" + EVIDENCE_LABEL + " {category:'Contatos'})--(in:"
                + EVIDENCE_LABEL + " {source:'UfedXmlReader'}) WHERE NOT (n.name ENDS WITH 'sqlite') "
                + "RETURN in as input, n.name as name, n as evidence, c as con ORDER BY c.nodeId";

        LOGGER.info("Grouping " + label + " contacts.");

        database.transaction(() -> {
            // read before the groups are created: they must not change the result being read
            List<Result> rows = new ArrayList<>();
            try (ResultSet result = database.query(CYPHER, query)) {
                while (result.hasNext()) {
                    rows.add(result.next());
                }
            }

            Vertex currentContact = null;
            String currentName = null;
            Map<RID, Vertex> inputs = new HashMap<>();
            Map<RID, Vertex> evidences = new HashMap<>();

            int count = 0;

            for (Result cols : rows) {
                Vertex contact = cols.getProperty("con");

                if (currentContact != null && !contact.getIdentity().equals(currentContact.getIdentity())) {
                    List<String> groupedIds = new ArrayList<>();
                    for (RID id : evidences.keySet()) {
                        groupedIds.add(id.toString());
                    }
                    MutableVertex newGroup = database.newVertex(GraphConfiguration.CONTACT_GROUP_LABEL);
                    newGroup.set("name", currentName);
                    newGroup.set("isGroup", true);
                    newGroup.set("groupedIds", groupedIds);
                    newGroup.save();

                    for (Vertex inputNode : inputs.values()) {
                        inputNode.newEdge(relationship, newGroup);
                    }

                    for (Vertex evidence : evidences.values()) {
                        newGroup.newEdge(relationship, evidence);
                    }

                    newGroup.newEdge(relationship, currentContact);

                    currentName = null;
                    currentContact = null;
                    inputs.clear();
                    evidences.clear();
                }

                Vertex input = cols.getProperty("input");
                inputs.put(input.getIdentity(), input);

                Vertex evidence = cols.getProperty("evidence");
                inputs.put(evidence.getIdentity(), evidence);

                String name = getName((String) cols.getProperty("name"));
                if (currentName == null || (name.length() > currentName.length() && !isHashLikeContact(name))) {
                    currentName = name;
                }

                currentContact = contact;
                count++;

                if (count % 1000 == 0) {
                    LOGGER.info("Grouped " + count + " " + label + " contacts.");
                }
            }

            LOGGER.info("Grouped " + count + " " + label + " contacts.");
        });
    }

    public void groupContacts(GraphService graphService, GraphConfiguration config) {
        groupContacts(graphService, config, "TELEFONE");
        groupContacts(graphService, config, "EMAIL");
        groupContacts(graphService, config, "FACEBOOK");
    }

    private boolean isHashLikeContact(String name) {
        return HASH_LIKE_CONTACT.matcher(name).matches();
    }

    private String getName(String name) {

        String[] split = name.split("_|:", 2);

        if (split.length > 1) {
            name = split[1];
        }

        return name.trim();
    }

}
