package iped.parsers.fork;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

import org.apache.tika.parser.ParseContext;
import org.junit.Test;

import iped.parsers.misc.PDFTextOptions;
import iped.parsers.standard.RawStringOptions;
import iped.parsers.standard.RawStringParser;
import iped.parsers.util.ParsingOptions;

public class ForkParsingOptionsTest {

    private static final RawStringOptions RAW = new RawStringOptions(7, RawStringParser.ALL);
    private static final PDFTextOptions PDF = new PDFTextOptions(true, true, 55);

    private static ParseContext configured() {
        ParseContext context = new ParseContext();
        context.set(RawStringOptions.class, RAW);
        context.set(PDFTextOptions.class, PDF);
        return context;
    }

    /**
     * The context is sent to the external parsing process as ForkClient does: the
     * options copied to a ParseContextProxy, serialized and read in the other side.
     */
    @Test
    public void testOptionsReachTheExternalParsingProcess() throws Exception {
        ParseContextProxy proxy = new ParseContextProxy();
        ParsingOptions.copy(configured(), proxy);

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(buffer)) {
            ForkObjectInputStream.sendObject(proxy, output);
        }
        Object received;
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(buffer.toByteArray()))) {
            received = ForkObjectInputStream.readObject(input, getClass().getClassLoader());
        }

        ParseContext context = (ParseContext) received;
        assertEquals(RAW, RawStringOptions.get(context));
        assertEquals(7, RawStringOptions.get(context).getMinStringSize());
        assertEquals(true, RawStringOptions.get(context).isAllEncodings());
        assertEquals(PDF, PDFTextOptions.get(context));
        assertEquals(55, PDFTextOptions.get(context).getMaxCharsToOcr());
        assertEquals(true, PDFTextOptions.get(context).isSortChars());
        assertEquals(true, PDFTextOptions.get(context).isProcessInlineImages());
    }
}
