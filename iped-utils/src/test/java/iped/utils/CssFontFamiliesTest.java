package iped.utils;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class CssFontFamiliesTest {

    private static List<String> find(String html) {
        List<String> names = new ArrayList<>();
        CssFontFamilies.find(html, names::add);
        return names;
    }

    @Test
    public void testFontFamilyProperty() {
        assertEquals(List.of("georgia"), find("<style>body { font-family: Georgia; }</style>"));
        assertEquals(List.of("segoe ui", "times new roman", "serif"),
                find("p{font-family:\"Segoe UI\", 'Times New Roman' , serif}"));
        assertEquals(List.of("cambria"), find("<span style='FONT-FAMILY: Cambria !important'>"));
        assertEquals(List.of("georgia"), find("<p style=\"font-family:Georgia\" class=\"x\">"));
    }

    @Test
    public void testQuotesWrittenAsEntities() {
        assertEquals(List.of("calibri", "sans-serif"),
                find("<p style=\"font-family:&quot;Calibri&quot;,sans-serif;color:red\">"));
        assertEquals(List.of("segoe ui"), find("<p style='font-family:&#39;Segoe UI&#39;'>"));
    }

    @Test
    public void testFontShorthand() {
        assertEquals(List.of("georgia", "serif"), find("h1 { font: italic bold 12px/30px Georgia, serif; }"));
        assertEquals(List.of("times new roman"), find("p { font: small-caps 700 12pt Times New Roman; }"));
        assertEquals(List.of("palatino linotype"), find("p{font:1.2em/normal 'Palatino Linotype'}"));
        assertEquals(List.of("consolas"), find("pre { font: x-small Consolas }"));
        assertEquals(List.of(), find("p { -webkit-font: 12px Georgia }"));
    }

    @Test
    public void testFontElementAndSvgAttribute() {
        assertEquals(List.of("courier new", "monospace"), find("<font face=\"Courier New, monospace\">"));
        assertEquals(List.of("georgia"), find("<FONT SIZE=2 FACE=Georgia>"));
        assertEquals(List.of("georgia", "serif"), find("<text x='0' font-family='Georgia, serif'>"));
    }

    @Test
    public void testNamesInOtherScripts() {
        assertEquals(List.of("ＭＳ ゴシック", "微软雅黑"), find("p{font-family:'ＭＳ ゴシック', 微软雅黑}"));
    }

    @Test
    public void testRepeatedListsGiveTheirNamesOnce() {
        assertEquals(List.of("calibri", "sans-serif"),
                find("<p style='font-family:Calibri,sans-serif'>a</p><p style='font-family:Calibri,sans-serif'>b</p>"));
    }

    @Test
    public void testNoFamilies() {
        assertEquals(List.of(), find("p { font-size: 12px; font-weight: bold; font: inherit; }"));
        assertEquals(List.of(), find("<p>The fonts were fine, see <font size=2>this</font></p>"));
        assertEquals(List.of(), find("<p>A fonte: as fontes da p&aacute;gina</p>"));
    }
}
