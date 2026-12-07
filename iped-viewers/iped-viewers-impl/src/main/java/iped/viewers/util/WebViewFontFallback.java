package iped.viewers.util;

import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.utils.CssFontFamilies;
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
 * them become fallback fonts of these fonts for all text. Other fonts get them
 * from {@link PageFonts}, when a page names them.
 * <p>
 * With some fonts, like Georgia or Comic Sans MS, DirectWrite chooses no font
 * for some scripts (Myanmar, N'Ko, Javanese...). The CSS rules of
 * {@link #getFontFaceRules()} give every font the fallback fonts of Times New
 * Roman for them.
 */
public class WebViewFontFallback {

    private static final Logger LOGGER = LoggerFactory.getLogger(WebViewFontFallback.class);

    /** Makes JavaFX lay out the text after it as complex text. */
    private static final String RIGHT_TO_LEFT_OVERRIDE = Character.toString(0x202E);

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
            0x11103, // Chakma
            0xA800, // Syloti Nagri
            0x118A0, // Warang Citi
            0xA640, 0x2DE0, // Cyrillic Extended-B and -A (Church Slavonic)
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

    /**
     * The family whose glyphs the rules of {@link #getFontFaceRules()} use where
     * another family has none: the font of Serif, WebView's default font, which
     * install() prepares.
     */
    private static final String FALLBACK_FAMILY = "Times New Roman";

    /** The logical fonts of JavaFX, listed by Font.getFamilies(). */
    private static final Set<String> LOGICAL_FAMILIES = Set.of("system", "sansserif", "serif", "monospaced");

    private static String fontFaceRules = "";

    /** The letters of LETTERS of each Unicode block. */
    private static final Map<Character.UnicodeBlock, String> LETTERS_BY_BLOCK = new HashMap<>();

    static {
        for (int letter : LETTERS) {
            LETTERS_BY_BLOCK.merge(Character.UnicodeBlock.of(letter), Character.toString(letter), String::concat);
        }
    }

    private static boolean installed;

    private static boolean enabled;

    /** Characters of the BMP in the blocks of LETTERS. */
    private static BitSet bmpLetters;

    /** Installed font families not in FAMILIES, by name in lower case. */
    private static Map<String, String> otherFamilies;

    /** Blocks of LETTERS whose fonts each other family already has. */
    private static final Map<String, Set<Character.UnicodeBlock>> blocksDone = new HashMap<>();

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
        enabled = true;
        String letters = new String(LETTERS, 0, LETTERS.length);
        for (String family : FAMILIES) {
            addFonts(family, letters);
        }
        fontFaceRules = getFontFaceRules(Font.getFamilies(), FALLBACK_FAMILY);
        // here instead of when the first page is written
        getOtherFamily("");
        findBlocks("", new HashSet<>());
        CssFontFamilies.find("", name -> {
        });
    }

    /**
     * Lays out the letters with each style of the family, which adds the fonts
     * DirectWrite chooses for them to the fallback fonts of the family.
     */
    private static void addFonts(String family, String letters) {
        String text = RIGHT_TO_LEFT_OVERRIDE + letters;
        try {
            for (FontWeight weight : List.of(FontWeight.NORMAL, FontWeight.BOLD)) {
                for (FontPosture posture : List.of(FontPosture.REGULAR, FontPosture.ITALIC)) {
                    Text node = new Text(text);
                    node.setFont(Font.font(family, weight, posture, 12));
                    node.getLayoutBounds();
                }
            }
        } catch (RuntimeException e) {
            // the WebView must work anyway
            LOGGER.warn("Error adding fallback fonts to " + family, e);
        }
    }

    /**
     * Must be called in the JavaFX thread.
     *
     * @return CSS rules to add to the user style sheet of a WebView, empty if not
     *         on Windows. With them, a family used by a page takes the glyphs it
     *         doesn't have from FALLBACK_FAMILY, before the next family of the
     *         page's list. Without them, a family used alone, like font-family:
     *         Georgia, has no fallback for the scripts DirectWrite finds no font
     *         for with that family (Myanmar, N'Ko, Javanese...), which are shown as
     *         boxes.
     */
    public static String getFontFaceRules() {
        install();
        return fontFaceRules;
    }

    /**
     * Makes each family a CSS family of two faces: the fallback family, then the
     * family itself. Faces with the same descriptors are tried in the reverse order
     * of their rules, character by character (CSS Fonts, unicode-range), so the
     * family's own glyphs come first. A local() face uses the font WebView uses for
     * that name, in the style asked for.
     */
    static String getFontFaceRules(List<String> families, String fallback) {
        StringBuilder rules = new StringBuilder();
        String fallbackFace = "src:local(" + toCssString(fallback) + ")}";
        for (String family : families) {
            if (family.equalsIgnoreCase(fallback) || LOGICAL_FAMILIES.contains(family.toLowerCase(Locale.ROOT))) {
                continue;
            }
            String name = toCssString(family);
            rules.append("@font-face{font-family:").append(name).append(';').append(fallbackFace);
            rules.append("@font-face{font-family:").append(name).append(";src:local(").append(name).append(")}");
        }
        return rules.toString();
    }

    private static String toCssString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.append('"').toString();
    }

    /**
     * @return the installed family with this name (as found by
     *         {@link CssFontFamilies}), or null if there is none or it is one of
     *         FAMILIES.
     */
    private static String getOtherFamily(String name) {
        if (otherFamilies == null) {
            otherFamilies = new HashMap<>();
            for (String family : Font.getFamilies()) {
                otherFamilies.put(family.toLowerCase(Locale.ROOT), family);
            }
            for (String family : FAMILIES) {
                otherFamilies.remove(family.toLowerCase(Locale.ROOT));
            }
        }
        return otherFamilies.get(name.toLowerCase(Locale.ROOT));
    }

    /** Adds the blocks of LETTERS the text has. */
    private static void findBlocks(String text, Set<Character.UnicodeBlock> blocks) {
        if (bmpLetters == null) {
            bmpLetters = new BitSet(Character.MIN_SUPPLEMENTARY_CODE_POINT);
            for (int c = 0; c < Character.MIN_SUPPLEMENTARY_CODE_POINT; c++) {
                if (LETTERS_BY_BLOCK.containsKey(Character.UnicodeBlock.of(c))) {
                    bmpLetters.set(c);
                }
            }
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                Character.UnicodeBlock block = Character.UnicodeBlock.of(Character.toCodePoint(c, text.charAt(++i)));
                if (LETTERS_BY_BLOCK.containsKey(block)) {
                    blocks.add(block);
                }
            } else if (bmpLetters.get(c)) {
                blocks.add(Character.UnicodeBlock.of(c));
            }
        }
    }

    /**
     * Adds the fonts for the scripts of LETTERS an HTML has to the other font
     * families it names, before WebView renders it. WebView only tries the families
     * of the CSS list, so when the last installed family of a list is not one of
     * FAMILIES, like in font-family: Georgia, that family must have these fonts
     * too. Each family gets each script once.
     * <p>
     * With some families DirectWrite finds no font for some scripts, like Tai Le or
     * Javanese with Georgia: the rules of {@link #getFontFaceRules()} cover them.
     * Families set by scripts of the page are not found, and have only these rules.
     */
    public static class PageFonts {

        /** End of the previous part, which may have the start of a declaration. */
        private static final int OVERLAP = 256;

        private final Set<String> families = new HashSet<>();

        private final Set<Character.UnicodeBlock> blocks = new HashSet<>();

        private String previousEnd = "";

        /**
         * Must be called in the JavaFX thread with each part of the HTML, in order,
         * before WebView gets it.
         */
        public void add(String html) {
            install();
            if (!enabled) {
                return;
            }
            CssFontFamilies.find(previousEnd + html, name -> {
                String family = getOtherFamily(name);
                if (family != null) {
                    families.add(family);
                }
            });
            previousEnd = html.substring(Math.max(0, html.length() - OVERLAP));
            findBlocks(html, blocks);
            if (blocks.isEmpty()) {
                return;
            }
            for (String family : families) {
                Set<Character.UnicodeBlock> done = blocksDone.computeIfAbsent(family, f -> new HashSet<>());
                StringBuilder letters = new StringBuilder();
                for (Character.UnicodeBlock block : blocks) {
                    if (done.add(block)) {
                        letters.append(LETTERS_BY_BLOCK.get(block));
                    }
                }
                if (letters.length() > 0) {
                    addFonts(family, letters.toString());
                }
            }
        }
    }
}
