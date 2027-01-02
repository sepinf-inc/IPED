package iped.parsers.database;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.poi.poifs.filesystem.Ole10Native;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.OfficeOpenXMLExtended;
import com.healthmarketscience.jackcess.Column;
import com.healthmarketscience.jackcess.ColumnBuilder;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.IndexBuilder;
import com.healthmarketscience.jackcess.Row;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableBuilder;
import com.healthmarketscience.jackcess.complex.Attachment;
import com.healthmarketscience.jackcess.complex.ComplexValueForeignKey;
import com.healthmarketscience.jackcess.impl.JetFormat;
import com.healthmarketscience.jackcess.impl.PageTypes;
import com.healthmarketscience.jackcess.impl.RowIdImpl;
import com.healthmarketscience.jackcess.impl.TableImpl;
import com.healthmarketscience.jackcess.impl.complex.ComplexColumnInfoImpl;
import com.healthmarketscience.jackcess.util.OleBlob;

import iped.properties.ExtraProperties;

import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import junit.framework.TestCase;

public class MSAccessParserTest extends TestCase {

    private static TikaInputStream getStream(String name) {
        return TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(name));
    }

    @Test
    public void testMboxParsing() throws IOException, SAXException, TikaException {

        MSAccessParser parser = new MSAccessParser();
        Metadata metadata = new Metadata();
        ContentHandler handler = new DefaultHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (TikaInputStream stream = getStream("test-files/test_mdb.mdb")) {
            parser.parse(stream, handler, metadata, context);

        }

    }

    @Test
    public void testMSAccessMetadata() throws IOException, SAXException, TikaException {

        String filepath = "test-files/test_mdb.mdb";
        MSAccessParser parser = new MSAccessParser();
        Metadata metadata = new Metadata();
        BodyContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        metadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, filepath);
        context.set(Parser.class, parser);
        try (TikaInputStream stream = getStream(filepath)) {
            parser.parse(stream, handler, metadata, context);
            assertEquals("Arial Software", metadata.get(OfficeOpenXMLExtended.COMPANY));
            assertEquals("Arial Software", metadata.get(TikaCoreProperties.CREATOR));
            assertEquals("Campaign_Template", metadata.get(TikaCoreProperties.TITLE));
        }
    }

    @Test
    public void testDateTimeValues() throws Exception {
        TimeZone defaultZone = TimeZone.getDefault();
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"));
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                Table table = new TableBuilder("Events").addColumn(new ColumnBuilder("Name", DataType.TEXT))
                        .addColumn(new ColumnBuilder("Moment", DataType.SHORT_DATE_TIME)).toTable(db);
                table.addRow("with time", LocalDateTime.of(2021, 3, 14, 15, 9, 26));
                table.addRow("date only", LocalDateTime.of(2020, 1, 2, 0, 0, 0));
                // a time of day or a duration is stored with the zero date of Access
                table.addRow("duration", LocalDateTime.of(1899, 12, 30, 0, 0, 12));
                // this day began at 01:00, because of daylight saving time
                table.addRow("no midnight", LocalDateTime.of(2016, 10, 16, 0, 0, 0));
            }
            BodyContentHandler handler = new BodyContentHandler();
            try (TikaInputStream stream = TikaInputStream.get(file.toPath())) {
                new MSAccessParser().parse(stream, handler, new Metadata(), new ParseContext());
            }
            String text = handler.toString();
            assertTrue(text, text.contains("2021-03-14 15:09:26"));
            assertTrue(text, text.contains("1899-12-30 00:00:12"));
            assertTrue(text, text.contains("2020-01-02"));
            assertFalse(text, text.contains("2020-01-02 00:00"));
            assertTrue(text, text.contains("2016-10-16"));
            assertFalse(text, text.contains("2016-10-15"));
        } finally {
            TimeZone.setDefault(defaultZone);
            file.delete();
        }
    }

    @Test
    public void testLinkedTableDoesNotStopTheParsing() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                new TableBuilder("First").addColumn(new ColumnBuilder("Name", DataType.TEXT)).toTable(db).addRow("firstvalue");
                db.createLinkedTable("Linked", "C:\\other\\missing.accdb", "Remote");
                new TableBuilder("Last").addColumn(new ColumnBuilder("Name", DataType.TEXT)).toTable(db).addRow("lastvalue");
            }
            BodyContentHandler handler = new BodyContentHandler();
            try (TikaInputStream stream = TikaInputStream.get(file.toPath())) {
                new MSAccessParser().parse(stream, handler, new Metadata(), new ParseContext());
            }
            String text = handler.toString();
            assertTrue(text, text.contains("firstvalue"));
            assertTrue(text, text.contains("lastvalue"));
            // the text says where the data is
            assertTrue(text, text.contains("C:\\other\\missing.accdb"));
        } finally {
            file.delete();
        }
    }

    @Test
    public void testTableNamesAreInTheText() throws Exception {
        // names that are not in the file name, in the columns or in the rows
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                new TableBuilder("Zebratable").addColumn(new ColumnBuilder("Name", DataType.TEXT)).toTable(db).addRow("firstvalue");
                new TableBuilder("Quokkatable").addColumn(new ColumnBuilder("Name", DataType.TEXT)).toTable(db).addRow("lastvalue");
            }
            BodyContentHandler handler = new BodyContentHandler();
            try (TikaInputStream stream = TikaInputStream.get(file.toPath())) {
                new MSAccessParser().parse(stream, handler, new Metadata(), new ParseContext());
            }
            String text = handler.toString();
            // each name once and as a word of its own
            for (String name : new String[] { "Zebratable", "Quokkatable" }) {
                assertEquals(text, 1, text.split("(?<!\\w)" + name + "(?!\\w)", -1).length - 1);
            }
        } finally {
            file.delete();
        }
    }

    private interface TableWriter {
        void write(Database db) throws Exception;
    }

    /**
     * Parses a new database, and adds the content of its embedded files to the
     * list. Their metadata is added to the text.
     */
    private static String getText(TableWriter writer, List<byte[]> embeddedFiles) throws Exception {
        BodyContentHandler handler = new BodyContentHandler(-1);
        parse(writer, handler, embeddedFiles);
        return handler.toString();
    }

    private static void parse(TableWriter writer, ContentHandler handler, List<byte[]> embeddedFiles)
            throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2019, file)) {
                writer.write(db);
            }
            parse(file, handler, embeddedFiles);
        } finally {
            file.delete();
        }
    }

    private static void parse(File file, ContentHandler handler, List<byte[]> embeddedFiles) throws Exception {
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata,
                    ParseContext context, boolean outputHtml) throws IOException, SAXException {
                embeddedFiles.add(stream.readAllBytes());
                char[] text = metadata.toString().toCharArray();
                handler.characters(text, 0, text.length);
            }
        });
        try (TikaInputStream stream = TikaInputStream.get(file.toPath())) {
            new MSAccessParser().parse(stream, handler, new Metadata(), context);
        }
    }

    /**
     * Replaces the first occurrence of a text in the file by one with the same
     * length.
     */
    private static void replace(File file, String oldText, String newText) throws IOException {
        assertEquals(oldText.length(), newText.length());
        String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
        int position = content.indexOf(oldText);
        assertTrue(position > 0);
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.seek(position);
            raf.write(newText.getBytes(StandardCharsets.ISO_8859_1));
        }
    }

    @Test
    public void testExtendedDatesWrittenByAccess() throws Exception {
        // made with DAO: SQL, dynasets and tables store the values in different forms
        BodyContentHandler handler = new BodyContentHandler();
        try (TikaInputStream stream = getStream("test-files/test_accessDates.accdb")) {
            new MSAccessParser().parse(stream, handler, new Metadata(), new ParseContext());
        }
        int rows = 0;
        for (String line : handler.toString().split("\n")) {
            String[] values = line.strip().split("\\s*\t\\s*");
            if (values.length == 5 && values[0].matches("[0-9]+")) {
                assertEquals(line, values[2], values[3]);
                // a calculated column
                assertEquals(line, values[2], values[4]);
                rows++;
            }
        }
        assertEquals(9, rows);
    }

    @Test
    public void testAttachmentsListsAndOldTexts() throws Exception {
        // made with DAO
        List<String> files = new ArrayList<>();
        BodyContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata,
                    ParseContext context, boolean outputHtml) throws IOException {
                files.add(metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY) + ": "
                        + new String(stream.readAllBytes(), StandardCharsets.ISO_8859_1));
            }
        });
        try (TikaInputStream stream = getStream("test-files/test_accessAttachments.accdb")) {
            new MSAccessParser().parse(stream, handler, new Metadata(), context);
        }
        // the picture is stored without compression
        assertEquals(List.of("first.txt: This is the first attached file.\r\n",
                "picture.jpg: \u00ff\u00d8\u00ff\u00e0\0\u0010JFIF\0\u0001\u00ff\u00d9",
                "second.txt: This is the second attached file.\r\n",
                "first.txt: This is the first attached file.\r\n"), files);
        String text = handler.toString();
        // the two texts with older versions are in the same hidden table, and one of
        // them is rich text
        for (String value : new String[] { "red", "green", "blue", ", Remark: first text 1", ", Remark: second text 1",
                ", Note: an old note", ", Note: a new note" }) {
            assertTrue(value, text.contains(value));
        }
        // the third text was empty between two versions
        String date = "[-0-9]{10} [:.0-9]+";
        assertTrue(text, Pattern.compile("text 3\\s+" + date + ", Remark: \\s+" + date + ", Remark: third text 3")
                .matcher(text).find());
        assertTrue(text, text.contains("AllPeople: SELECT"));

        // the preview has no files, but their names
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
                return false;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata,
                    ParseContext context, boolean outputHtml) {
                fail();
            }
        });
        handler = new BodyContentHandler();
        try (TikaInputStream stream = getStream("test-files/test_accessAttachments.accdb")) {
            new MSAccessParser().parse(stream, handler, new Metadata(), context);
        }
        assertTrue(handler.toString(), handler.toString().contains("picture.jpg"));
    }

    @Test
    public void testDamagedAttachments() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (InputStream stream = getStream("test-files/test_accessAttachments.accdb")) {
                Files.write(file.toPath(), stream.readAllBytes());
            }
            List<Attachment> attachments;
            List<Integer> hiddenTables = new ArrayList<>();
            try (Database db = new DatabaseBuilder(file).setReadOnly(true).open()) {
                Table table = db.getTable("People");
                attachments = ((ComplexValueForeignKey) table.getNextRow().get("Files")).getAttachments();
                for (Column column : table.getColumns()) {
                    if (column.getType() == DataType.COMPLEX_TYPE) {
                        Column key = ((ComplexColumnInfoImpl<?>) column.getComplexInfo())
                                .getComplexValueForeignKeyColumn();
                        hiddenTables.add(((TableImpl) key.getTable()).getTableDefPageNumber());
                    }
                }
            }
            // the values are found without the indexes of the hidden tables
            ByteBuffer content = ByteBuffer.wrap(Files.readAllBytes(file.toPath())).order(ByteOrder.LITTLE_ENDIAN);
            int indexes = 0;
            for (int page = 0; page < content.capacity(); page += 4096) {
                if (content.get(page) == PageTypes.INDEX_LEAF && hiddenTables.contains(content.getInt(page + 4))) {
                    write(file, page / 4096, 0, new int[4096]);
                    indexes++;
                }
            }
            assertTrue(indexes >= hiddenTables.size());
            List<byte[]> files = new ArrayList<>();
            assertTrue(getLines(file, false, files).contains("green"));
            assertEquals(4, files.size());
            byte[] firstFile = files.get(0);

            // the picture and the second text get a wrong length, also in the header of
            // the picture. Then the text is no longer marked as compressed. Jackcess
            // would never return from its header
            for (int[] damage : new int[][] { { 1, 9 }, { 1, 4 }, { 2, 4 }, { 2, 0 } }) {
                byte[] data = attachments.get(damage[0]).getEncodedFileData();
                int place = new String(content.array(), StandardCharsets.ISO_8859_1)
                        .indexOf(new String(data, StandardCharsets.ISO_8859_1)) + damage[1];
                data[damage[1]]--;
                content.put(place, data[damage[1]]);
                write(file, place / 4096, place % 4096, data[damage[1]]);
                files.clear();
                getLines(file, true, files);
                // extracted as it is, and the other files are still complete
                assertEquals(4, files.size());
                assertTrue(Arrays.equals(data, files.get(damage[0])));
                assertTrue(Arrays.equals(firstFile, files.get(0)));
                assertTrue(Arrays.equals(firstFile, files.get(3)));
            }
        } finally {
            file.delete();
        }
    }

    @Test
    public void testOldTextsWithoutTheirDate() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (InputStream stream = getStream("test-files/test_accessAttachments.accdb")) {
                Files.write(file.toPath(), stream.readAllBytes());
            }
            int page = 0;
            JetFormat format;
            try (Database db = new DatabaseBuilder(file).setReadOnly(true).open()) {
                TableImpl table = (TableImpl) db.getTable("People");
                format = table.getFormat();
                for (Column column : table.getColumns()) {
                    if (column.getName().startsWith("VersionHistory")) {
                        Column key = ((ComplexColumnInfoImpl<?>) column.getComplexInfo())
                                .getComplexValueForeignKeyColumn();
                        page = ((TableImpl) key.getTable()).getTableDefPageNumber();
                    }
                }
            }
            // the date in the definition of the hidden table becomes a number
            byte[] content = Files.readAllBytes(file.toPath());
            int place = format.OFFSET_INDEX_DEF_BLOCK
                    + content[page * 4096 + format.OFFSET_NUM_INDEXES] * format.SIZE_INDEX_DEFINITION;
            while (content[page * 4096 + place] != DataType.SHORT_DATE_TIME.getValue()) {
                place += format.SIZE_COLUMN_HEADER;
            }
            write(file, page, place, DataType.DOUBLE.getValue());
            String text = String.join("\n", getLines(file, true));
            assertTrue(text, text.contains("Remark: first text 1"));
            assertTrue(text, text.contains("third text 3"));
        } finally {
            file.delete();
        }
    }

    @Test
    public void testFormsOfExtendedDates() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2019, file)) {
                Table table = new TableBuilder("Dates").addColumn(new ColumnBuilder("Moment", DataType.EXT_DATE_TIME))
                        .toTable(db);
                table.addRow(LocalDateTime.of(2020, 1, 2, 3, 4, 5));
                table.addRow(LocalDateTime.of(2020, 1, 2, 3, 4, 6));
                table.addRow(LocalDateTime.of(2020, 1, 2, 3, 4, 7));
                table.addRow(LocalDateTime.of(2020, 1, 2, 3, 4, 8));
                table.addRow(LocalDateTime.of(2020, 1, 2, 3, 4, 9));
            }
            // whole seconds, as the window of Access and an UPDATE write them
            replace(file, "0000000000000737425:0000000110460000000:7", "0000000000000737425:0000000000000011046:0");
            // fewer digits for the days, as DAO writes them. The last bytes have no meaning
            replace(file, "0000000000000737425:0000000110470000000:7\0",
                    "000000000737425:0000000110470000000:7\0\u0001\u0002\u0003\u0004");
            // Access reads these too
            replace(file, "0000000000000737425:0000000110480000000:7\0", "0000000000000737425:0000000110480000000:7x");
            replace(file, "0000000000000737425:0000000110490000000:7", " 000000000000737425:+000000110490000000:7");
            BodyContentHandler handler = new BodyContentHandler(-1);
            parse(file, handler, new ArrayList<>());
            String[] values = handler.toString().strip().split("\\s*\n\\s*");
            assertEquals(Arrays.asList("Dates", "Moment", "2020-01-02 03:04:05", "2020-01-02 03:04:06",
                    "2020-01-02 03:04:07", "2020-01-02 03:04:08", "2020-01-02 03:04:09"), Arrays.asList(values));
        } finally {
            file.delete();
        }
    }

    @Test
    public void testNamesAndPathsOfFiles() throws Exception {
        byte[] content = "content".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        new Ole10Native("b.txt", "C:\\Users\\maria\\b.txt", "C:\\Temp\\b.txt", content).writeOut(packed);
        List<byte[]> files = new ArrayList<>();
        String text = getText(db -> {
            Table table = new TableBuilder("Files").addColumn(new ColumnBuilder("Data", DataType.OLE)).toTable(db);
            table.addRow(new OleBlob.Builder().setSimplePackageBytes(content).setSimplePackageFileName("a.txt")
                    .setSimplePackageFilePath("C:\\Users\\maria\\a.txt").toBlob());
            table.addRow(getOleObject(Ole10Native.OLE10_NATIVE, packed.toByteArray()));
            table.addRow(getOleObject("__substg1.0_0037001F", "Bill 10/12".getBytes(StandardCharsets.UTF_16LE)));
            // the name of an empty file is still important
            table.addRow(new OleBlob.Builder().setSimplePackageBytes(new byte[0]).setSimplePackageFileName("c.txt")
                    .setSimplePackageFilePath("C:\\Users\\maria\\c.txt").toBlob());
        }, files);
        assertEquals(4, files.size());
        assertTrue(Arrays.equals(content, files.get(0)));
        assertTrue(Arrays.equals(content, files.get(1)));
        assertEquals(0, files.get(3).length);
        for (String value : new String[] { "C:\\Users\\maria\\a.txt", "C:\\Users\\maria\\b.txt",
                ExtraProperties.MESSAGE_SUBJECT + "=Bill 10/12", "C:\\Users\\maria\\c.txt" }) {
            assertTrue(value + " in " + text, text.contains(value));
        }
    }

    private static OleBlob getOleObject(String entryName, byte[] entry) throws IOException {
        try (POIFSFileSystem container = new POIFSFileSystem();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            container.createDocument(new ByteArrayInputStream(entry), entryName);
            container.writeFilesystem(out);
            return new OleBlob.Builder().setOtherBytes(out.toByteArray()).setPackagePrettyName("Object")
                    .setPackageClassName("Object").setPackageTypeName("Object").toBlob();
        }
    }

    /**
     * Changes bytes at a position in a page of the file.
     */
    private static void write(File file, int page, int position, int... bytes) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.seek(page * 4096L + position);
            for (int b : bytes) {
                raf.write(b);
            }
        }
    }

    private static List<String> getLines(File file, boolean isDamaged) throws Exception {
        return getLines(file, isDamaged, new ArrayList<>());
    }

    private static List<String> getLines(File file, boolean isDamaged, List<byte[]> embeddedFiles) throws Exception {
        BodyContentHandler handler = new BodyContentHandler(-1);
        // an endless loop can't be interrupted
        Exception[] error = new Exception[1];
        Thread thread = new Thread(() -> {
            try {
                parse(file, handler, embeddedFiles);
            } catch (Exception e) {
                error[0] = e;
            }
        });
        thread.setDaemon(true);
        thread.start();
        thread.join(30000);
        assertFalse("endless loop", thread.isAlive());
        assertEquals(String.valueOf(error[0]), isDamaged, error[0] instanceof TikaException);
        return Arrays.asList(handler.toString().strip().split("\\s*\n\\s*"));
    }

    /**
     * Creates a table with a thousand rows, and adds the lines of its text to the list.
     */
    private static Table addPeople(Database db, String tableName, List<String> lines) throws IOException {
        Table table = new TableBuilder(tableName).addColumn(new ColumnBuilder("Name", DataType.TEXT)).toTable(db);
        lines.addAll(Arrays.asList(tableName, "Name"));
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            rows.add(new Object[] { "person" + i });
            lines.add("person" + i);
        }
        table.addRows(rows);
        return table;
    }

    @Test
    public void testDamagedPages() throws Exception {
        int[] zeros = new int[513];
        zeros[0] = 2560;
        // position in the first page of the table and the new bytes: too many, too few
        // and negative rows, a page of another table, a page of long texts, an unused page,
        // a wrong number of the table, a wrong place of a row, an overwritten area
        int[][] damages = { { 12, 0xff, 0x0f }, { 12, 20, 0 }, { 12, 0xff, 0xff }, { 4, 2 }, { 4, 'L', 'V', 'A', 'L' },
                { 0, 9 }, { 4, 99 }, { 21, 0 }, zeros };
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            List<String> allLines = new ArrayList<>();
            int page;
            int rows = 0;
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                Table table = addPeople(db, "People", allLines);
                page = ((RowIdImpl) table.getNextRow().getId()).getPageNumber();
                table.reset();
                for (Row row : table) {
                    rows += ((RowIdImpl) row.getId()).getPageNumber() == page ? 1 : 0;
                }
            }
            byte[] content = Files.readAllBytes(file.toPath());
            int[] expectedRows = { 0, rows - 20, rows, rows, rows, rows, 0, 2 };
            for (int i = 0; i < damages.length; i++) {
                Files.write(file.toPath(), content);
                write(file, page, damages[i][0], Arrays.copyOfRange(damages[i], 1, damages[i].length));
                List<String> foundLines = getLines(file, true);
                int missingRows = allLines.size() - foundLines.size();
                if (i < expectedRows.length) {
                    assertEquals("damage " + i, expectedRows[i], missingRows);
                } else {
                    assertTrue("damage " + i, missingRows > 0 && missingRows < rows);
                }
                // no row is repeated or invented
                List<String> lines = new ArrayList<>(allLines);
                lines.retainAll(foundLines);
                assertEquals("damage " + i, lines, foundLines);
            }
        } finally {
            file.delete();
        }
    }

    @Test
    public void testMissingPageDoesNotRepeatRows() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            List<String> lines = new ArrayList<>();
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                Table table = addPeople(db, "People", lines);
                // these rows are moved to new pages at the end of the file
                for (int i = 0; i < 40; i++) {
                    Row row = table.getNextRow();
                    row.put("Name", "moved" + i + " " + "x".repeat(200));
                    table.updateRow(row);
                    lines.set(i + 2, row.getString("Name"));
                }
            }
            try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                raf.setLength(raf.length() - 4096);
            }
            List<String> foundLines = getLines(file, true);
            assertTrue(foundLines.size() + " of " + lines.size(), foundLines.size() < lines.size());
            assertTrue(foundLines.contains("person999"));
            lines.retainAll(foundLines);
            assertEquals(lines, foundLines);
        } finally {
            file.delete();
        }
    }

    @Test
    public void testDamagedCatalog() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            List<String> lines = new ArrayList<>();
            Map<String, Row> entries = new HashMap<>();
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                for (int i = 100; i < 200; i++) {
                    new TableBuilder("Table" + i).addColumn(new ColumnBuilder("Name" + i, DataType.TEXT)).toTable(db)
                            .addRow("value" + i);
                    lines.addAll(Arrays.asList("Table" + i, "Name" + i, "value" + i));
                }
                Table objects = db.getSystemTable("MSysObjects");
                for (Row row : objects) {
                    entries.put(row.getString("Name"), row);
                }
                // these entries are moved to new pages at the end of the file
                for (int i = 100; i < 150; i++) {
                    Row row = entries.get("Table" + i);
                    row.put("ForeignName", "x".repeat(200));
                    objects.updateRow(row);
                }
            }
            assertEquals(lines, getLines(file, false));
            byte[] content = Files.readAllBytes(file.toPath());

            // one entry is overwritten
            RowIdImpl entry = (RowIdImpl) entries.get("Table150").getId();
            int page = entry.getPageNumber();
            write(file, page, getPlace(content, page * 4096, entry.getRowNumber()), new int[50]);
            List<String> expectedLines = new ArrayList<>(lines);
            expectedLines.subList(150, 153).clear();
            assertEquals(expectedLines, getLines(file, true));
            // it was moved, and the pointer that it left behind is overwritten
            int flags = 15 + 2 * entry.getRowNumber();
            write(file, page, flags, content[page * 4096 + flags] | 0x40);
            assertEquals(expectedLines, getLines(file, true));
            // the entry has no parent: it ends with a bit for each value that it has
            Files.write(file.toPath(), content);
            int values = getPlace(content, page * 4096, entry.getRowNumber() - 1) - 3;
            write(file, page, values, content[page * 4096 + values] & ~2);
            assertEquals(expectedLines, getLines(file, true));
            // its place in the page is damaged. The next entry ends there
            Files.write(file.toPath(), content);
            write(file, page, flags - 1, 0xff, 0x1f);
            expectedLines.subList(150, 153).clear();
            assertEquals(expectedLines, getLines(file, true));

            // all the entries of a page are overwritten
            write(file, page, 0, new int[4096]);
            expectedLines = new ArrayList<>(lines);
            for (int i = 100; i < 200; i++) {
                if (((RowIdImpl) entries.get("Table" + i).getId()).getPageNumber() == page) {
                    expectedLines.removeAll(Arrays.asList("Table" + i, "Name" + i, "value" + i));
                }
            }
            assertTrue(expectedLines.size() >= 100);
            assertEquals(expectedLines, getLines(file, true));

            // the end of the file is missing, with some of the entries that were moved
            Files.write(file.toPath(), Arrays.copyOf(content, content.length - 3 * 4096));
            List<String> foundLines = getLines(file, true);
            assertTrue(foundLines.contains("value100") && foundLines.containsAll(lines.subList(150, 300)));
            assertTrue(foundLines.size() < lines.size());
            expectedLines = new ArrayList<>(lines);
            expectedLines.retainAll(foundLines);
            assertEquals(expectedLines, foundLines);

            // the same pages are there, but they were overwritten with a text
            byte[] text = "The quick brown fox jumps over the lazy dog. ".repeat(300).getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(text, 0, content, content.length - 3 * 4096, 3 * 4096);
            Files.write(file.toPath(), content);
            assertEquals(expectedLines, getLines(file, true));
        } finally {
            file.delete();
        }
    }

    @Test
    public void testDamagedIndexesOfTheCatalog() throws Exception {
        byte[] content;
        try (InputStream stream = getStream("test-files/test_accessDates.accdb")) {
            content = stream.readAllBytes();
        }
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            Files.write(file.toPath(), content);
            List<String> lines = getLines(file, false);
            int indexes = 0;
            for (int page = 0; page < content.length; page += 4096) {
                // a page of an index of the catalog, whose definition is on page 2
                if (content[page] == 4 && content[page + 4] == 2 && content[page + 5] == 0) {
                    int number = page / 4096;
                    // zeros, without most of its entries, or naming itself as the next page or as
                    // its last child, which would never end. The tables are found without it
                    int[][] damages = { new int[4097], new int[31], { 16, number }, { 20, number } };
                    damages[1][0] = 27;
                    for (int[] damage : damages) {
                        Files.write(file.toPath(), content);
                        write(file, number, damage[0], Arrays.copyOfRange(damage, 1, damage.length));
                        assertEquals(lines, getLines(file, true));
                    }
                    indexes++;
                }
            }
            assertEquals(2, indexes);

            // with a wrong place of a row, the catalog can only be read with its indexes
            int catalogPage = 0;
            while (content[catalogPage * 4096] != 1 || content[catalogPage * 4096 + 4] != 2) {
                catalogPage++;
            }
            Files.write(file.toPath(), content);
            write(file, catalogPage, 16, 15);
            assertEquals(lines, getLines(file, true));

            // the definition of the table names itself as the next page
            int definitionPage;
            int otherPage;
            Files.write(file.toPath(), content);
            try (Database db = new DatabaseBuilder(file).open()) {
                new TableBuilder("Names").addColumn(new ColumnBuilder("Name", DataType.TEXT)).toTable(db)
                        .addRow("maria");
                definitionPage = ((TableImpl) db.getTable("Dates")).getTableDefPageNumber();
                otherPage = ((TableImpl) db.getSystemTable("MSysRelationships")).getTableDefPageNumber();
            }
            write(file, definitionPage, 4, definitionPage);
            assertTrue(getLines(file, true).containsAll(lines));
            // two definitions name each other, which would never end. Other tables are
            // still found
            write(file, definitionPage, 4, otherPage);
            write(file, otherPage, 4, definitionPage);
            assertTrue(getLines(file, true).contains("maria"));
        } finally {
            file.delete();
        }
    }

    /**
     * Returns where a row begins in its page.
     */
    private static int getPlace(byte[] content, int page, int row) {
        return ((content[page + 14 + 2 * row] & 0xff) | (content[page + 15 + 2 * row] & 0xff) << 8) & 0x1fff;
    }

    @Test
    public void testLostRowsAreReported() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            int page;
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                Table table = new TableBuilder("People").addColumn(new ColumnBuilder("Name", DataType.TEXT))
                        .addIndex(new IndexBuilder("Names").addColumns("Name")).toTable(db);
                page = ((TableImpl) table).getTableDefPageNumber();
            }
            // the number of rows in the definition of the table. Access can leave a wrong
            // one there after a transaction that was undone
            write(file, page, 16, 5);
            assertEquals(Arrays.asList("People", "Name"), getLines(file, false));
            try (Database db = DatabaseBuilder.open(file)) {
                db.getTable("People").addRow("maria");
            }
            assertEquals(Arrays.asList("People", "Name", "maria"), getLines(file, false));
            // the list of the pages of the table is in a row of another page
            byte[] content = Files.readAllBytes(file.toPath());
            int pointer = page * 4096 + 55;
            int listPage = (content[pointer + 1] & 0xff) | (content[pointer + 2] & 0xff) << 8;
            write(file, listPage, getPlace(content, listPage * 4096, content[pointer]), new int[69]);
            assertEquals(Arrays.asList("People", "Name"), getLines(file, true));
            // the same with an index that has no entries and names itself as the next page
            for (int index = 0; index < content.length / 4096; index++) {
                if (content[index * 4096] == 4 && content[index * 4096 + 4] == page) {
                    write(file, index, 27, new int[453]);
                    write(file, index, 16, index);
                }
            }
            assertEquals(Arrays.asList("People", "Name"), getLines(file, true));
        } finally {
            file.delete();
        }
    }

    @Test
    public void testDamagedNumberOfColumnsDoesNotHideRows() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            int page;
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                Table table = new TableBuilder("People").addColumn(new ColumnBuilder("Name", DataType.TEXT))
                        .addColumn(new ColumnBuilder("City", DataType.TEXT)).toTable(db);
                table.addRow("maria", "rio");
                page = ((TableImpl) table).getTableDefPageNumber();
            }
            // the most columns that a row can have
            write(file, page, 41, 1, 0);
            assertTrue(String.join(" ", getLines(file, false)).contains("maria"));
        } finally {
            file.delete();
        }
    }

    /**
     * Makes the first row of a table so long that it is moved to another page, and
     * returns the page where a pointer to it is left behind.
     */
    private static int moveFirstRow(Table table) throws IOException {
        Row row = table.getNextRow();
        row.put("Name", "long name ".repeat(20));
        table.updateRow(row);
        TableImpl.RowState rowState = ((TableImpl) table).createRowState();
        TableImpl.positionAtRowHeader(rowState, (RowIdImpl) row.getId());
        assertTrue(rowState.isOverflow());
        return ((RowIdImpl) row.getId()).getPageNumber();
    }

    @Test
    public void testDamagedPointers() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            List<String> expectedLines = new ArrayList<>();
            int page;
            int otherPage;
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                page = moveFirstRow(addPeople(db, "People", expectedLines));
                expectedLines.remove("person0");
                otherPage = moveFirstRow(addPeople(db, "Residents", expectedLines));
                expectedLines.set(expectedLines.indexOf("person0"), "long name ".repeat(20).strip());
            }
            byte[] content = Files.readAllBytes(file.toPath());
            int place = getPlace(content, page * 4096, 0);
            byte[] pointer = Arrays.copyOfRange(content, page * 4096 + place, page * 4096 + place + 4);
            int otherPlace = otherPage * 4096 + getPlace(content, otherPage * 4096, 0);
            int pageCount = content.length / 4096;
            // a row and its page: the first page of the file, which looks like a pointer to
            // itself, a page after its end, a missing row, a row that was not moved, and a
            // moved row of another table
            int[][] damages = { { 0, 0, 0 }, { 0, pageCount, pageCount >> 8 }, { 250, page, page >> 8 },
                    { 5, page, page >> 8 },
                    { content[otherPlace], content[otherPlace + 1], content[otherPlace + 2] } };
            for (int[] damage : damages) {
                write(file, page, place, damage);
                assertEquals(expectedLines, getLines(file, true));
            }
            // the pointer is right, but not the new place of the row
            Files.write(file.toPath(), content);
            int newPage = (pointer[1] & 0xff) | (pointer[2] & 0xff) << 8;
            write(file, newPage, 14 + 2 * pointer[0], 0xff, 0x9f);
            assertEquals(expectedLines, getLines(file, true));
            // the new place is a pointer to itself
            Files.write(file.toPath(), content);
            int flags = 15 + 2 * pointer[0];
            write(file, newPage, flags, content[newPage * 4096 + flags] | 0x40);
            write(file, newPage, getPlace(content, newPage * 4096, pointer[0]), pointer[0], pointer[1], pointer[2], 0);
            assertEquals(expectedLines, getLines(file, true));
        } finally {
            file.delete();
        }
    }

    @Test
    public void testDamagedPropertiesDoNotHideTheTable() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                new TableBuilder("People").addColumn(new ColumnBuilder("Name", DataType.MEMO)
                        .putProperty("Description", DataType.TEXT, "somethinglikeaname")).toTable(db).addRow("maria");
            }
            // the properties begin with this signature
            String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
            int description = content.indexOf(
                    new String("Description".getBytes(StandardCharsets.UTF_16LE), StandardCharsets.ISO_8859_1));
            int signature = content.lastIndexOf("MR2\0", description);
            assertTrue(signature > 0);
            write(file, 0, signature, 'X');
            assertEquals(Arrays.asList("People", "Name", "maria"), getLines(file, true));
        } finally {
            file.delete();
        }
    }

    @Test
    public void testColumnsForReplicationAreNotExtracted() throws Exception {
        File file = File.createTempFile("iped-access-test", ".mdb");
        try {
            int page;
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2000, file)) {
                Table table = new TableBuilder("People").addColumn(new ColumnBuilder("Photo", DataType.OLE))
                        .addColumn(new ColumnBuilder("s_Lineage", DataType.OLE)).toTable(db);
                table.addRow(new byte[] { 1, 2, 3, 4 }, new byte[] { 5, 6, 7, 8 });
                page = ((TableImpl) table).getTableDefPageNumber();
            }
            List<byte[]> files = new ArrayList<>();
            parse(file, new BodyContentHandler(-1), files);
            assertEquals(2, files.size());
            // the definition of a column begins with its type, and byte 15 has the flags.
            // A program can also hide a column of the user
            String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
            int column = page * 4096;
            for (int i = 0; i < 2; i++) {
                column = content.indexOf("\u000b\u0059\u0006\0\0", column + 1);
                assertTrue(column > 0 && column < (page + 1) * 4096);
                write(file, 0, column + 15, content.charAt(column + 15) | 0x10);
            }
            files.clear();
            parse(file, new BodyContentHandler(-1), files);
            assertEquals(1, files.size());
            assertEquals(1, files.get(0)[0]);
        } finally {
            file.delete();
        }
    }

    private static void addQuery(Database db, String name, Object[][] rows) throws IOException {
        Table objects = db.getSystemTable("MSysObjects");
        Integer parentId = null;
        for (Row row : objects) {
            if ("Tables".equals(row.get("Name"))) {
                parentId = row.getInt("Id");
            }
        }
        Map<String, Object> query = new HashMap<>();
        query.put("Id", 4711);
        query.put("ParentId", parentId);
        query.put("Name", name);
        query.put("Type", (short) 5);
        query.put("Flags", 0);
        objects.addRowFromMap(query);
        Table parts = db.getSystemTable("MSysQueries");
        for (Object[] row : rows) {
            Map<String, Object> part = new HashMap<>();
            part.put("ObjectId", 4711);
            part.put("Attribute", row[0]);
            part.put("Order", new byte[4]);
            part.put("Flag", row[1]);
            part.put("Name1", row[2]);
            part.put("Expression", row[3]);
            parts.addRowFromMap(part);
        }
    }

    @Test
    public void testQueryWithNewerParameterType() throws Exception {
        // type of the query, a parameter of the type Large Number, a table, a condition
        Object[][] rows = { { (byte) 1, (short) 1, null, null }, { (byte) 2, (short) 19, "phonenumber", null },
                { (byte) 5, null, "People", null }, { (byte) 8, null, null, "Phone = phonenumber" } };
        String text = getText(db -> addQuery(db, "Search", rows), new ArrayList<>());
        assertTrue(text, text.contains("phonenumber People Phone = phonenumber"));
    }

    @Test
    public void testOverwrittenTextsAndQueriesAreReported() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            int queryPage;
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2010, file)) {
                new TableBuilder("Notes").addColumn(new ColumnBuilder("Note", DataType.MEMO)).toTable(db)
                        .addRow("first " + "lorem ipsum ".repeat(2000) + "middle" + " lorem ipsum".repeat(2000));
                addQuery(db, "Names", new Object[][] { { (byte) 1, (short) 1, null, null },
                        { (byte) 5, null, "People", null }, { (byte) 6, null, null, "FirstName" } });
                queryPage = ((TableImpl) db.getSystemTable("MSysQueries")).getOwnedPagesCursor().getNextPage();
            }
            String text = String.join("\n", getLines(file, false));
            assertTrue(text, text.contains("middle") && text.contains("SELECT FirstName"));
            byte[] content = Files.readAllBytes(file.toPath());
            int textPage = new String(content, StandardCharsets.ISO_8859_1)
                    .indexOf(new String("middle".getBytes(StandardCharsets.UTF_16LE), StandardCharsets.ISO_8859_1))
                    / 4096;
            assertTrue(textPage > 0);
            write(file, textPage, 0, new int[4096]);
            text = String.join("\n", getLines(file, true));
            assertTrue(text, text.contains("first lorem ipsum") && text.contains("SELECT FirstName"));

            Files.write(file.toPath(), content);
            // only the rows, which are at the end of the page
            write(file, queryPage, 2048, new int[2048]);
            text = String.join("\n", getLines(file, true));
            assertTrue(text, text.contains("middle"));
        } finally {
            file.delete();
        }
    }

    @Test
    public void testLinkOfAnOlderKindIsNotDamaged() throws Exception {
        ByteArrayOutputStream link = new ByteArrayOutputStream();
        // header of Access and names, then the OLE object with its type, name and path
        link.write(HexFormat.of().parseHex("151c2200010000000700070014001b00ffffffff5042727573680050427275736800"));
        link.write(HexFormat.of().parseHex("010500000100000007000000504272757368000d000000"));
        link.write("C:\\photo.bmp\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0".getBytes(StandardCharsets.US_ASCII));
        List<byte[]> files = new ArrayList<>();
        getText(db -> new TableBuilder("Files").addColumn(new ColumnBuilder("Data", DataType.OLE)).toTable(db)
                .addRow(link.toByteArray()), files);
        assertEquals(1, files.size());
        assertTrue(new String(files.get(0), StandardCharsets.US_ASCII).contains("C:\\photo.bmp"));
    }

    @Test
    public void testPicturesFromTheClipboard() throws Exception {
        // a green and a red pixel without the header of a BMP file: with 24 bits, with
        // 8 and 1 bits and a palette, and with 32 bits and masks for the colors
        String header = "28000000020000000100000001001800000000000000000000000000000000000000000000000000";
        String greenAndRed = "00ff00000000ff00";
        String[] bitmaps = { header + "00ff000000ff0000",
                header.replace("01001800", "01000800").replaceAll("0{16}$", "0200000000000000") + greenAndRed
                        + "00010000",
                header.replace("01001800", "01000100") + greenAndRed + "40000000",
                header.replace("0100180000000000", "0100200003000000") + "0000ff0000ff0000ff000000" + greenAndRed };
        String oldBitmap = "0c000000020001000100180000ff000000ff0000" + "00".repeat(40);
        String metafile = "0100090000030c000000000003000000000003000000000000000000";
        List<byte[]> files = new ArrayList<>();
        getText(db -> {
            Table table = new TableBuilder("Pictures").addColumn(new ColumnBuilder("Data", DataType.OLE)).toTable(db);
            for (String bitmap : bitmaps) {
                table.addRow(getPicture("DIB", bitmap));
            }
            // with the kind of the size, 10 mm x 20 mm
            table.addRow(getPicture("METAFILEPICT", "0800e803d0070000" + metafile));
            // another kind of size, and a bitmap with the oldest kind of description
            table.addRow(getPicture("METAFILEPICT", "0100e803d0070000" + metafile));
            table.addRow(getPicture("DIB", oldBitmap));
        }, files);
        assertEquals(7, files.size());
        for (int i = 0; i < bitmaps.length; i++) {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(files.get(i)));
            assertEquals(2, image.getWidth());
            assertEquals("bitmap " + i, 0xff00ff00, image.getRGB(0, 0));
            assertEquals("bitmap " + i, 0xffff0000, image.getRGB(1, 0));
        }
        // the size in hundredths of a millimeter (2540 in an inch), and a checksum
        assertEquals("d7cdc69a000000000000e803d007ec0900000000c55a" + metafile, HexFormat.of().formatHex(files.get(4)));
        assertEquals(metafile, HexFormat.of().formatHex(files.get(5)));
        assertEquals(oldBitmap, HexFormat.of().formatHex(files.get(6)));
    }

    private static OleBlob getPicture(String type, String bytes) throws IOException {
        return new OleBlob.Builder().setOtherBytes(HexFormat.of().parseHex(bytes)).setPackagePrettyName("Picture")
                .setPackageClassName("Picture").setPackageTypeName(type).toBlob();
    }

    @Test
    public void testDamagedObjectsDoNotStopTheParsing() throws Exception {
        byte[] picture = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
        List<byte[]> files = new ArrayList<>();
        BodyContentHandler handler = new BodyContentHandler(-1);
        try {
            parse(db -> {
                Table table = new TableBuilder("Files").addColumn(new ColumnBuilder("Name", DataType.TEXT))
                        .addColumn(new ColumnBuilder("Data", DataType.OLE)).toTable(db);
                byte[] object;
                try (InputStream stream = new OleBlob.Builder().setOtherBytes(picture).setPackagePrettyName("PBrush")
                        .setPackageClassName("PBrush").setPackageTypeName("PBrush").toBlob().getBinaryStream()) {
                    object = stream.readAllBytes();
                }
                // the length stands before the picture
                int position = new String(object, StandardCharsets.ISO_8859_1)
                        .indexOf(new String(picture, StandardCharsets.ISO_8859_1));
                // an object without its end
                table.addRow("incomplete", Arrays.copyOf(object, position + 10));
                object[position - 1] = -1;
                table.addRow("before", null);
                table.addRow("damaged", object);
                table.addRow("after", null);
                for (String name : new String[] { "LinkA", "LinkB", "LinkC" }) {
                    db.createLinkedTable(name, "C:\\other\\" + name + ".accdb", "Remote");
                }
                Table objects = db.getSystemTable("MSysObjects");
                for (Row row : objects) {
                    if ("LinkB".equals(row.get("Name"))) {
                        row.put("Name", null);
                        objects.updateRow(row);
                    }
                }
            }, handler, files);
            fail("the damage must be reported");
        } catch (TikaException e) {
            String text = handler.toString();
            for (String value : new String[] { "before", "damaged", "after", "LinkA.accdb", "LinkB.accdb",
                    "LinkC.accdb" }) {
                assertTrue(value + " in " + text, text.contains(value));
            }
            assertEquals(2, files.size());
            assertTrue(Arrays.equals(Arrays.copyOf(picture, 10), files.get(0)));
            // the picture is in the data that was extracted as it is
            assertTrue(new String(files.get(1), StandardCharsets.ISO_8859_1)
                    .contains(new String(picture, StandardCharsets.ISO_8859_1)));
        }
    }

    @Test
    public void testNumbersAreNotChanged() throws Exception {
        String text = getText(db -> {
            Table table = new TableBuilder("Numbers").addColumn(new ColumnBuilder("Large", DataType.BIG_INT))
                    .addColumn(new ColumnBuilder("Money", DataType.MONEY))
                    .addColumn(new ColumnBuilder("Double", DataType.DOUBLE))
                    .addColumn(new ColumnBuilder("Byte", DataType.BYTE))
                    .addColumn(new ColumnBuilder("Moment", DataType.EXT_DATE_TIME)).toTable(db);
            LocalDateTime moment = LocalDateTime.of(2022, 5, 6, 7, 8, 9, 123456700);
            table.addRow(5511987654321L, new BigDecimal("1234.5678"), 5511912345678d, (byte) 200, moment);
            table.addRow(null, new BigDecimal("0.0042"), 0.25, null, null);
            table.addRow(null, new BigDecimal("-1500"), 1.5e300, null, null);
        }, new ArrayList<>());
        List<String> values = Arrays.asList(text.split("\\s*[\t\n]\\s*"));
        String[] expectedValues = { "5511987654321", "\u00a4\u00a01,234.5678", "5511912345678", "200",
                "2022-05-06 07:08:09.1234567", "\u00a4\u00a00.0042", "0.25", "-\u00a4\u00a01,500.00", "1.5E300" };
        for (String value : expectedValues) {
            assertTrue(value + " in " + values, values.contains(value));
        }
    }

    @Test
    public void testLongRichText() throws Exception {
        String text = getText(db -> {
            ColumnBuilder richText = new ColumnBuilder("Note", DataType.MEMO).putProperty("TextFormat", DataType.BYTE,
                    (byte) 1);
            Table table = new TableBuilder("Notes").addColumn(richText).toTable(db);
            table.addRow("<div>first <b>note</b></div>");
            table.addRow("<div>" + "lorem ipsum ".repeat(10000) + "lastword</div>");
            table.addRow("<div>nextrow</div>");
        }, new ArrayList<>());
        assertTrue(text.contains("first note"));
        assertTrue(text.contains("lastword"));
        assertTrue(text.contains("nextrow"));
    }

    @Test
    public void testFilesInOleFields() throws Exception {
        byte[] picture = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
        byte[] document;
        try (POIFSFileSystem container = new POIFSFileSystem();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            container.createDocument(new ByteArrayInputStream(new byte[5000]), "WordDocument");
            container.writeFilesystem(out);
            document = out.toByteArray();
        }
        List<byte[]> files = new ArrayList<>();
        String text = getText(db -> {
            Table table = new TableBuilder("Files").addColumn(new ColumnBuilder("Name", DataType.TEXT))
                    .addColumn(new ColumnBuilder("Data", DataType.OLE)).toTable(db);
            table.addRow("picture", picture);
            table.addRow("package", new OleBlob.Builder().setSimplePackageBytes(picture)
                    .setSimplePackageFileName("a.png").setSimplePackageFilePath("C:\\a.png").toBlob());
            table.addRow("document", new OleBlob.Builder().setOtherBytes(document).setPackagePrettyName("Document")
                    .setPackageClassName("Word.Document.8").setPackageTypeName("Word.Document.8").toBlob());
            table.addRow("link",
                    new OleBlob.Builder().setLinkFileName("b.png").setLinkPath("C:\\other\\b.png").toBlob());
            table.addRow("empty", null);
        }, files);
        // the bytes are the same, so hash databases know the files
        assertEquals(3, files.size());
        assertTrue(Arrays.equals(picture, files.get(0)));
        assertTrue(Arrays.equals(picture, files.get(1)));
        assertTrue(Arrays.equals(document, files.get(2)));
        assertTrue(text, text.contains("C:\\other\\b.png"));
    }

    @Test
    public void testDamagedValueDoesNotStopTheParsing() throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2019, file)) {
                Table table = new TableBuilder("First").addColumn(new ColumnBuilder("Name", DataType.TEXT))
                        .addColumn(new ColumnBuilder("Moment", DataType.EXT_DATE_TIME)).toTable(db);
                table.addRow("before", LocalDateTime.of(2020, 1, 2, 3, 4, 5));
                table.addRow("damaged", LocalDateTime.of(2021, 1, 2, 3, 4, 5));
                table.addRow("after", LocalDateTime.of(2022, 1, 2, 3, 4, 5));
                Table last = new TableBuilder("Last").addColumn(new ColumnBuilder("Name", DataType.TEXT)).toTable(db);
                last.addRow("lastvalue");
            }
            // 2021-01-02 is stored as a text with the number of the day
            replace(file, "0000000000000737791:", "x000000000000737791:");
            BodyContentHandler handler = new BodyContentHandler(-1);
            try (TikaInputStream stream = TikaInputStream.get(file.toPath())) {
                new MSAccessParser().parse(stream, handler, new Metadata(), new ParseContext());
                fail("the damage must be reported");
            } catch (TikaException e) {
                String text = handler.toString();
                String[] expectedValues = { "before", "2020-01-02 03:04:05", "damaged", "after", "2022-01-02 03:04:05",
                        "lastvalue" };
                for (String value : expectedValues) {
                    assertTrue(value + " in " + text, text.contains(value));
                }
            }
        } finally {
            file.delete();
        }
    }

    @Test
    public void testMSAccessHandler() throws IOException, SAXException, TikaException {

        String filepath = "test-files/test_mdb.mdb";
        MSAccessParser parser = new MSAccessParser();
        Metadata metadata = new Metadata();
        BodyContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        context.set(Parser.class, parser);
        try (TikaInputStream stream = getStream(filepath)) {
            parser.parse(stream, handler, metadata, context);

            String hts = handler.toString();

            assertTrue(hts.contains("Email_Address"));
            assertTrue(hts.contains("test@test.pf.com"));
            assertTrue(hts.contains("gege@baba.pf.com"));
            assertTrue(hts.contains("sergiomorales@moral.com"));

            assertTrue(hts.contains("First_Name"));
            assertTrue(hts.contains("pftest"));
            assertTrue(hts.contains("geraldo"));
            assertTrue(hts.contains("sérgio"));

            assertTrue(hts.contains("Last_Name"));
            assertTrue(hts.contains("supertest"));
            assertTrue(hts.contains("barba"));
            assertTrue(hts.contains("mörales"));

            assertTrue(hts.contains("Address"));
            assertTrue(hts.contains("asasul"));
            assertTrue(hts.contains("praia do cabo"));
            assertTrue(hts.contains("sèrgiocitý"));

            assertTrue(hts.contains("City"));
            assertTrue(hts.contains("brasilia"));
            assertTrue(hts.contains("rio de fevereiro"));
            assertTrue(hts.contains("curitiba"));

            assertTrue(hts.contains("State"));
            assertTrue(hts.contains("df"));
            assertTrue(hts.contains("rf"));
            assertTrue(hts.contains("pr"));

            assertTrue(hts.contains("Country"));
            assertTrue(hts.contains("brazil"));
            assertTrue(hts.contains("uniao dos estados do brazil"));
            assertTrue(hts.contains("federação brasileira"));

        }

    }

}
