package iped.parsers.database;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.File;
import java.io.RandomAccessFile;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.TimeZone;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.OfficeOpenXMLExtended;
import com.healthmarketscience.jackcess.ColumnBuilder;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableBuilder;
import com.healthmarketscience.jackcess.util.OleBlob;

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
     * list.
     */
    private static String getText(TableWriter writer, List<byte[]> embeddedFiles) throws Exception {
        File file = File.createTempFile("iped-access-test", ".accdb");
        try {
            try (Database db = DatabaseBuilder.create(Database.FileFormat.V2019, file)) {
                writer.write(db);
            }
            return getText(file, embeddedFiles);
        } finally {
            file.delete();
        }
    }

    private static String getText(File file, List<byte[]> embeddedFiles) throws Exception {
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata,
                    ParseContext context, boolean outputHtml) throws IOException {
                embeddedFiles.add(stream.readAllBytes());
            }
        });
        BodyContentHandler handler = new BodyContentHandler(-1);
        try (TikaInputStream stream = TikaInputStream.get(file.toPath())) {
            new MSAccessParser().parse(stream, handler, new Metadata(), context);
        }
        return handler.toString();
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
            String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
            int position = content.indexOf("0000000000000737791:");
            assertTrue(position > 0);
            try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                raf.seek(position);
                raf.write(' ');
            }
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
