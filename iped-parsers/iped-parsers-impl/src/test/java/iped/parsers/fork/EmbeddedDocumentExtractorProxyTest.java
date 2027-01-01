package iped.parsers.fork;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.helpers.DefaultHandler;

import iped.parsers.util.EmbeddedDocuments;

public class EmbeddedDocumentExtractorProxyTest {

    /**
     * Sends the stream like the external process and returns the bytes that arrive
     * in the main process.
     */
    private static byte[] send(TikaInputStream stream) throws Exception {
        List<byte[]> received = new ArrayList<>();
        EmbeddedDocumentExtractor extractor = new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) {
                return true;
            }

            @Override
            public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata,
                    ParseContext context, boolean outputHtml) throws IOException {
                received.add(stream.readAllBytes());
            }
        };
        EmbeddedDocumentExtractorResource resource = new EmbeddedDocumentExtractorResource(extractor,
                new DefaultHandler(), new ParseContext());
        PipedInputStream toMain = new PipedInputStream(1 << 16);
        PipedInputStream toFork = new PipedInputStream(1 << 16);
        try (DataOutputStream fromFork = new DataOutputStream(new PipedOutputStream(toMain));
                DataOutputStream fromMain = new DataOutputStream(new PipedOutputStream(toFork))) {
            Thread mainProcess = new Thread(() -> {
                try {
                    DataInputStream input = new DataInputStream(toMain);
                    assertEquals(ForkServer.RESOURCE, input.readByte());
                    assertEquals(0, input.readByte());
                    resource.process(input, fromMain);
                } catch (IOException e) {
                    e.printStackTrace();
                }
            });
            mainProcess.start();
            EmbeddedDocumentExtractorProxy proxy = new EmbeddedDocumentExtractorProxy(0);
            proxy.init(new DataInputStream(toFork), fromFork);
            proxy.parseEmbedded(stream, new DefaultHandler(), new Metadata(), new ParseContext(), true);
            mainProcess.join();
        }
        assertEquals(1, received.size());
        return received.get(0);
    }

    @Test(timeout = 60000)
    public void sendsTheBytesOfAStream() throws Exception {
        byte[] content = "content of an attachment".getBytes(StandardCharsets.UTF_8);
        try (TikaInputStream stream = TikaInputStream.get(content)) {
            assertArrayEquals(content, send(stream));
        }
    }

    /**
     * An Outlook message attached to another one is a directory of its OLE2
     * container, which can't be sent.
     */
    @Test(timeout = 60000)
    public void sendsTheBytesOfAnAttachedMessage() throws Exception {
        byte[] subject = "Synthetic subject".getBytes(StandardCharsets.UTF_16LE);
        byte[] received;
        try (POIFSFileSystem parent = new POIFSFileSystem()) {
            DirectoryEntry attachment = parent.createDirectory("__attach_version1.0_#00000000");
            DirectoryEntry message = attachment.createDirectory("__substg1.0_3701000D");
            message.createDocument("__substg1.0_0037001F", new ByteArrayInputStream(subject));
            try (TikaInputStream stream = TikaInputStream.getFromContainer(message, 0, new Metadata())) {
                received = send(stream);
            }
        }
        try (POIFSFileSystem file = new POIFSFileSystem(new ByteArrayInputStream(received))) {
            assertArrayEquals(subject, file.createDocumentInputStream("__substg1.0_0037001F").readAllBytes());
        }
    }

    /** An entry of an OLE2 document whose methods all return the same value */
    private static <T extends Entry> T entry(Class<T> type, Supplier<?> value) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> value.get()));
    }

    /**
     * The attachments after a message that needs too much memory must still
     * arrive.
     */
    @Test(timeout = 60000)
    public void sendsAnEmptyItemIfTheMemoryIsNotEnough() throws Exception {
        DirectoryEntry message = entry(DirectoryEntry.class, () -> {
            throw new OutOfMemoryError("simulated");
        });
        try (TikaInputStream stream = TikaInputStream.getFromContainer(message, 0, new Metadata())) {
            assertEquals(0, send(stream).length);
        }
    }

    private static void assertTooLarge(List<Entry> entries) throws Exception {
        DirectoryEntry message = entry(DirectoryEntry.class, entries::iterator);
        try (TikaInputStream stream = TikaInputStream.getFromContainer(message, 0, new Metadata())) {
            IOException e = assertThrows(IOException.class, () -> EmbeddedDocuments.getPOIFSInputStream(stream));
            assertTrue(e.getMessage(), e.getMessage().contains("too large"));
        }
    }

    @Test
    public void aDamagedSizeDoesNotSwitchOffTheLimit() throws Exception {
        DocumentEntry damaged = entry(DocumentEntry.class, () -> Integer.MIN_VALUE);
        DocumentEntry large = entry(DocumentEntry.class, () -> 1 << 28);
        assertTooLarge(Arrays.asList(damaged, large));
    }

    @Test
    public void emptyStreamsCountForTheLimit() throws Exception {
        // each one takes 128 bytes of the file
        assertTooLarge(Collections.nCopies((1 << 20) + 1, entry(DocumentEntry.class, () -> 0)));
    }

}
