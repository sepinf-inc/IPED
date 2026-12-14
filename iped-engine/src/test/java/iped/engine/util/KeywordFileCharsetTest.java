package iped.engine.util;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import org.junit.Test;

import iped.utils.CharsetUtil;

public class KeywordFileCharsetTest {

    private static final String TEXT = "москве\n这是什么\nação\n🎉";

    @Test
    public void testUtf8WithAndWithoutBom() {
        byte[] utf8 = TEXT.getBytes(StandardCharsets.UTF_8);
        assertEquals(TEXT, Util.decodeTextDetectingCharset(utf8));
        byte[] bom = new byte[utf8.length + 3];
        bom[0] = (byte) 0xEF;
        bom[1] = (byte) 0xBB;
        bom[2] = (byte) 0xBF;
        System.arraycopy(utf8, 0, bom, 3, utf8.length);
        assertEquals(TEXT, Util.decodeTextDetectingCharset(bom));
    }

    @Test
    public void testUtf16WithBom() {
        byte[] le = ("﻿" + TEXT).getBytes(StandardCharsets.UTF_16LE);
        assertEquals(TEXT, Util.decodeTextDetectingCharset(le));
        byte[] be = ("﻿" + TEXT).getBytes(StandardCharsets.UTF_16BE);
        assertEquals(TEXT, Util.decodeTextDetectingCharset(be));
    }

    @Test
    public void testLegacyListsInWindows1252StillWork() {
        // not valid UTF-8: decoded with the OS charset, or windows-1252 if the OS charset is UTF-8
        byte[] legacy = "ação\ncafé".getBytes(Charset.forName("windows-1252"));
        Charset expected = StandardCharsets.UTF_8.equals(CharsetUtil.NATIVE) ? Charset.forName("windows-1252")
                : CharsetUtil.NATIVE;
        assertEquals(new String(legacy, expected), Util.decodeTextDetectingCharset(legacy));
    }

    @Test
    public void testLegacyListsInTheOsCharset() {
        // e.g. a list saved by Notepad on a Russian Windows: the OS charset, not the default one (UTF-8 since Java 18)
        Charset cp1251 = Charset.forName("windows-1251");
        assertEquals("москве", Util.decodeTextDetectingCharset("москве".getBytes(cp1251), cp1251));
        // OS charset UTF-8 (e.g. Linux) and the bytes are not UTF-8
        assertEquals("ação", Util.decodeTextDetectingCharset("ação".getBytes(Charset.forName("windows-1252")),
                StandardCharsets.UTF_8));
    }

    @Test
    public void testLoadKeywords() throws Exception {
        File file = File.createTempFile("keywords", ".txt");
        try {
            Files.write(file.toPath(), ("  москве \r\n\r\n这是什么\r\n").getBytes(StandardCharsets.UTF_8));
            assertEquals(Arrays.asList("москве", "这是什么"), Util.loadKeywordsDetectingCharset(file));
        } finally {
            file.delete();
        }
    }
}
