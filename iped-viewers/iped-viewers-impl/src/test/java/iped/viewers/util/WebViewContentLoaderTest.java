package iped.viewers.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.viewers.util.WebViewContentLoader.ChunkReader;

public class WebViewContentLoaderTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File write(byte[] bytes) throws IOException {
        File file = folder.newFile();
        Files.write(file.toPath(), bytes);
        return file;
    }

    private List<String> readChunks(File html, int chunkSize) throws IOException {
        List<String> chunks = new ArrayList<>();
        try (ChunkReader reader = new ChunkReader(html, chunkSize)) {
            String chunk;
            while ((chunk = reader.next()) != null) {
                chunks.add(chunk);
            }
            // the end is reported again if asked
            assertEquals(null, reader.next());
        }
        return chunks;
    }

    @Test
    public void testContentIsSplitInChunks() throws IOException {
        String html = "<html><body>" + "0123456789".repeat(100) + "</body></html>";
        List<String> chunks = readChunks(write(html.getBytes(StandardCharsets.US_ASCII)), 64);

        assertTrue(chunks.size() > 1);
        for (String chunk : chunks) {
            assertFalse(chunk.isEmpty());
            assertTrue(chunk.length() <= 64);
        }
        assertEquals(html, String.join("", chunks));
    }

    @Test
    public void testSurrogatePairsAreNotSplit() throws IOException {
        // pairs fall in all positions of the chunk boundaries
        String html = "<meta charset=\"utf-8\">" + "a😀".repeat(50) + "😀".repeat(50);
        for (int chunkSize = 2; chunkSize <= 9; chunkSize++) {
            List<String> chunks = readChunks(write(html.getBytes(StandardCharsets.UTF_8)), chunkSize);
            for (String chunk : chunks) {
                assertFalse(Character.isHighSurrogate(chunk.charAt(chunk.length() - 1)));
                assertFalse(Character.isLowSurrogate(chunk.charAt(0)));
            }
            assertEquals(html, String.join("", chunks));
        }
    }

    @Test
    public void testByteOrderMarkIsRemoved() throws IOException {
        String html = "<html><body>ção</body></html>";
        List<String> chunks = readChunks(write(("﻿" + html).getBytes(StandardCharsets.UTF_8)), 8);
        assertEquals(html, String.join("", chunks));

        chunks = readChunks(write(("﻿" + html).getBytes(StandardCharsets.UTF_16LE)), 8);
        assertEquals(html, String.join("", chunks));
    }

    @Test
    public void testCharsetDetection() throws IOException {
        Charset windows1252 = Charset.forName("windows-1252");
        String body = "<body>ção €</body>";

        // declared in the document
        String html = "<html><head><meta charset=\"utf-8\"></head>" + body + "</html>";
        assertEquals(html, String.join("", readChunks(write(html.getBytes(StandardCharsets.UTF_8)), 16)));

        html = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=ISO-8859-15\"></head>" + body + "</html>";
        assertEquals(html, String.join("", readChunks(write(html.getBytes(Charset.forName("ISO-8859-15"))), 16)));

        // not declared: default of WebKit
        html = "<html>" + body + "</html>";
        assertEquals(html, String.join("", readChunks(write(html.getBytes(windows1252)), 16)));
    }

    private List<String> readChunks(ChunkReader reader) throws IOException {
        List<String> chunks = new ArrayList<>();
        try (reader) {
            String chunk;
            while ((chunk = reader.next()) != null) {
                chunks.add(chunk);
            }
        }
        return chunks;
    }

    @Test
    public void testContentInMemory() throws IOException {
        String html = "<html><head><meta charset=\"utf-8\"></head><body>" + "\u00E7\u00E3o \uD83D\uDE00 ".repeat(40) + "</body></html>";

        // bytes are decoded as a file is
        byte[] bytes = ("\uFEFF" + html).getBytes(StandardCharsets.UTF_8);
        List<String> chunks = readChunks(new ChunkReader(bytes, 7));
        assertTrue(chunks.size() > 1);
        assertEquals(html, String.join("", chunks));

        String noCharset = "<html><body>\u00E7\u00E3o \u20AC</body></html>";
        chunks = readChunks(new ChunkReader(noCharset.getBytes(Charset.forName("windows-1252")), 7));
        assertEquals(noCharset, String.join("", chunks));

        // a string is written as it is, whatever charset it declares
        String declared = "<html><head><meta charset=\"ISO-8859-1\"></head><body>\u00E7\u00E3o \uD83D\uDE00</body></html>";
        chunks = readChunks(new ChunkReader(declared, 7));
        for (String chunk : chunks) {
            assertFalse(Character.isHighSurrogate(chunk.charAt(chunk.length() - 1)));
        }
        assertEquals(declared, String.join("", chunks));
    }

    @Test
    public void testEmptyFile() throws IOException {
        assertTrue(readChunks(write(new byte[0]), 16).isEmpty());
    }

}
