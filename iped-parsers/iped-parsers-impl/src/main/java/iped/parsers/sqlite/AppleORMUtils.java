package iped.parsers.sqlite;

import java.sql.Connection;
import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AppleORMUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(AppleORMUtils.class);

    /**
     * Checks if the database is an Apple Core Data store, which always has the
     * Z_METADATA and Z_PRIMARYKEY tables.
     */
    public static boolean isAppleORMMetadata(Connection connection) {
        try {
            return SQLite3DBParser.containsTable("Z_METADATA", connection)
                    && SQLite3DBParser.containsTable("Z_PRIMARYKEY", connection);
        } catch (SQLException e) {
            LOGGER.warn("Error checking if database is an Apple Core Data store", e);
            return false;
        }
    }
}
