package iped.utils;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the font families HTML names: in the CSS properties font-family and
 * font, in style elements or attributes, in the face attribute of font elements
 * and in the font-family attribute of SVG. It looks for these declarations in
 * the text, without parsing it, so it also works on parts of a document and may
 * return names found elsewhere, like in the page text.
 */
public class CssFontFamilies {

    /** A family name: quoted, or words separated by spaces. */
    private static final String NAME = "(?:\"[^\"]*+\"|'[^']*+'|[\\w\\- \\t]++)";

    private static final String LIST = NAME + "(?:\\s*+,\\s*+" + NAME + ")*+";

    // The patterns start with text and are matched against the HTML in lower
    // case, so they are searched quickly (case insensitive matching is slower)
    private static final Pattern FONT_FAMILY = Pattern.compile("font-family\\s*+[:=]\\s*+(" + LIST + ")",
            Pattern.UNICODE_CHARACTER_CLASS);

    /**
     * The families of the font shorthand follow the size, which has a unit or is a
     * keyword, and the optional line height.
     */
    private static final Pattern FONT = Pattern.compile("font\\s*+:[^;{}<>\"']{0,100}?(?<![\\w.-])"
            + "(?:[\\d.]++(?:px|pt|pc|em|rem|ex|ch|vw|vh|vmin|vmax|cm|mm|in|q|%)|(?:xx?-)?small|(?:xx?-)?large|medium"
            + "|smaller|larger)(?:\\s*+/\\s*+[\\w.%]++)?\\s++(" + LIST + ")", Pattern.UNICODE_CHARACTER_CLASS);

    private static final Pattern FACE = Pattern.compile(
            "<font\\b[^>]*?\\sface\\s*+=\\s*+(?:\"([^\"]*+)\"|'([^']*+)'|([^\\s>]++))",
            Pattern.UNICODE_CHARACTER_CLASS);

    private static final Pattern SPACES = Pattern.compile("\\s+");

    private CssFontFamilies() {
    }

    /**
     * Gives each family name found to the consumer, in lower case, without quotes
     * and with single spaces. A name may be given more than once.
     */
    public static void find(String html, Consumer<String> families) {
        if (!mayDeclareFonts(html, 'f') && !mayDeclareFonts(html, 'F')) {
            // most parts of a large page, like the messages of a chat
            return;
        }
        html = toLowerCaseAscii(html);
        if (html.indexOf('&') >= 0) {
            // quotes of names in attributes, as written by Outlook
            html = html.replace("&quot;", "\"").replace("&#34;", "\"").replace("&#x22;", "\"").replace("&apos;", "'")
                    .replace("&#39;", "'").replace("&#x27;", "'");
        }
        // pages repeat the same lists, like in the style of each paragraph
        Set<String> lists = new HashSet<>();
        Matcher m = FONT_FAMILY.matcher(html);
        while (m.find()) {
            addNames(m.group(1), lists, families);
        }
        m = FONT.matcher(html);
        while (m.find()) {
            // not the end of another property, like -webkit-font
            int start = m.start();
            if (start == 0 || !isNamePart(html.charAt(start - 1))) {
                addNames(m.group(1), lists, families);
            }
        }
        m = FACE.matcher(html);
        while (m.find()) {
            for (int group = 1; group <= 3; group++) {
                if (m.group(group) != null) {
                    addNames(m.group(group), lists, families);
                }
            }
        }
    }

    /**
     * @return if the text has font-family, font followed by a colon or a font
     *         element whose name starts with this letter.
     */
    private static boolean mayDeclareFonts(String html, char first) {
        for (int i = html.indexOf(first); i >= 0; i = html.indexOf(first, i + 1)) {
            if (!html.regionMatches(true, i, "font", 0, 4)) {
                continue;
            }
            if ((i > 0 && html.charAt(i - 1) == '<') || html.regionMatches(true, i + 4, "-family", 0, 7)) {
                return true;
            }
            int j = i + 4;
            while (j < html.length() && Character.isWhitespace(html.charAt(j))) {
                j++;
            }
            if (j < html.length() && html.charAt(j) == ':') {
                return true;
            }
        }
        return false;
    }

    /** Same length as the text, so its parts keep their positions. */
    private static String toLowerCaseAscii(String text) {
        char[] chars = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                if (chars == null) {
                    chars = text.toCharArray();
                }
                chars[i] = (char) (c + ('a' - 'A'));
            }
        }
        return chars != null ? new String(chars) : text;
    }

    private static boolean isNamePart(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_';
    }

    private static void addNames(String list, Set<String> lists, Consumer<String> families) {
        if (!lists.add(list)) {
            return;
        }
        for (String name : list.split(",")) {
            name = name.trim();
            if (name.startsWith("\"") || name.startsWith("'")) {
                name = name.substring(1);
            }
            if (name.endsWith("\"") || name.endsWith("'")) {
                name = name.substring(0, name.length() - 1);
            }
            name = SPACES.matcher(name.trim()).replaceAll(" ");
            if (!name.isEmpty()) {
                families.accept(name);
            }
        }
    }
}
