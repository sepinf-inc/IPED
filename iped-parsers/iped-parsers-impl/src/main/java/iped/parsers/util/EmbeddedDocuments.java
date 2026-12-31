package iped.parsers.util;

import java.io.IOException;
import java.io.InputStream;

import org.apache.commons.io.output.ByteArrayOutputStream;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.DocumentInputStream;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.utils.EmptyInputStream;

/**
 * Helper to send embedded documents to the {@link EmbeddedDocumentExtractor}
 * of the context.
 */
public class EmbeddedDocuments {

    // POI needs up to 7 times the size of a document to write it, and the
    // external parsing processes have little memory
    private static final long MAX_OLE2_SIZE = Math.min(1 << 27, Runtime.getRuntime().maxMemory() / 10);

    private EmbeddedDocuments() {
    }

    /**
     * Sends an embedded document to the extractor, which only takes a
     * {@link TikaInputStream} since Tika 4. Like Tika did up to version 3, the
     * given stream is not closed and the temporary files created while the document
     * is processed are deleted before returning.
     */
    public static void parseEmbedded(EmbeddedDocumentExtractor extractor, InputStream stream, ContentHandler handler,
            Metadata metadata, ParseContext context, boolean outputHtml) throws SAXException, IOException {
        if (stream instanceof TikaInputStream) {
            extractor.parseEmbedded((TikaInputStream) stream, handler, metadata, context, outputHtml);
            return;
        }
        if (stream instanceof EmptyInputStream) {
            // a stream of known zero length tells the extractor that there is no content
            extractor.parseEmbedded(TikaInputStream.get(new byte[0]), handler, metadata, context, outputHtml);
            return;
        }
        try (TemporaryResources tmp = new TemporaryResources()) {
            extractor.parseEmbedded(TikaInputStream.get(stream, tmp, null), handler, metadata, context, outputHtml);
        }
    }

    /**
     * Returns a document that is embedded in an OLE2 document as a file of its own,
     * or null for any other stream. Tika gives such a document only as a directory
     * of the open container: the stream itself has no bytes.
     */
    public static InputStream getPOIFSInputStream(TikaInputStream stream) throws IOException {
        if (!(stream.getOpenContainer() instanceof DirectoryEntry)) {
            return null;
        }
        DirectoryEntry document = (DirectoryEntry) stream.getOpenContainer();
        long size = getSize(document);
        if (size > MAX_OLE2_SIZE) {
            throw new IOException("Embedded OLE2 document is too large to be extracted: " + size + " bytes");
        }
        try (POIFSFileSystem fs = new POIFSFileSystem(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            copy(document, fs.getRoot());
            fs.writeFilesystem(baos);
            return baos.toInputStream();
        }
    }

    private static long getSize(DirectoryEntry dir) {
        long size = 0;
        for (Entry entry : dir) {
            if (entry instanceof DirectoryEntry) {
                size += getSize((DirectoryEntry) entry);
            } else {
                size += ((DocumentEntry) entry).getSize();
            }
        }
        return size;
    }

    private static void copy(DirectoryEntry sourceDir, DirectoryEntry destDir) throws IOException {
        for (Entry entry : sourceDir) {
            if (entry instanceof DirectoryEntry) {
                // Need to recurse
                DirectoryEntry newDir = destDir.createDirectory(entry.getName());
                copy((DirectoryEntry) entry, newDir);
            } else {
                // Copy entry
                try (InputStream contents = new DocumentInputStream((DocumentEntry) entry)) {
                    destDir.createDocument(entry.getName(), contents);
                }
            }
        }
    }

}
