package iped.engine.graph;

import java.io.File;

import com.arcadedb.database.DatabaseFactory;
import com.arcadedb.log.LogManager;

/**
 * Access to the embedded graph database, ArcadeDB.
 */
final class GraphDatabase {

    static {
        // send the log of the database to the log of IPED: it must be set before the
        // first use of the database, which otherwise configures java.util.logging
        System.setProperty(LogManager.LOG_IMPL_PROPERTY, "slf4j");
    }

    private GraphDatabase() {
    }

    /**
     * @param dbDir
     *            folder of the database
     * @return the factory used to create or to open the database
     */
    static DatabaseFactory getFactory(File dbDir) {
        return new DatabaseFactory(dbDir.getAbsolutePath());
    }

}
