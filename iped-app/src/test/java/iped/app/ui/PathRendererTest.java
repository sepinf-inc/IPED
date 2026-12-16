package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.util.List;

import org.junit.Test;

import iped.app.ui.PathRenderer.Parent;
import iped.utils.RtlPath;

public class PathRendererTest {
    @Test
    public void onlyGapsBetweenKnownNamesAreSeparators() {
        String subject = "Re: A/B \\ C >> D";
        String file = "ملف/2026.txt";
        String container = "root\\mail.pst";
        String message = container + ">>" + subject;
        String path = message + "/" + file;
        RtlPath rtl = PathRenderer.assemble(path, file, List.of(new Parent("root", "root"),
                new Parent("mail.pst", container), new Parent(subject, message)));
        assertEquals(List.of("root", "\\", "mail.pst", "<<", subject, "/", file), rtl.parts());
        assertEquals(container + "<<" + subject + "/" + file, String.join("", rtl.parts()));
        assertLeftOf(rtl, subject, "mail.pst");
        assertLeftOf(rtl, "mail.pst", "root");
        assertLeftOf(rtl, "ملف", subject);
    }

    @Test
    public void preservesLeadingSeparatorAndRepeatedNames() {
        RtlPath rtl = PathRenderer.assemble("/A/A/A", "A", List.of(new Parent("A", "/A"), new Parent("A", "/A/A")));
        assertEquals(List.of("/", "A", "/", "A", "/", "A"), rtl.parts());
    }

    @Test
    public void unresolvedParentsAreNotSplitAndHtmlIsEscaped() {
        String name = "<file>/a>>b";
        RtlPath rtl = PathRenderer.assemble("root/not/known/" + name, name, List.of());
        assertEquals(List.of("root/not/known/", name), rtl.parts());
        assertTrue(rtl.html().contains("&lt;file&gt;"));
    }

    @Test
    public void onlyContainerSeparatorsAreMirrored() {
        RtlPath rtl = PathRenderer.assemble("mail.pst>>>>", ">>", List.of(new Parent("mail.pst", "mail.pst")));
        assertEquals(List.of("mail.pst", "<<", ">>"), rtl.parts());
        assertTrue(rtl.html().contains("&lt;&lt;"));
        assertTrue(rtl.html().contains("&gt;&gt;"));
        assertLeftOf(rtl, ">>", "<<");
    }

    @Test
    public void asciiPathRunsFromRightToLeft() {
        RtlPath rtl = PathRenderer.assemble("root/a.zip>>report.pdf", "report.pdf",
                List.of(new Parent("root", "root"), new Parent("a.zip", "root/a.zip")));
        assertLeftOf(rtl, "report.pdf", "<<");
        assertLeftOf(rtl, "<<", "a.zip");
        assertLeftOf(rtl, "a.zip", "/");
        assertLeftOf(rtl, "/", "root");
    }

    @Test
    public void eachNameHasItsOwnDirectionIncludingTheExtension() {
        RtlPath path = PathRenderer.assemble("root/ملف.zip>>report.txt", "report.txt",
                List.of(new Parent("root", "root"), new Parent("ملف.zip", "root/ملف.zip")));
        assertLeftOf(path, "report", "txt");
        assertLeftOf(path, "txt", "<<");
        assertLeftOf(path, "<<", "zip");
        assertLeftOf(path, "zip", "ملف");
        assertLeftOf(path, "ملف", "root");
    }

    private void assertLeftOf(RtlPath path, String left, String right) {
        String text = path.swingText();
        TextLayout layout = new TextLayout(text, new Font(Font.DIALOG, Font.PLAIN, 14),
                new FontRenderContext(null, true, true));
        int a = text.indexOf(left);
        int b = text.indexOf(right);
        assertTrue(layout.getLogicalHighlightShape(a, a + left.length()).getBounds2D().getMaxX()
                <= layout.getLogicalHighlightShape(b, b + right.length()).getBounds2D().getMinX());
    }
}
