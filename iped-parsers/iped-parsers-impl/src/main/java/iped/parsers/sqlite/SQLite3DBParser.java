package iped.parsers.sqlite;
/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteErrorCode;

import iped.data.IItemReader;
import iped.parsers.jdbc.AbstractDBParser;
import iped.parsers.jdbc.JDBCTableReader;
import iped.parsers.util.DelegatingConnection;
import iped.properties.BasicProps;
import iped.search.IItemSearcher;
import iped.utils.IOUtil;

/**
 * This is the implementation of the db parser for SQLite.
 * <p>
 * This parser is internal only; it should not be registered in the services
 * file or configured in the TikaConfig xml file.
 */
@SuppressWarnings("serial")
public class SQLite3DBParser extends AbstractDBParser {

    private static final String WAL_SUFFIX = "-wal";
    private static final String SHM_SUFFIX = "-shm";
    private static final String JOURNAL_SUFFIX = "-journal";

    // files that SQLite reads and creates next to the database file
    private static final String[] RELATED_FILE_SUFFIXES = { WAL_SUFFIX, SHM_SUFFIX, JOURNAL_SUFFIX };

    // see exportFilesForRecovery()
    static final String RECOVERY_WAL_SUFFIX = "-recovery-wal";
    static final String RECOVERY_JOURNAL_SUFFIX = "-recovery-journal";

    protected static final String SQLITE_CLASS_NAME = "org.sqlite.JDBC"; //$NON-NLS-1$
    private boolean isApple;

    /**
     *
     * @param context
     *            context
     * @return null (always)
     */
    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return null;
    }

    @Override
    protected Connection getConnection(InputStream stream, Metadata metadata, ParseContext context) throws IOException {
        Connection connection = null;
        try {
            Class.forName(getJDBCClassName());
        } catch (ClassNotFoundException e) {
            throw new IOException(e);
        }
        TemporaryResources tmp = new TemporaryResources();
        try {
            File tikaFile = TikaInputStream.get(stream, tmp, null).getFile();
            File dbFile = tikaFile;
            if (!IOUtil.isTemporaryFile(tikaFile)) {
                // the original file: files are not created next to it
                dbFile = copyToTempFile(tikaFile, tmp);
            }
            exportWalLog(dbFile, context, tmp);
            exportRollbackJournal(dbFile, context, tmp);

            // A read only connection reads the WAL and does not apply it to the database
            // file when it is closed, so the temp file of the item is not changed: other
            // tasks read it after the parsing and it must keep the content of the evidence.
            connection = createConnection(dbFile, true);
            if (needsWriteAccess(connection)) {
                // e.g. a hot journal, that is rolled back into the database file (#1186)
                connection.close();
                if (dbFile == tikaFile) {
                    dbFile = copyToTempFile(tikaFile, tmp);
                    for (String suffix : RELATED_FILE_SUFFIXES) {
                        Path related = Paths.get(tikaFile.getAbsolutePath() + suffix);
                        if (suffix.equals(SHM_SUFFIX)) {
                            Files.deleteIfExists(related);
                        } else if (Files.exists(related)) {
                            Files.move(related, Paths.get(dbFile.getAbsolutePath() + suffix), StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                }
                connection = createConnection(dbFile, false);
            }

            final File tempDB = dbFile;
            connection = new DelegatingConnection(connection) {
                @Override
                public void close() throws SQLException {
                    super.close();
                    try {
                        tmp.close();
                        // a read only connection does not delete the WAL
                        for (String suffix : RELATED_FILE_SUFFIXES) {
                            Files.deleteIfExists(Paths.get(tempDB.getAbsolutePath() + suffix));
                        }
                    } catch (Exception e) {
                        // don't propagate temp files deleting errors
                        e.printStackTrace();
                    }
                }
            };

            isApple = AppleORMUtils.isAppleORMMetadata(connection);

        } catch (SQLException e) {
            throw new IOException(e.getMessage());
        }
        return connection;
    }

    private Connection createConnection(File dbFile, boolean readOnly) throws IOException, SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(readOnly);
        return config.createConnection(getConnectionString(dbFile));
    }

    private static File copyToTempFile(File dbFile, TemporaryResources tmp) throws IOException {
        File copy = Files.createTempFile("sqlite_tmp", ".db").toFile();
        tmp.addResource(() -> copy.delete());
        IOUtil.copyFile(dbFile, copy);
        return copy;
    }

    /**
     * Tells if a read only connection can not read the database, because SQLite has
     * to change the database file first.
     */
    private static boolean needsWriteAccess(Connection connection) {
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT count(*) FROM sqlite_master")) {
            rs.next();
            return false;
        } catch (SQLException e) {
            // the low byte is the primary code of the extended ones, like SQLITE_READONLY_ROLLBACK
            return (e.getErrorCode() & 0xFF) == SQLiteErrorCode.SQLITE_READONLY.code;
        }
    }

    /**
     * Puts copies of the WAL and of the rollback journal of the database being parsed next to its temporary file, for
     * {@link SQLiteUndelete} to read the raw content of the three files, e.g. to recover deleted records. They have
     * suffixes of their own, because the connections put and delete files with the suffixes of SQLite there. The
     * database is not copied: the connections do not change its temporary file. The files are deleted with the given
     * temporary resources.
     */
    protected static void exportFilesForRecovery(File dbFile, ParseContext context, TemporaryResources tmp) {
        if (!IOUtil.isTemporaryFile(dbFile)) {
            // the original file, that has its WAL and its journal next to it
            return;
        }
        String[][] suffixes = { { WAL_SUFFIX, RECOVERY_WAL_SUFFIX }, { JOURNAL_SUFFIX, RECOVERY_JOURNAL_SUFFIX } };
        for (String[] suffix : suffixes) {
            File file = exportRelatedFile(dbFile, suffix[0], suffix[1], context);
            if (file != null) {
                tmp.addResource(() -> file.delete());
            }
        }
    }

    private static File exportWalLog(File dbFile, ParseContext context, TemporaryResources tmp) {
        return exportRelatedFile(dbFile, WAL_SUFFIX, WAL_SUFFIX, context);
    }

    private static File exportRollbackJournal(File dbFile, ParseContext context, TemporaryResources tmp) {
        return exportRelatedFile(dbFile, JOURNAL_SUFFIX, JOURNAL_SUFFIX, context);
    }

    /**
     * Copies the item with the name of the item being parsed plus the suffix, if there is one, to a file with the
     * name of the given file plus the target suffix.
     */
    private static File exportRelatedFile(File theFile, String suffix, String targetSuffix, ParseContext context) {
        IItemSearcher searcher = context.get(IItemSearcher.class);
        if (searcher != null) {
            IItemReader parsingItem = context.get(IItemReader.class);
            if (parsingItem != null) {
                String parsingFilePath = parsingItem.getPath();
                String relatedFileName = parsingItem.getName() + suffix;
                String relatedFileQuery = BasicProps.PATH + ":\"" + searcher.escapeQuery(parsingFilePath + suffix) + "\"";
                List<IItemReader> items = searcher.search(relatedFileQuery);
                if (items.size() > 0) {
                    IItemReader relatedItem = null;
                    // Pick the journal/wal, prioritizing the same deleted status.
                    for (IItemReader item : items) {
                        if (item.isDir() || !relatedFileName.equalsIgnoreCase(item.getName())) {
                            // Ignore folders or items with name that doesn't match SQLite name (see #1791)
                            continue;
                        }
                        if (relatedItem == null || item.isDeleted() == parsingItem.isDeleted()) {
                            relatedItem = item;
                        }
                    }
                    if (relatedItem != null) {
                        File relatedFileTemp = new File(theFile.getAbsolutePath() + targetSuffix);
                        try {
                            IOUtil.copyItemToPath(relatedItem, relatedFileTemp.toPath());
                        } catch (IOException e) {
                            e.printStackTrace();
                        }
                        return relatedFileTemp;
                    }
                }
            }
        }
        return null;
    }

    @Override
    protected String getConnectionString(InputStream stream, Metadata metadata, ParseContext context)
            throws IOException {
        throw new RuntimeException("Not Implemented"); //$NON-NLS-1$
    }

    protected String getConnectionString(File dbFile) throws IOException {
        return "jdbc:sqlite:" + dbFile.getAbsolutePath(); //$NON-NLS-1$
    }

    @Override
    protected String getJDBCClassName() {
        return SQLITE_CLASS_NAME;
    }

    @Override
    protected List<String> getTableNames(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException {
        List<String> tableNames = new ArrayList<String>();

        Statement st = null;
        try {
            st = connection.createStatement();
            String sql = "SELECT name FROM sqlite_master WHERE type='table'"; //$NON-NLS-1$
            ResultSet rs = st.executeQuery(sql);

            while (rs.next()) {
                tableNames.add(rs.getString(1));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return tableNames;
    }

    @Override
    public JDBCTableReader getTableReader(Connection connection, String tableName, ParseContext context) {
        return new SQLite3TableReader(connection, tableName, context, this);
    }

    public static boolean checkIfColumnExists(Connection connection, String table, String column) throws SQLException  {
        String query = "SELECT name FROM pragma_table_info('" + table + "')";
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(query)) {
            while (rs.next()) {
                if (rs.getString(1).equals(column)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean containsTable(String table, Connection connection) throws SQLException {
        SQLite3DBParser parser = new SQLite3DBParser();
        return parser.getTableNames(connection, null, null).contains(table);
    }

    public static String getStringIfExists(ResultSet rs, String col) throws SQLException {
        int colIdx;
        String result = null;
        try {
            colIdx = rs.findColumn(col);
            result = rs.getString(colIdx);

        } catch (SQLException e) {
            if (!e.toString().contains("no such column"))
                throw e;
        }
        return result;
    }
    
    public static int getIntIfExists(ResultSet rs, String col) throws SQLException {
        int colIdx;
        int result = 0;
        try {
            colIdx = rs.findColumn(col);
            result = rs.getInt(colIdx);

        } catch (SQLException e) {
            if (!e.toString().contains("no such column"))
                throw e;
        }
        return result;
    }

    public boolean isAppleORM() {
        return isApple;
    }

}
