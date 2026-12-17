package iped.parsers.jdbc;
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

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.config.Field;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.metadata.Database;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.standard.StandardParser;
import iped.parsers.util.MetadataUtil;
import iped.properties.ExtraProperties;
import iped.utils.tika.IpedMetadata;

/**
 * Abstract class that handles iterating through tables within a database.
 */
public abstract class AbstractDBParser extends AbstractParser {

    private static final long serialVersionUID = 1L;

	private final static byte[] EMPTY_BYTE_ARR = new byte[0];

    public static final MediaType TABLE_REPORT = MediaType.application("x-database-table");

    public static final int HTML_MAX_ROWS = Integer.MAX_VALUE;

    /**
     * Default number of table rows in each table item. Zero or less means no
     * split.
     */
    public static final int DEFAULT_TABLE_ROWS_PER_ITEM = 500;

    public static final String DATABASEDATECOLUMN_PREFIX = "databaseDate"
            + TikaCoreProperties.NAMESPACE_PREFIX_DELIMITER;

    public static final String TABLE_NAME = Database.PREFIX + "tableName";

    public static final String COLUMN_COUNT = Database.PREFIX + "columnCount";

    public static final String ROW_COUNT = Database.PREFIX + "rowCount";

    static {
        // Table reports are HTML, but their metadata should not get the html prefix
        MetadataUtil.addCustomMetadataPrefix(Database.PREFIX);
        MetadataUtil.addCustomMetadataPrefix(DATABASEDATECOLUMN_PREFIX);
    }

    private Connection connection;
    private int tableRowsPerItem = DEFAULT_TABLE_ROWS_PER_ITEM;

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return null;
    }

    @Field
    public void setTableRowsPerItem(int value) {
        this.tableRowsPerItem = value;
    }

    private int parseTables(ContentHandler handler, ParseContext context, JDBCTableReader reader)
            throws SAXException, IOException, SQLException {

        TableReportGenerator trg = new TableReportGenerator(reader);
        int table_fragment = 0;
        TemporaryResources tmp = new TemporaryResources();
        int maxRows = tableRowsPerItem > 0 ? tableRowsPerItem : HTML_MAX_ROWS;

        // number of digits of the fragment suffix, so fragments are sorted by name
        int digits = 1;
        if (tableRowsPerItem > 0) {
            long count = reader.countRows();
            if (count > 0) {
                digits = Long.toString((count + maxRows - 1) / maxRows).length();
            }
        }

        boolean hasNext = true;
        do {
            EmbeddedDocumentExtractor extractor = context.get(EmbeddedDocumentExtractor.class,
                    new ParsingEmbeddedDocumentExtractor(context));
            IpedMetadata tableM = new IpedMetadata();
            try (InputStream is = trg.createHtmlReport(maxRows, handler, context, tmp, tableM)) {
                ++table_fragment;
                hasNext = trg.hasNext();
                String title = reader.getTableName();
                if (hasNext || table_fragment > 1) {
                    title += "_" + StringUtils.leftPad(Integer.toString(table_fragment), digits, '0');
                }
                tableM.set(TikaCoreProperties.TITLE, title);
                tableM.set(StandardParser.INDEXER_CONTENT_TYPE, TABLE_REPORT.toString());
                tableM.set(TABLE_NAME, reader.getTableName());
                tableM.set(COLUMN_COUNT, Integer.toString(trg.getCols()));
                tableM.set(ROW_COUNT, Integer.toString(trg.getRows()));
                tableM.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                extractor.parseEmbedded(is, handler, tableM, false);
            }
        } while (hasNext);

        return trg.getTotRows();
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        connection = getConnection(stream, metadata, context);
        XHTMLContentHandler xHandler = null;
        List<String> tableNames = null;
        try {
            tableNames = getTableNames(connection, metadata, context);
            for (String tableName : tableNames) {
                // add table names to parent metadata
                metadata.add(TABLE_NAME, tableName);
            }
            xHandler = new XHTMLContentHandler(handler, metadata);
            xHandler.startDocument();

            xHandler.startElement("head"); //$NON-NLS-1$
            xHandler.startElement("style"); //$NON-NLS-1$
            xHandler.characters("table {border-collapse: collapse;} table, td, th {border: 1px solid black;}"); //$NON-NLS-1$
            xHandler.endElement("style"); //$NON-NLS-1$
            xHandler.endElement("head"); //$NON-NLS-1$

            xHandler.startElement("table");
            xHandler.startElement("theader");

            xHandler.startElement("tr");

            xHandler.startElement("th");
            xHandler.characters("Name");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("Cols");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("Rows");
            xHandler.endElement("th");

            xHandler.endElement("tr");

            xHandler.endElement("theader");

            for (String tableName : tableNames) {
                JDBCTableReader reader = getTableReader(connection, tableName, context);
                int row_count = parseTables(xHandler, context, reader);
                xHandler.startElement("tr");

                xHandler.startElement("td");
                xHandler.characters(tableName);
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(Integer.toString(reader.getHeaders().size()));
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(Integer.toString(row_count));
                xHandler.endElement("td");

                xHandler.endElement("tr");
                reader.closeReader();
            }
        } catch (SQLException e) {
            throw new TikaException("SQLite parsing exception", e); //$NON-NLS-1$

        } finally {
            if (xHandler != null)
                xHandler.endDocument();
            try {
                close();
            } catch (Exception e) {
                // swallow
            }
        }
    }

    protected static EmbeddedDocumentExtractor getEmbeddedDocumentExtractor(ParseContext context) {
        return context.get(EmbeddedDocumentExtractor.class, new ParsingEmbeddedDocumentExtractor(context));
    }

    /**
     * Override this for any special handling of closing the connection.
     *
     * @throws java.sql.SQLException
     * @throws java.io.IOException
     */
    protected void close() throws SQLException, IOException {
        connection.close();
    }

    /**
     * Override this for special configuration of the connection, such as limiting
     * the number of rows to be held in memory.
     *
     * @param stream
     *            stream to use
     * @param metadata
     *            metadata that could be used in parameterizing the connection
     * @param context
     *            parsecontext that could be used in parameterizing the connection
     * @return connection
     * @throws java.io.IOException
     * @throws org.apache.tika.exception.TikaException
     */
    protected Connection getConnection(InputStream stream, Metadata metadata, ParseContext context)
            throws IOException, TikaException {
        String connectionString = getConnectionString(stream, metadata, context);

        Connection connection = null;
        try {
            Class.forName(getJDBCClassName());
        } catch (ClassNotFoundException e) {
            throw new TikaException(e.getMessage());
        }
        try {
            connection = DriverManager.getConnection(connectionString);
        } catch (SQLException e) {
            throw new IOException(e);
        }
        return connection;
    }

    /**
     * Implement for db specific connection information, e.g.
     * "jdbc:sqlite:/docs/mydb.db"
     * <p>
     * Include any optimization settings, user name, password, etc.
     * <p>
     * 
     * @param stream
     *            stream for processing
     * @param metadata
     *            metadata might be useful in determining connection info
     * @param parseContext
     *            context to use to help create connectionString
     * @return connection string to be used by {@link #getConnection}.
     * @throws java.io.IOException
     */
    abstract protected String getConnectionString(InputStream stream, Metadata metadata, ParseContext parseContext)
            throws IOException;

    /**
     * JDBC class name, e.g. org.sqlite.JDBC
     * 
     * @return jdbc class name
     */
    abstract protected String getJDBCClassName();

    /**
     *
     * Returns the names of the tables to process
     *
     * @param connection
     *            Connection to use to make the sql call(s) to get the names of the
     *            tables
     * @param metadata
     *            Metadata to use (potentially) in decision about which tables to
     *            extract
     * @param context
     *            ParseContext to use (potentially) in decision about which tables
     *            to extract
     * @return
     * @throws java.sql.SQLException
     */
    abstract protected List<String> getTableNames(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException;

    /**
     * Given a connection and a table name, return the JDBCTableReader for this db.
     *
     * @param connection
     * @param tableName
     * @return
     */
    abstract protected JDBCTableReader getTableReader(Connection connection, String tableName,
            ParseContext parseContext);

}
