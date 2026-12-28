package iped.parsers.sqlite;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;

import fqlite.base.Base;
import fqlite.base.Global;
import fqlite.base.Job;
import fqlite.base.SqliteRow;
import fqlite.descriptor.TableDescriptor;

public class SQLiteUndelete {
    private Path sqliteFile = null;
    private Path walFile = null;
    private Path rollbackJournalFile = null;
    private final Set<String> tablesToRecover = new HashSet<>();
    private final Map<String, SQLiteRecordValidator> recordValidators = new HashMap<>();
    private boolean recoverOnlyDeletedRecords = true;
    private final Set<String> tablesToRecoverOnlyDeleted = new HashSet<>();

    /**
     * @param sqliteFile
     *            the database. Its WAL and its rollback journal are read too, if they are next to it, with the
     *            suffixes of {@link SQLite3DBParser#exportFilesForRecovery} or with the ones of SQLite.
     */
    public SQLiteUndelete(Path sqliteFile) {
        this.sqliteFile = sqliteFile;
        this.walFile = findRelatedFile(sqliteFile, SQLite3DBParser.RECOVERY_WAL_SUFFIX, "-wal");
        this.rollbackJournalFile = findRelatedFile(sqliteFile, SQLite3DBParser.RECOVERY_JOURNAL_SUFFIX, "-journal");
    }

    private static Path findRelatedFile(Path sqliteFile, String... suffixes) {
        for (String suffix : suffixes) {
            Path file = sqliteFile.resolveSibling(sqliteFile.getFileName().toString() + suffix);
            if (Files.exists(file)) {
                return file;
            }
        }
        return null;
    }

    public void addRecordValidator(String tableName, SQLiteRecordValidator validator) {
        recordValidators.put(tableName, validator);
    }

    public void addTableToRecover(String tableName) {
        tablesToRecover.add(tableName);
    }

    public void setRecoverOnlyDeletedRecords(boolean recoverOnlyDeletedRecords) {
        this.recoverOnlyDeletedRecords = recoverOnlyDeletedRecords;
    }

    public boolean getRecoverOnlyDeletedRecords() {
        return recoverOnlyDeletedRecords;
    }

    public void addTableToRecoverOnlyDeleted(String tableName) {
        tablesToRecoverOnlyDeleted.add(tableName);
    }

    public Map<String, SQLiteUndeleteTable> undeleteData() throws InterruptedException, ExecutionException, IOException {
        Map<String, SQLiteUndeleteTable> result = null;

        Job job = new Job();
        job.setPath(sqliteFile.toString());
        if (null != walFile) {
            job.setWALPath(walFile.toString());
            job.readWAL = true;
        }
        if (null != rollbackJournalFile) {
            job.setRollbackJournalPath(rollbackJournalFile.toString());
            job.readRollbackJournal = true;
        }

        Global.LOGLEVEL = Base.NONE;
        Job.LOGLEVEL = Base.NONE;
        Global.CONVERT_DATETIME = false;
        Global.numberofThreads = 0;

        // recover only deleted records
        job.recoverOnlyDeletedRecords = recoverOnlyDeletedRecords;
        job.collectInternalRows = false;
        // records of other tables are dropped as soon as they are found, saving memory
        // (an empty set means all tables)
        job.setTablesOfInterest(tablesToRecover);
        result = new HashMap<>();

        
        if (job.processDB() == 0) {
            for (TableDescriptor td : job.headers.values()) {
                if (td.columnnames != null) {
                    if (tablesToRecover.isEmpty() || tablesToRecover.contains(td.getName())) {
                        SQLiteUndeleteTable table = new SQLiteUndeleteTable(td.columnnames);
                        table.setTableName(td.getName());
                        SQLiteRecordValidator validator = recordValidators.get(td.getName());
                        for (SqliteRow row : job.getRowsForTable(td.getName())) {
                            if (shouldRecoverRow(row, td.getName())) {
                                if (validator == null || validator.validateRecord(row)) {
                                    table.getTableRows().add(row);
                                }
                            }
                        }
                        result.put(td.getName(), table);
                    }
                }
            }
        }
        return result;
    }

    private boolean shouldRecoverRow(SqliteRow row, String tableName) {
        if (row.isDeletedRow()) {
            return true;
        }
        
        if (!recoverOnlyDeletedRecords) {
            if (!tablesToRecoverOnlyDeleted.contains(tableName)) {
                return true;
            }
        }

        return false;
    }

}
