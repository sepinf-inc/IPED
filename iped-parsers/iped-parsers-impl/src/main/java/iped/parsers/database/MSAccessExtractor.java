package iped.parsers.database;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ClosedChannelException;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.InflaterInputStream;

import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.DocumentInputStream;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.Ole10Native;
import org.apache.poi.poifs.filesystem.Ole10NativeException;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.util.IOUtils;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.KeyPrefix;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.OfficeOpenXMLExtended;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.JSoupParser;
import org.apache.tika.parser.microsoft.JackcessParser;
import org.apache.tika.parser.microsoft.OfficeParser;
import org.apache.tika.parser.microsoft.OfficeParser.POIFSDocumentType;
import org.apache.tika.parser.microsoft.OutlookExtractor;
import org.apache.tika.parser.microsoft.SummaryExtractor;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.SAXException;

import com.healthmarketscience.jackcess.Column;
import com.healthmarketscience.jackcess.Cursor;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DateTimeType;
import com.healthmarketscience.jackcess.Index;
import com.healthmarketscience.jackcess.PropertyMap;
import com.healthmarketscience.jackcess.RowId;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableDefinition;
import com.healthmarketscience.jackcess.TableMetaData;
import com.healthmarketscience.jackcess.complex.ComplexColumnInfo;
import com.healthmarketscience.jackcess.complex.ComplexValueForeignKey;
import com.healthmarketscience.jackcess.impl.DatabaseImpl;
import com.healthmarketscience.jackcess.impl.RowIdImpl;
import com.healthmarketscience.jackcess.impl.complex.AttachmentColumnInfoImpl;
import com.healthmarketscience.jackcess.impl.complex.ComplexColumnInfoImpl;
import com.healthmarketscience.jackcess.impl.complex.MultiValueColumnInfoImpl;
import com.healthmarketscience.jackcess.impl.complex.VersionHistoryColumnInfoImpl;
import com.healthmarketscience.jackcess.impl.query.QueryImpl;
import com.healthmarketscience.jackcess.query.Query;
import com.healthmarketscience.jackcess.util.OleBlob;

import iped.properties.ExtraProperties;

/**
 * Extracts the tables, queries, files and properties of a MS Access database.
 * <p>
 * It does the work of JackcessExtractor of Tika, which can't be extended for
 * this, because its methods for the cells are private. Tika 4.3.0 leaves out
 * the values of newer column types and the files that are stored directly in an
 * OLE field, rounds currency to two decimals and stops at a rich text of more
 * than 100,000 characters.
 */
class MSAccessExtractor {

    // fractions of a second are only written if there are any
    private static final DateTimeFormatter DATE_TIME = new DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd HH:mm:ss").appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
            .toFormatter(Locale.ROOT);

    private static final String TEXT_FORMAT_PROPERTY = "TextFormat";
    private static final Byte RICH_TEXT_FORMAT = 1;
    // OLE fields without files, which Access adds for the replication of a database
    private static final Set<String> REPLICATION_COLUMNS = Set.of("s_Lineage", "s_ColLineage");
    private static final int MAX_CATALOG_ERRORS = 1000;
    // in the header of an OLE object
    private static final int OLE_LINK = 1;
    // how Access stores the older version of a text that was empty
    private static final String EMPTY_VERSION = "\0";

    private final XHTMLContentHandler xhtml;
    private final Metadata metadata;
    private final ParseContext context;
    private final EmbeddedDocumentExtractor extractor;
    private final JSoupParser htmlParser = new JSoupParser();
    // the regular expression for money needs the separators, and the sign
    // between two amounts
    private final NumberFormat currencyFormat = NumberFormat.getCurrencyInstance(Locale.ROOT);

    private Exception firstError;

    MSAccessExtractor(XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) {
        this.xhtml = xhtml;
        this.metadata = metadata;
        this.context = context;
        this.extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        // the stored values have four decimals, but the last two are rarely used
        currencyFormat.setMaximumFractionDigits(4);
    }

    void extract(Database database) throws IOException, SAXException, TikaException {
        // the stored values have no time zone, so none is applied to them
        database.setDateTimeType(DateTimeType.LOCAL_DATE_TIME);
        // only used to write values, but a table with damaged ones can't be opened
        database.setEvaluateExpressions(false);
        // a damaged value doesn't hide the rest of the table
        database.setErrorHandler((column, data, location, error) -> {
            addError(error);
            return null;
        });

        extractProperties(database);

        xhtml.startElement("style");
        xhtml.characters("table {border-collapse: collapse;} table, td, th {border: 1px solid black;}");
        xhtml.endElement("style");

        List<TableMetaData> catalog = readCatalog(database);
        for (TableMetaData entry : catalog) {
            // opened by its page, because a name can be damaged
            Table table = entry.isLinked() ? null : read(() -> entry.open(database));
            if (table != null) {
                writeTable(table);
            }
        }
        for (TableMetaData entry : catalog) {
            if (entry.isLinked()) {
                writeLinkedTable(entry, read(() -> entry.getTableDefinition(database)));
            }
        }
        checkSystemTable(read(() -> database.getSystemTable("MSysObjects")));
        checkSystemTable(read(() -> database.getSystemTable("MSysQueries")));
        List<Query> queries = read(database::getQueries);
        if (queries != null) {
            for (Query query : queries) {
                writeQuery(query);
            }
        }
        read(() -> checkIndexes(((DatabaseImpl) database).getSystemCatalog()));

        if (firstError != null) {
            throw new TikaException("Corrupt Access database: " + firstError.getMessage(), firstError);
        }
    }

    /**
     * Returns the tables of the user, also the linked ones. After an error Jackcess goes
     * on with the next entry, or tries the same one again.
     */
    private List<TableMetaData> readCatalog(Database database) throws ClosedChannelException {
        List<TableMetaData> catalog = new ArrayList<>();
        Iterator<TableMetaData> entries = read(() -> database.newTableMetaDataIterable().iterator());
        int errors = 0;
        while (entries != null && errors < MAX_CATALOG_ERRORS) {
            Boolean hasNext = read(entries::hasNext);
            if (hasNext == null) {
                errors++;
            } else if (hasNext) {
                TableMetaData entry = entries.next();
                if (entry.isLinked() || !entry.isSystem()) {
                    catalog.add(entry);
                }
            } else {
                break;
            }
        }
        catalog.sort(Comparator.comparing(TableMetaData::getName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)));
        return catalog;
    }

    /**
     * Jackcess leaves out tables and parts of queries without a hint if their entries
     * were overwritten. This reads all of them, and the errors are reported.
     */
    private void checkSystemTable(Table table) throws ClosedChannelException {
        if (table != null) {
            MSAccessRowReader rows = new MSAccessRowReader(table);
            while (moveToNextRow(rows)) {
                for (Column column : table.getColumns()) {
                    read(() -> rows.getValue(column));
                }
            }
        }
    }

    /**
     * The tables are found without the indexes of the catalog. But if an index has
     * other rows, a page was overwritten with another valid one, and tables can be
     * missing.
     */
    private static boolean checkIndexes(Table catalog) throws IOException {
        Set<RowId> rows = getRows(catalog.newCursor().toCursor());
        for (Index index : catalog.getIndexes()) {
            Cursor entries;
            try {
                entries = index.newCursor().toIndexCursor();
            } catch (IllegalArgumentException e) {
                // Jackcess doesn't know its sort order
                continue;
            }
            if (!getRows(entries).equals(rows)) {
                throw new IOException("Damaged catalog or index " + index.getName());
            }
        }
        return true;
    }

    private static Set<RowId> getRows(Cursor cursor) throws IOException {
        Set<RowId> rows = new HashSet<>();
        while (cursor.moveToNextRow()) {
            if (!rows.add(cursor.getSavepoint().getCurrentPosition().getRowId())) {
                throw new IOException("Endless index of the catalog");
            }
        }
        return rows;
    }

    private boolean moveToNextRow(MSAccessRowReader rows) throws ClosedChannelException {
        Boolean hasNext;
        do {
            // if a row is damaged, the next one follows
            hasNext = read(rows::next);
        } while (hasNext == null);
        return hasNext;
    }

    @FunctionalInterface
    private interface DatabaseReader<T> {
        T read() throws IOException;
    }

    /**
     * Reads a part of the database. If it is damaged, the other parts are still
     * extracted, and the error is reported at the end.
     */
    private <T> T read(DatabaseReader<T> reader) throws ClosedChannelException {
        try {
            return reader.read();
        } catch (ClosedChannelException e) {
            // the parsing was interrupted
            throw e;
        } catch (IOException | RuntimeException e) {
            addError(e);
            return null;
        } catch (OutOfMemoryError e) {
            // a damaged length of a value can be up to 1 GB
            addError(new IOException("Value too large", e));
            return null;
        }
    }

    void addError(Exception error) {
        if (firstError == null) {
            firstError = error;
        }
    }

    private void extractProperties(Database database) throws ClosedChannelException {
        String password = read(database::getDatabasePassword);
        if (password != null) {
            metadata.set(JackcessParser.MDB_PW, password);
        }
        addProperties(read(database::getDatabaseProperties), JackcessParser.MDB_PROPERTY);
        addProperties(read(database::getUserDefinedProperties), JackcessParser.MDB_USER_PROPERTY);
        addProperties(read(database::getSummaryProperties), JackcessParser.MDB_SUMMARY_PROPERTY);
    }

    private void addProperties(PropertyMap properties, KeyPrefix prefix) {
        if (properties == null) {
            return;
        }
        for (PropertyMap.Property property : properties) {
            String name = property.getName();
            Object content = property.getValue();
            // binary properties are not readable
            String value = content == null || content instanceof byte[] ? "" : toText(content, property.getType());
            boolean summary = prefix == JackcessParser.MDB_SUMMARY_PROPERTY;
            if (summary && name.equalsIgnoreCase("Title")) {
                metadata.set(TikaCoreProperties.TITLE, value);
            } else if (summary && name.equalsIgnoreCase("Author")) {
                SummaryExtractor.addMulti(metadata, TikaCoreProperties.CREATOR, value);
            } else if (summary && name.equalsIgnoreCase("Company")) {
                metadata.set(OfficeOpenXMLExtended.COMPANY, value);
            } else {
                metadata.add(prefix, name, value);
            }
        }
    }

    private void startTable(String name, List<? extends Column> columns) throws SAXException {
        if (name == null) {
            // damaged
            name = "";
        }
        xhtml.startElement("table", "name", name);
        xhtml.startElement("caption");
        xhtml.characters(name);
        xhtml.endElement("caption");
        xhtml.newline();
        xhtml.startElement("thead");
        xhtml.startElement("tr");
        for (Column column : columns) {
            xhtml.element("th", column.getName());
        }
        xhtml.endElement("tr");
        xhtml.endElement("thead");
    }

    private void writeTable(Table table) throws IOException, SAXException {
        List<? extends Column> columns = table.getColumns();
        Set<String> richTextColumns = new HashSet<>();
        Map<Column, ComplexValues> complexValues = new HashMap<>();
        for (Column column : columns) {
            if (isRichText(column)) {
                richTextColumns.add(column.getName());
            } else if (column.getType() == DataType.COMPLEX_TYPE) {
                complexValues.put(column, read(() -> findComplexValues(column)));
            }
        }
        startTable(table.getName(), columns);
        xhtml.startElement("tbody");
        MSAccessRowReader rows = new MSAccessRowReader(table);
        while (moveToNextRow(rows)) {
            xhtml.startElement("tr");
            for (Column column : columns) {
                xhtml.startElement("td");
                Object value = read(() -> rows.getValue(column));
                if (value instanceof ComplexValueForeignKey) {
                    ComplexValues values = complexValues.get(column);
                    if (values != null) {
                        writeComplexField(((ComplexValueForeignKey) value).get(), column, values, richTextColumns);
                    }
                } else if (value != null) {
                    writeValue(value, column, richTextColumns.contains(column.getName()));
                }
                xhtml.endElement("td");
            }
            xhtml.endElement("tr");
        }
        xhtml.endElement("tbody");
        xhtml.endElement("table");
    }

    /**
     * The other database is not opened, but its path or server can be important.
     * Only the columns of tables linked with ODBC are known.
     */
    private void writeLinkedTable(TableMetaData link, TableDefinition definition) throws SAXException {
        startTable(link.getName(), definition == null ? List.of() : definition.getColumns());
        xhtml.startElement("tr");
        String[] values = { link.getConnectionName(), link.getLinkedDbName(), link.getLinkedTableName() };
        for (String value : values) {
            if (value != null) {
                xhtml.element("td", value);
            }
        }
        xhtml.endElement("tr");
        xhtml.endElement("table");
    }

    private void writeQuery(Query query) throws SAXException {
        StringBuilder sql = new StringBuilder();
        try {
            sql.append(query.toSQLString());
        } catch (RuntimeException e) {
            // damaged, or Jackcess doesn't know a part of it, such as the type of a parameter
            if (!(e instanceof UnsupportedOperationException || e instanceof IllegalStateException)) {
                addError(e);
            }
            sql.append("unsupported query:");
            for (QueryImpl.Row row : ((QueryImpl) query).getRows()) {
                for (String part : new String[] { row.name1, row.name2, row.expression }) {
                    if (part != null) {
                        sql.append(' ').append(part);
                    }
                }
            }
        }
        xhtml.startElement("div", "type", "sqlQuery");
        xhtml.characters(query.getName() + ": " + sql);
        xhtml.endElement("div");
    }

    private void writeValue(Object value, Column column, boolean isRichText) throws IOException, SAXException {
        if (column.getType() == DataType.OLE) {
            if (!(column.isHidden() && REPLICATION_COLUMNS.contains(column.getName()))) {
                writeOleField((byte[]) value);
            }
        } else if (value instanceof byte[]) {
            extractFile((byte[]) value, null);
        } else if (isRichText) {
            xhtml.characters(getTextOfHtml((String) value));
        } else {
            xhtml.characters(toText(value, column.getType()));
        }
    }

    /**
     * The rows of a hidden table, by the key of the field that they belong to.
     */
    private record ComplexValues(MSAccessRowReader reader, Map<Object, List<RowIdImpl>> rows) {
    }

    /**
     * A field for attached files, for several entries of a list, or for all
     * versions of a text only has a key. The values are in a hidden table. Its
     * index isn't used, because it can be damaged.
     */
    private ComplexValues findComplexValues(Column column) throws ClosedChannelException {
        Column key = ((ComplexColumnInfoImpl<?>) column.getComplexInfo()).getComplexValueForeignKeyColumn();
        ComplexValues values = new ComplexValues(new MSAccessRowReader(key.getTable()), new HashMap<>());
        while (moveToNextRow(values.reader)) {
            values.rows.computeIfAbsent(read(() -> values.reader.getValue(key)), k -> new ArrayList<>())
                    .add(values.reader.getRowId());
        }
        return values;
    }

    private void writeComplexField(Object key, Column column, ComplexValues values, Set<String> richTextColumns)
            throws IOException, SAXException {
        ComplexColumnInfo<?> info = column.getComplexInfo();
        for (RowIdImpl rowId : values.rows.getOrDefault(key, List.of())) {
            values.reader.moveTo(rowId);
            if (info instanceof AttachmentColumnInfoImpl) {
                AttachmentColumnInfoImpl attachment = (AttachmentColumnInfoImpl) info;
                Object name = read(() -> values.reader.getValue(attachment.getFileNameColumn()));
                Object data = read(() -> values.reader.getValue(attachment.getFileDataColumn()));
                extractAttachment((String) name, data == null ? new byte[0] : (byte[]) data);
            } else if (info instanceof MultiValueColumnInfoImpl) {
                Column entry = ((MultiValueColumnInfoImpl) info).getValueColumn();
                Object value = read(() -> values.reader.getValue(entry));
                if (value != null) {
                    xhtml.element("p", toText(value, entry.getType()));
                }
            } else if (info instanceof VersionHistoryColumnInfoImpl) {
                writeVersion((VersionHistoryColumnInfoImpl) info, values.reader, richTextColumns);
            }
        }
    }

    /**
     * A table has one hidden table for all its texts with older versions, with a
     * column for each of them. Only the text that was changed has a value.
     */
    private void writeVersion(VersionHistoryColumnInfoImpl info, MSAccessRowReader reader, Set<String> richTextColumns)
            throws IOException, SAXException {
        // the column is missing if the definition of the hidden table is damaged
        Object date = read(() -> reader.getValue(info.getModifiedDateColumn()));
        for (Column column : info.getComplexValueForeignKeyColumn().getTable().getColumns()) {
            Object value = column.getType() == DataType.MEMO ? read(() -> reader.getValue(column)) : null;
            if (value != null) {
                String text = value.equals(EMPTY_VERSION) ? "" : (String) value;
                xhtml.element("p", (date == null ? "" : toText(date, DataType.SHORT_DATE_TIME) + ", ")
                        + column.getName() + ": "
                        + (richTextColumns.contains(column.getName()) ? getTextOfHtml(text) : text));
            }
        }
    }

    private void extractAttachment(String name, byte[] data) throws IOException, SAXException {
        if (data.length > 0 && read(() -> checkAttachment(data)) != null) {
            extractFile(TikaInputStream.get(() -> openAttachment(data), new TemporaryResources(), null),
                    getMetadata(name));
        } else {
            // damaged: extracted as it is
            extractFile(data, name);
        }
    }

    /**
     * An attached file is stored after a header with its extension. Access
     * compresses both, but not for kinds of files that are compressed already, such
     * as jpg. Before them stand a number for that and their length.
     */
    private static InputStream openAttachment(byte[] data) throws IOException {
        InputStream stream = openStoredAttachment(data);
        // the header begins with its length
        stream.skipNBytes(readNumber(stream) - 4);
        return stream;
    }

    private static InputStream openStoredAttachment(byte[] data) throws IOException {
        InputStream stream = new ByteArrayInputStream(data);
        boolean isCompressed = readNumber(stream) == 1;
        stream.skipNBytes(4);
        return isCompressed ? new InflaterInputStream(stream) : stream;
    }

    private static int readNumber(InputStream stream) throws IOException {
        return ByteBuffer.wrap(stream.readNBytes(4)).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    /**
     * Reads the file once to see if it is damaged, without a copy in memory.
     * Jackcess 5.0.4 never returns if its header is damaged.
     */
    private static boolean checkAttachment(byte[] data) throws IOException {
        int length = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(4);
        try (InputStream stream = openStoredAttachment(data)) {
            int headerLength = readNumber(stream);
            stream.skipNBytes(length - 4);
            if (headerLength < 4 || headerLength > length || stream.read() != -1) {
                throw new IOException("Damaged attached file");
            }
        }
        return true;
    }

    private boolean isRichText(Column column) throws ClosedChannelException {
        PropertyMap properties = column.getType() == DataType.MEMO ? read(column::getProperties) : null;
        return properties != null && RICH_TEXT_FORMAT.equals(properties.getValue(TEXT_FORMAT_PROPERTY));
    }

    private String getTextOfHtml(String html) {
        BodyContentHandler text = new BodyContentHandler(-1);
        try {
            htmlParser.parseString(html, text, Metadata.newInstance(context), context);
            return text.toString();
        } catch (SAXException e) {
            return html;
        }
    }

    private String toText(Object value, DataType type) {
        if (value instanceof LocalDateTime) {
            return toText((LocalDateTime) value, type);
        } else if (type == DataType.MONEY) {
            return currencyFormat.format(value);
        } else if (value instanceof BigDecimal) {
            return ((BigDecimal) value).toPlainString();
        } else if (value instanceof Double || value instanceof Float) {
            return toText((Number) value);
        } else if (value instanceof Byte) {
            // from 0 to 255
            return Integer.toString(Byte.toUnsignedInt((Byte) value));
        }
        return value.toString();
    }

    private static String toText(LocalDateTime dateTime, DataType type) {
        if (type == DataType.SHORT_DATE_TIME) {
            // stored as a floating-point number of days: 19.999999984 s are 20 s
            dateTime = dateTime.plusNanos(500_000).truncatedTo(ChronoUnit.MILLIS);
        }
        // most of the values are plain dates
        boolean isDate = dateTime.toLocalTime().equals(LocalTime.MIDNIGHT);
        return (isDate ? DateTimeFormatter.ISO_LOCAL_DATE : DATE_TIME).format(dateTime);
    }

    /**
     * Writes numbers with all their digits, for example a phone number in a field
     * of the type Double, which Java would write as 5.511987654321E12.
     */
    private static String toText(Number number) {
        double abs = Math.abs(number.doubleValue());
        if (abs != 0 && !(abs >= 1e-6 && abs < 1e21)) {
            return number.toString();
        }
        return new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
    }

    /**
     * An OLE field can hold an OLE object with a file or with the path of one, but
     * many programs store the bytes of a file, such as a picture, as they are.
     */
    private void writeOleField(byte[] bytes) throws IOException, SAXException {
        OleBlob.Content content = null;
        try {
            content = OleBlob.Builder.fromInternalData(bytes).getContent();
            if (content instanceof OleBlob.OtherContent
                    && ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(4) == OLE_LINK) {
                // Jackcess doesn't know this kind of link. Its path is in the bytes
                content = null;
            } else if (content instanceof OleBlob.EmbeddedContent && !(content instanceof OleBlob.LinkContent)
                    && !isReadable((OleBlob.EmbeddedContent) content, bytes.length)) {
                content = null;
            }
        } catch (IOException | RuntimeException e) {
            // damaged: extracted as it is
            addError(e);
        }
        if (content instanceof OleBlob.LinkContent) {
            xhtml.characters(((OleBlob.LinkContent) content).getLinkPath());
        } else if (content instanceof OleBlob.CompoundContent) {
            extractCompoundFile((OleBlob.CompoundContent) content);
        } else if (content instanceof OleBlob.SimplePackageContent) {
            OleBlob.SimplePackageContent file = (OleBlob.SimplePackageContent) content;
            extractFile(file.getStream().readAllBytes(), file.getFileName(), file.getFilePath(),
                    file.getLocalFilePath());
        } else if (content instanceof OleBlob.OtherContent) {
            OleBlob.OtherContent file = (OleBlob.OtherContent) content;
            if (file.length() > 0) {
                extractFile(TikaInputStream.get(() -> MSAccessPicture.open(file), new TemporaryResources(), null),
                        new Metadata());
            }
        } else {
            extractFile(bytes, null);
        }
    }

    /**
     * Jackcess doesn't check the length that is stored in an OLE object. If the end
     * of the file is missing, the rest can still be read.
     */
    private boolean isReadable(OleBlob.EmbeddedContent file, int fieldLength) throws IOException {
        long length = file.length();
        // more than an array can hold
        boolean isValid = length >= 0 && length <= Integer.MAX_VALUE - fieldLength;
        if (!isValid || file.getStream().available() != length) {
            addError(new IOException("Damaged OLE object with a length of " + length));
        }
        return isValid;
    }

    /**
     * An OLE2 compound file is a document itself, such as a DOC or MSG file, or it
     * contains the file of a program, such as a DOCX or PDF file.
     */
    private void extractCompoundFile(OleBlob.CompoundContent content) throws IOException, SAXException {
        TikaInputStream file = null;
        Metadata fileMetadata = new Metadata();
        POIFSFileSystem container = null;
        try {
            container = new POIFSFileSystem(content.getStream());
            DirectoryNode root = container.getRoot();
            POIFSDocumentType type = POIFSDocumentType.detectType(root);
            Entry entry = OfficeParser.getUCEntry(root, "PACKAGE");
            if (entry == null && type == POIFSDocumentType.COMP_OBJ) {
                entry = OfficeParser.getUCEntry(root, "CONTENTS");
            }
            if (entry instanceof DocumentEntry) {
                DocumentEntry document = (DocumentEntry) entry;
                // read once to see if it is damaged, without another copy in memory
                try (DocumentInputStream stream = new DocumentInputStream(document)) {
                    stream.transferTo(OutputStream.nullOutputStream());
                }
                file = TikaInputStream.get(() -> new DocumentInputStream(document), new TemporaryResources(), null);
            } else if (type == POIFSDocumentType.OLE10_NATIVE) {
                Ole10Native object = Ole10Native.createFromEmbeddedOleObject(root);
                file = TikaInputStream.get(object.getDataBuffer());
                fileMetadata = getMetadata(object.getLabel(), object.getFileName(), object.getCommand());
            } else if (type == POIFSDocumentType.OUTLOOK) {
                String subject = OutlookExtractor.tryToGetMsgTitle(root, null);
                if (subject != null && !subject.isBlank()) {
                    fileMetadata.set(ExtraProperties.MESSAGE_SUBJECT, subject);
                }
            }
        } catch (IOException | RuntimeException | Ole10NativeException e) {
            // damaged: the parser of the extracted file reports it
        }
        if (file == null) {
            // the container isn't needed any more, and it is another copy in memory
            IOUtils.closeQuietly(container);
            container = null;
            file = TikaInputStream.get(content::getStream, new TemporaryResources(), null);
        }
        try {
            extractFile(file, fileMetadata);
        } finally {
            IOUtils.closeQuietly(container);
        }
    }

    private static Metadata getMetadata(String name, String... paths) {
        Metadata fileMetadata = new Metadata();
        if (name != null && !name.isEmpty()) {
            fileMetadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        }
        for (String path : paths) {
            if (path != null && !path.isEmpty()) {
                fileMetadata.add(TikaCoreProperties.ORIGINAL_RESOURCE_NAME, path);
            }
        }
        return fileMetadata;
    }

    private void extractFile(byte[] bytes, String name, String... paths) throws IOException, SAXException {
        // the name of an empty file is still important
        if (bytes.length > 0 || name != null && !name.isEmpty()) {
            extractFile(TikaInputStream.get(bytes), getMetadata(name, paths));
        }
    }

    private void extractFile(TikaInputStream stream, Metadata fileMetadata) throws IOException, SAXException {
        try (stream) {
            String name = fileMetadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
            if (extractor.shouldParseEmbedded(fileMetadata, context)) {
                extractor.parseEmbedded(stream, xhtml, fileMetadata, context, true);
            } else if (name != null) {
                // in the preview, which has no files
                xhtml.element("p", name);
            }
        }
    }

}
