package iped.parsers.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.apache.tika.parser.ParseContext;
import org.junit.Test;

import iped.parsers.misc.PDFTextOptions;
import iped.parsers.standard.RawStringOptions;
import iped.parsers.standard.RawStringParser;

public class ParsingOptionsTest {

    private static final RawStringOptions RAW = new RawStringOptions(7, RawStringParser.ALL);
    private static final PDFTextOptions PDF = new PDFTextOptions(true, true, 55);

    private static ParseContext configured() {
        ParseContext context = new ParseContext();
        context.set(RawStringOptions.class, RAW);
        context.set(PDFTextOptions.class, PDF);
        return context;
    }

    @Test
    public void testCopyKeepsTheOptionsInDerivedContexts() {
        ParseContext derived = ParsingOptions.newContext(configured());
        assertSame(RAW, RawStringOptions.get(derived));
        assertSame(PDF, PDFTextOptions.get(derived));

        // options absent in the source do not replace the ones of the destination
        ParsingOptions.copy(new ParseContext(), derived);
        ParsingOptions.copy(null, derived);
        assertSame(RAW, RawStringOptions.get(derived));
        assertSame(PDF, PDFTextOptions.get(derived));
    }

    @Test
    public void testDefaultsWithoutOptions() {
        ParseContext derived = ParsingOptions.newContext(null);
        assertNull(derived.get(RawStringOptions.class));
        assertNull(derived.get(PDFTextOptions.class));
        assertSame(RawStringOptions.DEFAULT, RawStringOptions.get(derived));
        assertSame(PDFTextOptions.DEFAULT, PDFTextOptions.get(derived));
        assertSame(PDFTextOptions.DEFAULT, PDFTextOptions.get(null));

        // the values the parsers used when the system properties were not set
        assertEquals(new RawStringOptions(4, false), RawStringOptions.DEFAULT);
        assertEquals(new PDFTextOptions(false, false, 100), PDFTextOptions.DEFAULT);
    }

    /** A parser that extracts strings apart gives its context, so the options are kept. */
    @Test
    public void testOptionsOfParentContextInUtilParsing() {
        byte[] data = { 1, 2, 'a', 'b', 0, 1, 2, 'c', 'd', 'e', 'f', 0, 1, 2 };

        String text = Util.decodeMixedCharset(data, null);
        assertFalse(text, text.contains("ab"));
        assertTrue(text, text.contains("cdef"));
        assertEquals(text, Util.decodeMixedCharset(data, new ParseContext()));

        ParseContext parent = new ParseContext();
        parent.set(RawStringOptions.class, new RawStringOptions(2, false));
        text = Util.decodeMixedCharset(data, parent);
        assertTrue(text, text.contains("ab"));
        assertTrue(text, text.contains("cdef"));
    }
}
