package iped.viewers.util;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

public class WebViewFontFallbackTest {

    private static final String FALLBACK = "Times New Roman";

    private static final String FALLBACK_FACE = "src:local(\"Times New Roman\")}";

    @Test
    public void testFontFaceRules() {
        // the face of the family itself is the last one, so it is tried first
        assertEquals(
                "@font-face{font-family:\"Georgia\";" + FALLBACK_FACE
                        + "@font-face{font-family:\"Georgia\";src:local(\"Georgia\")}"
                        + "@font-face{font-family:\"Comic Sans MS\";" + FALLBACK_FACE
                        + "@font-face{font-family:\"Comic Sans MS\";src:local(\"Comic Sans MS\")}",
                WebViewFontFallback.getFontFaceRules(List.of("Georgia", "Comic Sans MS"), FALLBACK));
    }

    @Test
    public void testFontFaceRulesSkipFallbackAndLogicalFonts() {
        assertEquals("", WebViewFontFallback.getFontFaceRules(
                List.of("Times New Roman", "times new roman", "System", "SansSerif", "Serif", "Monospaced"), FALLBACK));
    }

    @Test
    public void testFontFaceRulesEscapeNames() {
        String name = "\"A \\\"B\\\" \\\\ C\"";
        assertEquals(
                "@font-face{font-family:" + name + ";" + FALLBACK_FACE + "@font-face{font-family:" + name
                        + ";src:local(" + name + ")}",
                WebViewFontFallback.getFontFaceRules(List.of("A \"B\" \\ C"), FALLBACK));
    }
}
