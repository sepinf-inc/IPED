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

import static org.apache.tika.parser.sqlite3.SQLite3Parser.SQLITE_APPLICATION_ID;
import static org.apache.tika.parser.sqlite3.SQLite3Parser.SQLITE_USER_VERSION;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.sqlite.SQLiteConfig;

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

    protected static final String SQLITE_CLASS_NAME = "org.sqlite.JDBC"; //$NON-NLS-1$

    private static final byte[] HEADER_START = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    private static final int USER_VERSION_OFFSET = 60;
    private static final int APPLICATION_ID_OFFSET = 68;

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

    /**
     * @param metadata
     *            metadata of the item being parsed, or null if the database is another item
     */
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
            final File tempDB;
            File tikaFile = TikaInputStream.get(stream, tmp, null).getFile();
            if (metadata != null) {
                addHeaderMetadata(tikaFile, metadata);
            }
            if (!IOUtil.isTemporaryFile(tikaFile)) {
                File tempFile = Files.createTempFile("sqlite_tmp", ".db").toFile();
                tmp.addResource(() -> {
                    tempFile.delete();
                });
                IOUtil.copyFile(tikaFile, tempFile);
                tempDB = tempFile;
            } else {
                tempDB = tikaFile;
            }

            exportWalLog(tempDB, context, tmp);
            exportRollbackJournal(tempDB, context, tmp);

            SQLiteConfig config = new SQLiteConfig();
            // don't set this: see #1186
            // config.setReadOnly(true);

            String connectionString = getConnectionString(tempDB);
            connection = config.createConnection(connectionString);

            connection = new DelegatingConnection(connection) {
                @Override
                public void close() throws SQLException {
                    super.close();
                    try {
                        tmp.close();
                        String absPath = tempDB.getAbsolutePath();
                        Files.deleteIfExists(Paths.get(absPath + "-wal"));
                        Files.deleteIfExists(Paths.get(absPath + "-shm"));
                        Files.deleteIfExists(Paths.get(absPath + "-journal"));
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

    /**
     * Adds the values set by the application that owns the database. They are read from the file header, so they are
     * also added if the database can not be opened. They are decimal, as returned by SQLite, but Tika uses base 16.
     */
    private static void addHeaderMetadata(File dbFile, Metadata metadata) throws IOException {
        byte[] header;
        try (InputStream is = Files.newInputStream(dbFile.toPath())) {
            header = is.readNBytes(APPLICATION_ID_OFFSET + Integer.BYTES);
        }
        if (header.length < APPLICATION_ID_OFFSET + Integer.BYTES
                || !Arrays.equals(header, 0, HEADER_START.length, HEADER_START, 0, HEADER_START.length)) {
            return;
        }
        ByteBuffer buffer = ByteBuffer.wrap(header);
        metadata.set(SQLITE_USER_VERSION, Integer.toString(buffer.getInt(USER_VERSION_OFFSET)));
        metadata.set(SQLITE_APPLICATION_ID, Integer.toString(buffer.getInt(APPLICATION_ID_OFFSET)));
    }

    /**
     * Returns a file to read the raw content of the database being parsed, with its WAL and its rollback journal
     * next to it, e.g. to recover deleted records. The temporary file of the database can not be used for that after
     * a connection was opened: closing it applies the WAL to the database file, overwriting old content of its
     * pages, and deletes the WAL. So, if there is a WAL or a journal, a copy of the database is returned. It is
     * deleted with the given temporary resources.
     */
    protected static File getFileForRecovery(File dbFile, ParseContext context, TemporaryResources tmp) throws IOException {
        if (!IOUtil.isTemporaryFile(dbFile)) {
            // the original file: connections use a copy of it
            return dbFile;
        }
        File copy = Files.createTempFile("sqlite_recovery", ".db").toFile();
        tmp.addResource(() -> copy.delete());
        boolean hasRelatedFile = false;
        for (File file : new File[] { exportWalLog(copy, context, tmp), exportRollbackJournal(copy, context, tmp) }) {
            if (file != null) {
                tmp.addResource(() -> file.delete());
                hasRelatedFile = true;
            }
        }
        if (!hasRelatedFile) {
            return dbFile;
        }
        IOUtil.copyFile(dbFile, copy);
        return copy;
    }

    private static File exportWalLog(File dbFile, ParseContext context, TemporaryResources tmp) {
        return exportRelatedFile(dbFile, "-wal", context, tmp);
    }
    
    private static File exportRollbackJournal(File dbFile, ParseContext context, TemporaryResources tmp) {
        return exportRelatedFile(dbFile, "-journal", context, tmp);
    }
    
    private static File exportRelatedFile(File theFile, String suffix, ParseContext context, TemporaryResources tmp) {
        IItemSearcher searcher = context.get(IItemSearcher.class);
        if (searcher != null) {
            IItemReader parsingItem = context.get(IItemReader.class);
            if (parsingItem != null) {
                String parsingFilePath = parsingItem.getPath();
                String relatedFileName = parsingItem.getName() + suffix;
                IItemReader relatedItem = findRelatedFile(searcher, parsingItem, parsingFilePath + suffix, relatedFileName);
                if (relatedItem == null) {
                    // A database UFED decrypted is kept in a folder with the path of the
                    // encrypted one, and so is its log: app.db/app.db.decrypted and
                    // app.db-wal/app.db.decrypted-wal
                    String path = parsingFilePath.replace('\\', '/');
                    int folder = path.lastIndexOf('/');
                    if (folder > 0)
                        relatedItem = findRelatedFile(searcher, parsingItem,
                                path.substring(0, folder) + suffix + "/" + relatedFileName, relatedFileName);
                }
                if (relatedItem != null) {
                    File relatedFileTemp = new File(theFile.getAbsolutePath() + suffix);
                    try {
                        IOUtil.copyItemToPath(relatedItem, relatedFileTemp.toPath());
                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                    return relatedFileTemp;
                }
            }
        }
        return null;
    }

    private static IItemReader findRelatedFile(IItemSearcher searcher, IItemReader parsingItem, String path,
            String relatedFileName) {
        String relatedFileQuery = BasicProps.PATH + ":\"" + searcher.escapeQuery(path) + "\"";
        IItemReader relatedItem = null;
        // Pick the journal/wal, prioritizing the same deleted status.
        for (IItemReader item : searcher.search(relatedFileQuery)) {
            if (item.isDir() || !relatedFileName.equalsIgnoreCase(item.getName())) {
                // Ignore folders or items with name that doesn't match SQLite name (see #1791)
                continue;
            }
            if (relatedItem == null || item.isDeleted() == parsingItem.isDeleted()) {
                relatedItem = item;
            }
        }
        return relatedItem;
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
