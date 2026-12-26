package iped.engine.graph;

import java.io.File;
import java.io.IOException;

import org.neo4j.graphdb.GraphDatabaseService;
import org.neo4j.graphdb.Transaction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.engine.config.ConfigurationManager;
import iped.engine.config.LocalConfig;
import iped.engine.graph.GraphImportRunner.ImportListener;

public class GraphGenerator {

    private static Logger LOGGER = LoggerFactory.getLogger(GraphGenerator.class);

    public boolean generate(File output, File... input) throws IOException {
        return this.generate(null, output, input);
    }

    public boolean generate(ImportListener listener, File output, File... input) throws IOException {
        boolean imported = importDB(listener, output, input);

        if (imported) {
            runPostImportOps(output);
        }

        return imported;
    }

    private void runPostImportOps(File output) throws IOException {
        GraphService graphService = null;
        try {
            graphService = GraphServiceFactoryImpl.getInstance().getGraphService();
            graphService.start(output);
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

    private boolean importDB(ImportListener listener, File output, File... input) {
        try {
            LocalConfig localConfig = ConfigurationManager.get().findObject(LocalConfig.class);
            GraphImportRunner runner = new GraphImportRunner(listener, input);
            runner.run(output, GraphTask.DB_NAME, localConfig.isOutputOnSSD());
            return true;
        } catch (Exception e) {
            LOGGER.error("Error generating database.", e);
            return false;
        }
    }

    public void runPostGenerationStatements(GraphService graphService, GraphConfiguration config) {
        long start = System.currentTimeMillis();
        LOGGER.info("Running post generation statements.");
        GraphDatabaseService graphDB = graphService.getGraphDb();
        Transaction tx = null;
        try {
            tx = graphDB.beginTx();

            for (String stmt : config.getPostGenerationStatements()) {
                LOGGER.info("Running {}", stmt);
                tx.execute(stmt);
            }

            tx.commit();
        } finally {
            tx.close();
        }
        LOGGER.info("Finished running post generation statements in " + (System.currentTimeMillis() - start) + "ms.");
    }

}
