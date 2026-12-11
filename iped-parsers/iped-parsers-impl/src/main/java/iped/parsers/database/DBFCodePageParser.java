package iped.parsers.database;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.nio.charset.Charset;

import org.apache.poi.util.CodePageUtil;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.dbf.DBFParser;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.util.Util;

/**
 * The DBF parser of Tika, reading the text in the code page written in the
 * header of the file. Tika ignores it and guesses the charset from the first
 * rows, which is still done when the header has no code page.
 */
@TikaComponent(name = "iped-dbf-parser", spi = false)
public class DBFCodePageParser extends DBFParser {

    private static final long serialVersionUID = 1L;

    private static final int HEADER_SIZE = 32;
    private static final int LANGUAGE_DRIVER_OFFSET = 29;

    // DOS code pages, which have no constant in CodePageUtil
    private static final int CP_DOS_USA = 437;
    private static final int CP_DOS_GREEK = 737;
    private static final int CP_DOS_LATIN_1 = 850;
    private static final int CP_DOS_LATIN_2 = 852;
    private static final int CP_DOS_TURKISH = 857;
    private static final int CP_DOS_NORDIC = 865;
    private static final int CP_DOS_CYRILLIC = 866;

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        byte[] header = new byte[HEADER_SIZE];
        Charset charset = stream.peek(header) == HEADER_SIZE ? getCharset(header[LANGUAGE_DRIVER_OFFSET] & 0xFF) : null;
        if (charset == null) {
            super.parse(stream, handler, metadata, context);
            return;
        }
        // Tika asks the charset to the detector of the context
        EncodingDetector contextDetector = context.get(EncodingDetector.class);
        context.set(EncodingDetector.class, Util.fixedEncodingDetector(charset));
        try {
            super.parse(stream, handler, metadata, context);
        } finally {
            context.set(EncodingDetector.class, contextDetector);
        }
    }

    private static Charset getCharset(int languageDriver) {
        int codePage = getCodePage(languageDriver);
        try {
            return codePage == 0 ? null : Charset.forName(CodePageUtil.codepageToEncoding(codePage));
        } catch (UnsupportedEncodingException | IllegalArgumentException _) {
            return null;
        }
    }

    /**
     * Returns the code page of a language driver id of dBase and FoxPro, or 0 if it
     * is not set or not known. There is an id for each language of a code page.
     */
    private static int getCodePage(int languageDriver) {
        return switch (languageDriver) {
            case 0x01, 0x09, 0x0B, 0x0D, 0x0F, 0x11, 0x15, 0x18, 0x19, 0x1B -> CP_DOS_USA;
            case 0x02, 0x0A, 0x0E, 0x10, 0x12, 0x14, 0x16, 0x1A, 0x1D, 0x25, 0x37 -> CP_DOS_LATIN_1;
            case 0x1F, 0x22, 0x23, 0x40, 0x64, 0x87 -> CP_DOS_LATIN_2;
            case 0x08, 0x17, 0x66 -> CP_DOS_NORDIC;
            case 0x26, 0x65 -> CP_DOS_CYRILLIC;
            case 0x6A, 0x86 -> CP_DOS_GREEK;
            case 0x6B, 0x88 -> CP_DOS_TURKISH;
            case 0x03, 0x57, 0x58, 0x59 -> CodePageUtil.CP_WINDOWS_1252;
            case 0xC8 -> CodePageUtil.CP_WINDOWS_1250;
            case 0xC9 -> CodePageUtil.CP_WINDOWS_1251;
            case 0xCB -> CodePageUtil.CP_WINDOWS_1253;
            case 0xCA -> CodePageUtil.CP_WINDOWS_1254;
            case 0x7D -> CodePageUtil.CP_WINDOWS_1255;
            case 0x7E -> CodePageUtil.CP_WINDOWS_1256;
            case 0xCC -> CodePageUtil.CP_WINDOWS_1257;
            case 0x13, 0x7B -> CodePageUtil.CP_SJIS;
            case 0x4D, 0x7A -> CodePageUtil.CP_GBK;
            case 0x4E, 0x79 -> CodePageUtil.CP_MS949;
            default -> 0;
        };
    }

}
