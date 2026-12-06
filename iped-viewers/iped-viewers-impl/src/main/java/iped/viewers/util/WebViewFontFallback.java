package iped.viewers.util;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javafx.scene.text.Font;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;

/**
 * Adds fonts for scripts JavaFX finds no font for on Windows to the fonts
 * WebView uses, so their text is not shown as boxes.
 * <p>
 * On Windows, the fallback fonts of a JavaFX font are the fonts linked to
 * Tahoma in the registry, which cover Chinese, Japanese, Korean and symbols
 * only (JDK-8217392). JavaFX asks DirectWrite for a font only when it lays out
 * text it treats as complex (Indic, Thai, right-to-left scripts...), and then
 * adds that font to the fallback fonts of the font used. So Georgian, Ethiopic,
 * Mongolian, Yi... are shown as boxes, unless the page had complex text before
 * them, in the same font, whose fallback font also covers them. Even then,
 * WebView keeps the boxes of the characters it looked up before.
 * <p>
 * This lays out a letter of each of these scripts, forced to the complex path
 * by a right-to-left override, with the fonts WebView uses for the default and
 * generic CSS families and with common fonts. The fonts DirectWrite chooses for
 * them become fallback fonts of these fonts for all text.
 */
public class WebViewFontFallback {

    private static final Logger LOGGER = LoggerFactory.getLogger(WebViewFontFallback.class);

    /**
     * A letter of each script that JavaFX does not lay out as complex text and that
     * the fonts linked to Tahoma do not cover. The most used scripts come first:
     * the fallback fonts are tried in the order they were added.
     */
    private static final int[] LETTERS = { //
            0x0561, // Armenian
            0x10D0, 0x10A0, 0x1C90, 0x2D00, // Georgian (all 4 alphabets)
            0x1200, 0x1380, 0x2D80, 0xAB01, // Ethiopic and its extensions
            0x0E81, // Lao
            0x1401, 0x18B0, // Canadian Aboriginal Syllabics
            0x1820, // Mongolian
            0xA000, 0xA490, // Yi
            0x1950, // Tai Le
            0x1980, // New Tai Lue
            0xA984, // Javanese
            0xA840, // Phags-pa
            0x2D30, // Tifinagh
            0xA500, // Vai
            0xA6A0, // Bamum
            0xA4D0, // Lisu
            0x1A00, // Buginese
            0xAA60, 0xA9E0, // Myanmar extensions
            0x104B0, // Osage
            0x10480, // Osmanya
            0x1900, // Limbu
            0x1C00, // Lepcha
            0x1B05, // Balinese
            0x1B83, // Sundanese
            0x1BC0, // Batak
            0x1A20, // Tai Tham
            0xAA00, // Cham
            0xAA80, // Tai Viet
            0xA90A, // Kayah Li
            0xA930, // Rejang
            0xA882, // Saurashtra
            0x1700, 0x1720, 0x1740, 0x1760, // Philippine scripts
            0x1681, // Ogham
            0x16A0, // Runic
            0x2C00, // Glagolitic
            0x2C80, // Coptic
            0x10300, // Old Italic
            0x10330, // Gothic
            0x10400, // Deseret
            0x10450, // Shavian
            0x10000, // Linear B
            0x13000, // Egyptian hieroglyphs
            0x1F600, // emoji newer than the ones in Segoe UI Symbol
    };

    /**
     * The logical fonts WebView uses for the default font and for the generic CSS
     * families, and fonts often used by pages and e-mails (IPED's own e-mail
     * previews use Arial alone). A font whose characters are missing is followed by
     * the next family of the CSS list, so other fonts are covered when one of these
     * follows them.
     */
    private static final List<String> FAMILIES = List.of("System", "SansSerif", "Serif", "Monospaced", "Arial",
            "Times New Roman", "Courier New", "Segoe UI", "Calibri", "Tahoma", "Verdana");

    private static boolean installed;

    /**
     * Must be called in the JavaFX thread, before WebView renders any text. Only
     * the first call does something, which takes about a second (each font of
     * FAMILIES adds to it).
     */
    public static void install() {
        if (installed) {
            return;
        }
        installed = true;
        if (!System.getProperty("os.name").startsWith("Windows")) {
            return;
        }
        String text = "\u202E" + new String(LETTERS, 0, LETTERS.length);
        try {
            for (String family : FAMILIES) {
                for (FontWeight weight : List.of(FontWeight.NORMAL, FontWeight.BOLD)) {
                    for (FontPosture posture : List.of(FontPosture.REGULAR, FontPosture.ITALIC)) {
                        Text node = new Text(text);
                        node.setFont(Font.font(family, weight, posture, 12));
                        // laying out the text adds the fonts
                        node.getLayoutBounds();
                    }
                }
            }
        } catch (RuntimeException e) {
            // the WebView must be created anyway
            LOGGER.warn("Error adding fallback fonts for WebView", e);
        }
    }
}
