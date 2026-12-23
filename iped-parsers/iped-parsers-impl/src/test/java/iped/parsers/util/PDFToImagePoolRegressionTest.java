package iped.parsers.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.Properties;

import javax.imageio.ImageIO;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PDFToImagePoolRegressionTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Properties saved;

    @Before
    public void configure() {
        saved = (Properties) System.getProperties().clone();
        System.setProperty(PDFToImage.EXTERNAL_CONV_PROP, "true");
        System.setProperty(PDFToImage.PDFLIB_PROP, "pdfbox");
        System.setProperty(PDFToImage.RESOLUTION_PROP, "72");
    }

    @After
    public void restore() {
        System.setProperties(saved);
    }

    private File sample(boolean damaged) throws Exception {
        File pdf = tmp.newFile("sample.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(72, 100));
            doc.addPage(page);
            try (PDPageContentStream canvas = new PDPageContentStream(doc, page)) {
                canvas.addRect(10, 10, 30, 30);
                canvas.fill();
            }
            if (damaged) {
                // First subtree claims one page but has no kids. The next leaf is intact.
                COSDictionary root = doc.getPages().getCOSObject();
                COSDictionary broken = new COSDictionary();
                broken.setItem(COSName.TYPE, COSName.PAGES);
                broken.setInt(COSName.COUNT, 1);
                broken.setItem(COSName.KIDS, new COSArray());
                broken.setItem(COSName.PARENT, root);
                root.getCOSArray(COSName.KIDS).add(0, broken);
                root.setInt(COSName.COUNT, 2);
            }
            doc.save(pdf);
        }
        return pdf;
    }

    @Test
    public void validPageAfterBrokenSubtree() throws Exception {
        File pdf = sample(true);
        try (PDFToImage converter = new PDFToImage()) {
            converter.load(pdf);
            assertEquals(2, converter.getNumPages());
            assertFalse(converter.convert(0, tmp.newFile("broken.png")));
            File out = tmp.newFile("valid.png");
            assertTrue("Intact second page should still render", converter.convert(1, out));
            assertEquals(72, ImageIO.read(out).getWidth());
        }
    }

    @Test
    public void differentResolutionOnSameOpenFile() throws Exception {
        File pdf = sample(false);
        try (PDFToImage first = new PDFToImage()) {
            first.load(pdf);
            File a = tmp.newFile("a.png");
            assertTrue(first.convert(0, a));
            assertEquals(72, ImageIO.read(a).getWidth());
            System.setProperty(PDFToImage.RESOLUTION_PROP, "144");
            try (PDFToImage second = new PDFToImage()) {
                second.load(pdf);
                File b = tmp.newFile("b.png");
                assertTrue(second.convert(0, b));
                assertEquals(144, ImageIO.read(b).getWidth());
            }
        }
    }
}
