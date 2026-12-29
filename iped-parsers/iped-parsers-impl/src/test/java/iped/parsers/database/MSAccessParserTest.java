package iped.parsers.database;

import java.io.IOException;
import java.io.File;
import java.time.LocalDateTime;
import java.util.TimeZone;
import org.apache.tika.metadata.OfficeOpenXMLExtended;
import com.healthmarketscience.jackcess.ColumnBuilder;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableBuilder;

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
