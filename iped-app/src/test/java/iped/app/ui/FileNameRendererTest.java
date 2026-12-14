package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import iped.viewers.components.HitsTableModel;

public class FileNameRendererTest {
    @Test
    public void preservesUnambiguousNames() {
        assertNull(FileNameRenderer.forRtl(null));
        for (String name : new String[] { "invoice-03.txt", "ملف", "محضر.نص", "photo.jpg", "ملف." }) {
            assertEquals(name, FileNameRenderer.forRtl(name));
        }
    }

    @Test
    public void keepsLatinExtensionTogetherWithItsDot() {
        assertEquals("\u200eمحضر-03\u200e.txt", FileNameRenderer.forRtl("محضر-03.txt"));
    }

    @Test
    public void highlightedNameFitsTheCellAndRetainsTheHighlight() {
        String highlighted = "<font bgcolor=\"yellow\">محضر</font>-03.txt";
        String html = HitsTableModel.htmlStartTag + highlighted + HitsTableModel.htmlEndTag;
        assertEquals("<html><nobr>\u200e<font bgcolor=\"yellow\">محضر</font>-03\u200e.txt</nobr></html>",
                FileNameRenderer.forRtl(html));
    }
}
