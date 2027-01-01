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
import java.sql.Blob;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import javax.swing.text.html.HTMLEditorKit.Parser;

import org.apache.commons.codec.binary.Hex;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.utils.IOUtil;
import iped.parsers.util.EmbeddedDocuments;

/**
 * General base class to iterate through rows of a JDBC table
 */
public class JDBCTableReader {

    private final Connection connection;
    private final String tableName;
    private ResultSet results = null;
    int rows = 0;
    private EmbeddedDocumentExtractor ex;
    private Date cellDate;
    private static Logger LOGGER = LoggerFactory.getLogger(JDBCTableReader.class);

    public JDBCTableReader(Connection connection, String tableName, ParseContext context) {
        this.connection = connection;
        this.tableName = tableName;
        this.ex = AbstractDBParser.getEmbeddedDocumentExtractor(context);
    }

    public boolean hasDateGuessed() {
        return false;
    }

    public String handleCell(ResultSet results, ResultSetMetaData rsmd, int i, ContentHandler handler,
            ParseContext context, int rows)
            throws SQLException, IOException, SAXException {
        String text = null;
        cellDate = null;

        int ct = rsmd.getColumnType(i);

        switch (ct) {
            case Types.BLOB:
                text = handleBlob(tableName, rsmd.getColumnName(i), rows, results, i, handler, context);
                break;
            case Types.CLOB:
                // CLOB cells are skipped
                break;
            case Types.BOOLEAN:
                text = handleBoolean(results.getBoolean(i), handler);
                break;
            case Types.DATE:
                text = handleDate(results, i, handler);
                break;
            case Types.TIMESTAMP:
                text = handleTimestamp(rsmd, results, i, handler);
                break;
            case Types.INTEGER:
                text = handleInteger(rsmd, results, i, handler);
                break;
            case Types.FLOAT:
                // this is necessary to handle rounding issues in presentation
                // Should we just use getString(i)?
                text = handleFloat(rsmd, results, i, handler);
                break;
            case Types.DOUBLE:
                text = Double.toString(results.getDouble(i));
                break;
            default:
                text = handleString(rsmd, results, i, handler);
                break;
        }
        return text;
    }

    /**
     * Returns the date held by the last cell read by {@link #handleCell}, or null
     * if it does not hold a date.
     */
    public Date getCellDate() {
        return cellDate;
    }

    protected void setCellDate(Date cellDate) {
        this.cellDate = cellDate;
    }

    protected String handleString(ResultSetMetaData rsmd, ResultSet results2, int i, ContentHandler handler)
            throws SQLException, SAXException {
        return results2.getString(i);
    }

    protected String handleTimestamp(ResultSetMetaData rsmd, ResultSet results2, int i, ContentHandler handler)
            throws SQLException, SAXException {
        return handleInteger(rsmd, results2, i, handler);
    }

    protected String handleFloat(ResultSetMetaData rsmd, ResultSet results, int i, ContentHandler handler)
            throws SQLException, SAXException {
        return Float.toString(results.getFloat(i));
    }

    public List<String> getHeaders() throws IOException {
        List<String> headers = new ArrayList<String>();
        // lazy initialization
        if (results == null) {
            results = getTableData();
        }
        if (results != null)
            try {
                ResultSetMetaData meta = results.getMetaData();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    headers.add(meta.getColumnName(i));
                }
            } catch (SQLException e) {
                throw new IOException(e);
            }
        return headers;
    }

    protected String handleInteger(ResultSetMetaData rsmd, ResultSet rs, int columnIndex, ContentHandler handler)
            throws SQLException, SAXException {
        return Integer.toString(rs.getInt(columnIndex));
    }

    private String handleBoolean(boolean aBoolean, ContentHandler handler) throws SAXException {
        return Boolean.toString(aBoolean);
    }

    protected String handleBlob(String tableName, String columnName, int rowNum, ResultSet resultSet, int columnIndex,
            ContentHandler handler, ParseContext context)
            throws SQLException, IOException, SAXException {
        Blob blob = null;
        Metadata m = new Metadata();
        TikaInputStream is = getInputStreamFromBlob(resultSet, columnIndex, blob, m);
        if (is != null)
            try {
                int MIN_SIZE = 32;
                if (is.getLength() > MIN_SIZE) {
                    if (context.get(Parser.class) != null || !(ex instanceof ParsingEmbeddedDocumentExtractor)) {
                        String name = tableName + "_" + columnName + "_" + rowNum + ".data"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        m.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
                        EmbeddedDocuments.parseEmbedded(ex, is, handler, m, context, false);
                    }
                    return "[BLOB]";

                } else {
                    byte[] bytes = new byte[(int) is.getLength()];
                    is.read(bytes);
                    return "0x" + Hex.encodeHexString(bytes);
                }

            } finally {
                if (blob != null) {
                    try {
                        blob.free();
                    } catch (SQLException e) {
                        // swallow
                    }
                }
                IOUtil.closeQuietly(is);
            }
        return null;
    }

    protected TikaInputStream getInputStreamFromBlob(ResultSet resultSet, int columnIndex, Blob blob, Metadata metadata)
            throws SQLException, IOException {
        return TikaInputStream.get(blob, metadata);
    }

    protected String handleDate(ResultSet resultSet, int columnIndex, ContentHandler handler)
            throws SAXException, SQLException {
        return resultSet.getString(columnIndex);
    }

    private static String quoteIdentifier(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    protected ResultSet getTableData() {

        ResultSet results;
        String sql = "SELECT * from " + quoteIdentifier(tableName);
        try {
            Statement st = connection.createStatement();
            results = st.executeQuery(sql);

        } catch (SQLException e) {
            results = null;
            // throw new IOException(e);
        }
        rows = 0;
        return results;
    }

    /**
     * Counts the rows of the table.
     *
     * @return the number of rows, or -1 if they could not be counted
     */
    public long countRows() {
        String sql = "SELECT COUNT(*) FROM " + quoteIdentifier(tableName);
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            if (rs.next()) {
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            LOGGER.debug("Error counting rows of table {}", tableName, e);
        }
        return -1;
    }

    public void closeReader() throws SQLException {
        if (results != null)
            results.close();
    }

    public String getTableName() {
        return tableName;
    }

}
