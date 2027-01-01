package iped.engine.task;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.poi.hpsf.PropertySetFactory;
import org.apache.poi.hpsf.SummaryInformation;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.microsoft.ooxml.OOXMLParser;
import org.apache.tika.parser.microsoft.ooxml.OPCPackageWrapper;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.parsers.util.EmbeddedDocuments;

public class EmbeddedOfficeContainerTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void reopensSummaryMetadataAfterExtractionContainerCloses() throws Exception {
        Path file = temporary.newFile("synthetic.doc").toPath();
        try (POIFSFileSystem created = new POIFSFileSystem()) {
            SummaryInformation summary = PropertySetFactory.newSummaryInformation();
            summary.setAuthor("Synthetic author");
            summary.setTitle("Synthetic title");
            summary.write(created.getRoot(), SummaryInformation.DEFAULT_STREAM_NAME);
            try (java.io.OutputStream out = Files.newOutputStream(file)) {
                created.writeFilesystem(out);
            }
        }
        Object transferred;
        try (TikaInputStream extraction = TikaInputStream.get(file)) {
            POIFSFileSystem owned = new POIFSFileSystem(file.toFile(), true);
            extraction.setOpenContainer(owned);
            transferred = ParsingTask.getEmbeddedOpenContainer(extraction);
            // Model the parser closing its file-backed container before queued parsing.
            owned.close();
        }
        try (TikaInputStream child = TikaInputStream.get(file)) {
            child.setOpenContainer(transferred);
            Object cached = child.getOpenContainer();
            try (POIFSFileSystem reopened = cached instanceof POIFSFileSystem
                    ? (POIFSFileSystem) cached : new POIFSFileSystem(child)) {
                SummaryInformation summary = (SummaryInformation) PropertySetFactory.create(
                        reopened.getRoot(), SummaryInformation.DEFAULT_STREAM_NAME);
                assertEquals("Synthetic author", summary.getAuthor());
                assertEquals("Synthetic title", summary.getTitle());
            }
        }
    }

    @Test
    public void reopensOoxmlAfterExtractionStreamCloses() throws Exception {
        Path file = temporary.newFile("synthetic.docx").toPath();
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            addEntry(zip, "[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                    + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                    + "</Types>");
            addEntry(zip, "_rels/.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                    + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>"
                    + "</Relationships>");
            addEntry(zip, "word/document.xml", "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">"
                    + "<w:body><w:p><w:r><w:t>Synthetic paragraph</w:t></w:r></w:p></w:body></w:document>");
        }
        Object transferred;
        try (TikaInputStream extraction = TikaInputStream.get(file)) {
            // the zip detector of Tika leaves the package it opened in the stream
            extraction.setOpenContainer(new OPCPackageWrapper(OPCPackage.open(file.toFile(), PackageAccess.READ)));
            transferred = ParsingTask.getEmbeddedOpenContainer(extraction);
        }
        // the queued child is parsed after the extraction stream was closed
        BodyContentHandler handler = new BodyContentHandler();
        try (TikaInputStream child = TikaInputStream.get(file)) {
            child.setOpenContainer(transferred);
            new OOXMLParser().parse(child, handler, new Metadata(), new ParseContext());
        }
        assertTrue(handler.toString(), handler.toString().contains("Synthetic paragraph"));
    }

    private static void addEntry(ZipOutputStream zip, String name, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" + xml).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    @Test
    public void doesNotTransferCloseableContainers() throws Exception {
        Closeable closeable = () -> {
        };
        try (TikaInputStream stream = TikaInputStream.get(new ByteArrayInputStream(new byte[0]))) {
            stream.setOpenContainer(closeable);
            assertNull(ParsingTask.getEmbeddedOpenContainer(stream));
        }
    }

    /**
     * An Outlook message attached to another one is a directory of its OLE2
     * container, which is closed before the queued child is parsed.
     */
    @Test
    public void extractsAttachedMessageAsAFileOfItsOwn() throws Exception {
        byte[] subject = "Synthetic subject".getBytes(StandardCharsets.UTF_16LE);
        // the header ends with the numbers of recipients and attachments
        byte[] header = new byte[24];
        header[16] = 1;
        byte[] properties = "one property 16B".getBytes(StandardCharsets.US_ASCII);
        byte[] extracted;
        Object transferred;
        try (POIFSFileSystem parent = new POIFSFileSystem()) {
            DirectoryEntry attachment = parent.createDirectory("__attach_version1.0_#00000000");
            DirectoryEntry message = attachment.createDirectory("__substg1.0_3701000D");
            message.createDocument("__substg1.0_0037001F", new ByteArrayInputStream(subject));
            message.createDocument("__properties_version1.0",
                    new ByteArrayInputStream(ArrayUtils.addAll(header, properties)));
            try (TikaInputStream stream = TikaInputStream.getFromContainer(message, 0, new Metadata())) {
                transferred = ParsingTask.getEmbeddedOpenContainer(stream);
                extracted = EmbeddedDocuments.getPOIFSInputStream(stream).readAllBytes();
            }
        }
        assertNull(transferred);
        try (POIFSFileSystem file = new POIFSFileSystem(new ByteArrayInputStream(extracted))) {
            assertArrayEquals(subject, file.createDocumentInputStream("__substg1.0_0037001F").readAllBytes());
            // the header of a message file has 32 bytes
            assertArrayEquals(ArrayUtils.addAll(Arrays.copyOf(header, 32), properties),
                    file.createDocumentInputStream("__properties_version1.0").readAllBytes());
        }
    }

    private static byte[] extractPropertiesOfAttachedMessage(byte[] properties) throws Exception {
        try (POIFSFileSystem parent = new POIFSFileSystem()) {
            DirectoryEntry message = parent.createDirectory("__substg1.0_3701000D");
            message.createDocument("__properties_version1.0", new ByteArrayInputStream(properties));
            try (TikaInputStream stream = TikaInputStream.getFromContainer(message, 0, new Metadata());
                    POIFSFileSystem file = new POIFSFileSystem(EmbeddedDocuments.getPOIFSInputStream(stream))) {
                return file.createDocumentInputStream("__properties_version1.0").readAllBytes();
            }
        }
    }

    @Test
    public void completesOnlyTheShortHeaderOfAttachedMessages() throws Exception {
        byte[] property = "one property 16B".getBytes(StandardCharsets.US_ASCII);
        byte[] full = ArrayUtils.addAll(new byte[32], property);
        // some programs already write the 32 bytes of a message file
        assertArrayEquals(full, extractPropertiesOfAttachedMessage(full));
        // other bytes at the end or a multiple of 16 don't make a full header
        for (byte[] rest : new byte[][] { {}, { 1, 2, 3 }, new byte[8] }) {
            byte[] properties = ArrayUtils.addAll(property, rest);
            assertArrayEquals(ArrayUtils.addAll(new byte[32], properties),
                    extractPropertiesOfAttachedMessage(ArrayUtils.addAll(new byte[24], properties)));
        }
        // nor do zeros where the first property was
        byte[] wiped = ArrayUtils.addAll(new byte[16], property);
        assertArrayEquals(ArrayUtils.addAll(new byte[32], wiped),
                extractPropertiesOfAttachedMessage(ArrayUtils.addAll(new byte[24], wiped)));
    }

    @Test
    public void preservesOtherParserContainers() throws Exception {
        Object custom = new Object();
        try (TikaInputStream stream = TikaInputStream.get(new ByteArrayInputStream(new byte[0]))) {
            stream.setOpenContainer(custom);
            assertSame(custom, ParsingTask.getEmbeddedOpenContainer(stream));
        }
    }

    @Test
    public void handlesMissingContainer() throws Exception {
        try (TikaInputStream stream = TikaInputStream.get(new ByteArrayInputStream(new byte[0]))) {
            assertNull(ParsingTask.getEmbeddedOpenContainer(stream));
        }
    }
}
