package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;

import org.junit.Test;

import iped.viewers.components.HitsTableModel;

public class FileNameRendererTest {
    @Test
    public void preservesUnambiguousNames() {
        assertNull(FileNameRenderer.forRtl(null));
        for (String name : new String[] { "invoice-03.txt", "ملف", "photo.jpg", "ملف." }) {
            assertEquals(name, FileNameRenderer.forRtl(name));
        }
    }

    @Test
    public void keepsExtensionOnRightOnlyInLtr() {
        assertEquals("\u200eمحضر-03\u200e.txt", FileNameRenderer.forLtr("محضر-03.txt"));
        assertExtensionOnLeft("محضر-03.txt");
        assertEquals("\u200eملف\u200e.نص", FileNameRenderer.forLtr("ملف.نص"));
        assertEquals("report.pdf", FileNameRenderer.forLtr("report.pdf"));
    }

    @Test
    public void latinPrefixDoesNotMoveMixedNameExtensionToTheRight() {
        assertExtensionOnLeft("Report ملف 03.txt");
        assertEquals("Report 03.txt", FileNameRenderer.forRtl("Report 03.txt"));
    }

    private void assertExtensionOnLeft(String name) {
        String text = FileNameRenderer.forRtl(name);
        TextLayout layout = new TextLayout(text, new Font(Font.DIALOG, Font.PLAIN, 16),
                new FontRenderContext(null, true, true));
        int dot = text.lastIndexOf('.');
        double right = layout.getLogicalHighlightShape(dot, text.length()).getBounds2D().getMaxX();
        double left = layout.getLogicalHighlightShape(text.indexOf('\u2068') + 1, text.indexOf('\u2069')).getBounds2D().getMinX();
        assertTrue(right <= left);
    }

    @Test
    public void highlightedNameFitsTheCellAndRetainsTheHighlight() {
        String highlighted = "<font bgcolor=\"yellow\">محضر</font>-03.txt";
        String html = HitsTableModel.htmlStartTag + highlighted + HitsTableModel.htmlEndTag;
        assertEquals("<html><nobr>\u200f\u2068<font bgcolor=\"yellow\">محضر</font>-03\u2069\u200f.txt</nobr></html>",
                FileNameRenderer.forRtl(html));
        assertEquals(HitsTableModel.htmlStartTag + "\u200e<font bgcolor=\"yellow\">محضر</font>-03\u200e.txt"
                + HitsTableModel.htmlEndTag, FileNameRenderer.forLtr(html));
    }
}
