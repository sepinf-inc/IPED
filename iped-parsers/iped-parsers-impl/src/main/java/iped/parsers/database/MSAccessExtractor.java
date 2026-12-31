package iped.parsers.database;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.channels.ClosedChannelException;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.DocumentInputStream;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.Ole10Native;
import org.apache.poi.poifs.filesystem.Ole10NativeException;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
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
import org.apache.tika.parser.microsoft.SummaryExtractor;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.SAXException;

import com.healthmarketscience.jackcess.Column;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DateTimeType;
import com.healthmarketscience.jackcess.PropertyMap;
import com.healthmarketscience.jackcess.Row;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableDefinition;
import com.healthmarketscience.jackcess.TableMetaData;
import com.healthmarketscience.jackcess.query.Query;
import com.healthmarketscience.jackcess.util.OleBlob;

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
        // a damaged value doesn't hide the rest of the table
        database.setErrorHandler((column, data, location, error) -> {
            addError(error);
            return null;
        });

        read(() -> {
            extractProperties(database);
            return null;
        });

        xhtml.startElement("style");
        xhtml.characters("table {border-collapse: collapse;} table, td, th {border: 1px solid black;}");
        xhtml.endElement("style");

        Iterator<Table> tables = read(() -> database.newIterable().withLocalUserTablesOnly().iterator());
        while (tables != null && tables.hasNext()) {
            Table table = read(tables::next);
            if (table != null) {
                writeTable(table);
            } else {
                // damaged, or its name can't be decoded
                addError(new IOException("Unreadable table"));
            }
        }
        Iterator<TableMetaData> links = read(() -> database.newTableMetaDataIterable().iterator());
        // hasNext reads the next one. After an error it would try the same one again
        while (links != null && Boolean.TRUE.equals(read(links::hasNext))) {
            TableMetaData link = links.next();
            if (link.isLinked()) {
                writeLinkedTable(link, read(() -> link.getTableDefinition(database)));
            }
        }
        List<Query> queries = read(database::getQueries);
        if (queries != null) {
            for (Query query : queries) {
                writeQuery(query);
            }
        }

        if (firstError != null) {
            throw new TikaException("Corrupt Access database: " + firstError.getMessage(), firstError);
        }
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
        }
    }

    private void addError(Exception error) {
        if (firstError == null) {
            firstError = error;
        }
    }

    private void extractProperties(Database database) throws IOException {
        String password = database.getDatabasePassword();
        if (password != null) {
            metadata.set(JackcessParser.MDB_PW, password);
        }
        addProperties(database.getDatabaseProperties(), JackcessParser.MDB_PROPERTY);
        addProperties(database.getUserDefinedProperties(), JackcessParser.MDB_USER_PROPERTY);
        addProperties(database.getSummaryProperties(), JackcessParser.MDB_SUMMARY_PROPERTY);
    }

    private void addProperties(PropertyMap properties, KeyPrefix prefix) {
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
        Set<Column> richTextColumns = new HashSet<>();
        for (Column column : columns) {
            if (isRichText(column)) {
                richTextColumns.add(column);
            }
        }
        startTable(table.getName(), columns);
        xhtml.startElement("tbody");
        for (Row row = read(table::getNextRow); row != null; row = read(table::getNextRow)) {
            xhtml.startElement("tr");
            for (Column column : columns) {
                xhtml.startElement("td");
                Object value = row.get(column.getName());
                if (value != null) {
                    writeValue(value, column, richTextColumns.contains(column));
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
        String sql;
        try {
            sql = query.toSQLString();
        } catch (RuntimeException e) {
            // the type is not supported by Jackcess, or the query is damaged
            sql = "unsupported query type";
        }
        xhtml.startElement("div", "type", "sqlQuery");
        xhtml.characters(sql);
        xhtml.endElement("div");
    }

    private void writeValue(Object value, Column column, boolean isRichText) throws IOException, SAXException {
        if (column.getType() == DataType.OLE) {
            writeOleField((byte[]) value);
        } else if (value instanceof byte[]) {
            extractFile((byte[]) value, null);
        } else if (isRichText) {
            xhtml.characters(getTextOfHtml((String) value));
        } else if (column.getType() != DataType.COMPLEX_TYPE) {
            // complex fields only have the key of their values in another table
            xhtml.characters(toText(value, column.getType()));
        }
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
        OleBlob.Content content;
        try {
            content = OleBlob.Builder.fromInternalData(bytes).getContent();
        } catch (IOException | RuntimeException e) {
            // not an OLE object, or a damaged one
            extractFile(bytes, null);
            return;
        }
        if (content instanceof OleBlob.LinkContent) {
            xhtml.characters(((OleBlob.LinkContent) content).getLinkPath());
        } else if (content instanceof OleBlob.CompoundContent) {
            extractCompoundFile(((OleBlob.CompoundContent) content).getStream().readAllBytes());
        } else if (content instanceof OleBlob.SimplePackageContent) {
            OleBlob.SimplePackageContent file = (OleBlob.SimplePackageContent) content;
            extractFile(file.getStream().readAllBytes(), file.getFileName());
        } else if (content instanceof OleBlob.EmbeddedContent) {
            extractFile(((OleBlob.EmbeddedContent) content).getStream().readAllBytes(), null);
        } else {
            extractFile(bytes, null);
        }
    }

    /**
     * An OLE2 compound file is a document itself, such as a DOC or MSG file, or it
     * contains the file of a program, such as a DOCX or PDF file.
     */
    private void extractCompoundFile(byte[] bytes) throws IOException, SAXException {
        byte[] file = bytes;
        String name = null;
        try (POIFSFileSystem container = new POIFSFileSystem(new ByteArrayInputStream(bytes))) {
            DirectoryNode root = container.getRoot();
            POIFSDocumentType type = POIFSDocumentType.detectType(root);
            Entry entry = OfficeParser.getUCEntry(root, "PACKAGE");
            if (entry == null && type == POIFSDocumentType.COMP_OBJ) {
                entry = OfficeParser.getUCEntry(root, "CONTENTS");
            }
            if (entry instanceof DocumentEntry) {
                try (DocumentInputStream stream = new DocumentInputStream((DocumentEntry) entry)) {
                    file = stream.readAllBytes();
                }
            } else if (type == POIFSDocumentType.OLE10_NATIVE) {
                Ole10Native object = Ole10Native.createFromEmbeddedOleObject(root);
                file = object.getDataBuffer();
                name = object.getLabel();
            }
        } catch (IOException | RuntimeException | Ole10NativeException e) {
            // damaged: the parser of the extracted file reports it
        }
        extractFile(file, name);
    }

    private void extractFile(byte[] bytes, String name) throws IOException, SAXException {
        if (bytes.length == 0) {
            return;
        }
        Metadata fileMetadata = new Metadata();
        if (name != null && !name.isEmpty()) {
            fileMetadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        }
        if (extractor.shouldParseEmbedded(fileMetadata, context)) {
            try (TikaInputStream stream = TikaInputStream.get(bytes)) {
                extractor.parseEmbedded(stream, xhtml, fileMetadata, context, true);
            }
        }
    }

}
