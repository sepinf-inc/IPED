package iped.parsers.database;

import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.Arrays;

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
 * <p>
 * A record that starts with a zero, and not with a space, is also read, and so
 * is a file filled with zeros after its last record: Tika stops with an error
 * when it finds a zero in the place of a record mark.
 */
@TikaComponent(name = "iped-dbf-parser", spi = false)
public class DBFCodePageParser extends DBFParser {

    private static final long serialVersionUID = 1L;

    private static final int HEADER_SIZE = 32;
    private static final int NUM_RECORDS_OFFSET = 4;
    private static final int HEADER_LENGTH_OFFSET = 8;
    private static final int RECORD_LENGTH_OFFSET = 10;
    private static final int LANGUAGE_DRIVER_OFFSET = 29;
    private static final byte END_OF_FILE = 0x1A;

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
        if (stream.peek(header) < HEADER_SIZE) {
            super.parse(stream, handler, metadata, context);
            return;
        }
        // Tika asks the charset to the detector of the context
        Charset charset = getCharset(header[LANGUAGE_DRIVER_OFFSET] & 0xFF);
        EncodingDetector contextDetector = context.get(EncodingDetector.class);
        if (charset != null) {
            context.set(EncodingDetector.class, Util.fixedEncodingDetector(charset));
        }
        try (TikaInputStream file = TikaInputStream.get(fixRecordMarks(stream, header))) {
            super.parse(file, handler, metadata, context);
        } finally {
            context.set(EncodingDetector.class, contextDetector);
        }
    }

    /**
     * Reads the file giving a space as the first byte of the records that start
     * with a zero, and ending it after the last record if only zeros follow it.
     * Other bytes are not changed, so a file with something else after its last
     * record is read as before.
     * <p>
     * TODO remove it, and the tests of these files, when the Tika in use has the
     * fix of TIKA-5118, which reads both kinds of file.
     */
    static InputStream fixRecordMarks(InputStream file, byte[] header) {
        ByteBuffer fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        long numRecords = Integer.toUnsignedLong(fields.getInt(NUM_RECORDS_OFFSET));
        int headerLength = Short.toUnsignedInt(fields.getShort(HEADER_LENGTH_OFFSET));
        int recordLength = Short.toUnsignedInt(fields.getShort(RECORD_LENGTH_OFFSET));
        long end = headerLength + numRecords * recordLength;
        return new InputStream() {
            private long pos;
            // what was read ahead after the last record: zeros, then the bytes of a buffer
            private long zeros;
            private byte[] tail;
            private int tailPos, tailLength;

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                if (length == 0) {
                    return 0;
                }
                if (pos >= end) {
                    return readAfterLastRecord(buffer, offset, length);
                }
                int read = file.read(buffer, offset, (int) Math.min(length, end - pos));
                if (read > 0) {
                    // the starts of record in the bytes read
                    long start = pos <= headerLength ? headerLength : pos + Math.floorMod(headerLength - pos, recordLength);
                    for (; start < pos + read; start += recordLength) {
                        int index = offset + (int) (start - pos);
                        if (buffer[index] == 0) {
                            buffer[index] = ' ';
                        }
                    }
                    pos += read;
                }
                return read;
            }

            private int readAfterLastRecord(byte[] buffer, int offset, int length) throws IOException {
                if (tail == null) {
                    tail = new byte[8192];
                    int read;
                    while (tailLength == 0 && (read = file.read(tail)) >= 0) {
                        int nonZero = 0;
                        while (nonZero < read && tail[nonZero] == 0) {
                            nonZero++;
                        }
                        zeros += nonZero;
                        if (nonZero < read) {
                            tailPos = nonZero;
                            tailLength = read;
                        }
                    }
                    if (tailLength == 0 && zeros > 0) {
                        // only zeros up to the end of the file: it ends here
                        zeros = 0;
                        tail[0] = END_OF_FILE;
                        tailLength = 1;
                    }
                }
                if (zeros > 0) {
                    int count = (int) Math.min(length, zeros);
                    Arrays.fill(buffer, offset, offset + count, (byte) 0);
                    zeros -= count;
                    return count;
                }
                if (tailPos < tailLength) {
                    int count = Math.min(length, tailLength - tailPos);
                    System.arraycopy(tail, tailPos, buffer, offset, count);
                    tailPos += count;
                    return count;
                }
                return file.read(buffer, offset, length);
            }

            @Override
            public int read() throws IOException {
                byte[] buffer = new byte[1];
                return read(buffer, 0, 1) < 0 ? -1 : buffer[0] & 0xFF;
            }
        };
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
