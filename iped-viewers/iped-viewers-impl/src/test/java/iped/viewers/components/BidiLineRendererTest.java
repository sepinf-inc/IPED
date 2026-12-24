package iped.viewers.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.awt.Color;
import java.awt.ComponentOrientation;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;

import javax.swing.JTable;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;

import org.junit.Test;

import iped.localization.LocalizedProperties;
import iped.viewers.ATextViewer;

public class BidiLineRendererTest {
    @Test
    public void rightAlignsTextWithoutReorderingBodyLines() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable table = new JTable(1, 1);
            BidiLineRenderer renderer = new BidiLineRenderer(row -> false);
            String body = "<html><pre>Message: 12:00</pre></html>";
            renderer.getTableCellRendererComponent(table, body, false, false, 0, 0);
            assertEquals(BidiLineRenderer.RIGHT, renderer.getHorizontalAlignment());
            assertEquals(body, renderer.getText());
        });
    }

    @Test
    public void metadataKeyAppearsToTheRightOfColonAndValue() {
        String value = "https://example.org:443/report";
        String text = BidiLineRenderer.formatMetadata("dc:source: " + value);
        assertTrue(text.contains("dc:source"));
        assertTrue(text.contains(value));
        TextLayout layout = new TextLayout(text, new Font(Font.MONOSPACED, Font.PLAIN, 12), new FontRenderContext(null, true, true));
        double keyX = layout.getBlackBoxBounds(text.indexOf("dc:source"), text.indexOf("dc:source") + 1).getBounds2D().getCenterX();
        double colonX = layout.getBlackBoxBounds(text.indexOf(": "), text.indexOf(": ") + 1).getBounds2D().getCenterX();
        double valueX = layout.getBlackBoxBounds(text.indexOf(value), text.indexOf(value) + 1).getBounds2D().getCenterX();
        assertTrue(keyX > colonX && colonX > valueX);
    }

    @Test
    public void localizesOnlyMetadataKeysAndKeepsHighlights() {
        String start = ATextViewer.HIGHLIGHT_START_TAG;
        String end = ATextViewer.HIGHLIGHT_END_TAG;
        String key = "image:" + start + "Height" + end;
        String value = "image:Height: " + start + "12:34" + end + " https://example.org";
        String label = LocalizedProperties.getLocalizedField("image:Height");
        assertEquals(BidiLineRenderer.formatMetadata("image:Height: 220"),
                BidiLineRenderer.formatMetadata("  image:Height: 220"));
        String expected = label.equals("image:Height") ? key : start + label + end;
        assertEquals("\u200f\u2068" + expected + "\u2069: \u2068" + value + "\u2069",
                BidiLineRenderer.formatMetadata(key + ": " + value));
        assertEquals("\u200f\u2068" + key + "_unknown\u2069: \u2068" + value + "\u2069",
                BidiLineRenderer.formatMetadata(key + "_unknown: " + value));
    }

    @Test
    public void centersHitsAtOriginalRowHeight() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            HitsTable table = new HitsTable(new DefaultTableModel(3, 2));
            table.applyComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
            int originalHeight = table.getRowHeight();
            BidiLineRenderer.installForHits(table);
            table.getColumnModel().getColumn(0).setPreferredWidth(50);
            table.getColumnModel().getColumn(1).setPreferredWidth(4096);
            table.setSize(4146, originalHeight * 3);
            table.doLayout();
            table.setForeground(Color.BLACK);
            table.setSelectionForeground(Color.BLACK);
            table.setRowSelectionInterval(1, 1);
            String hit = ATextViewer.HIGHLIGHT_START_TAG + "البحث" + ATextViewer.HIGHLIGHT_END_TAG;
            table.setValueAt(HitsTableModel.htmlStartTag + "نتائج " + hit + " في الملفات" + HitsTableModel.htmlEndTag, 0, 1);
            table.setValueAt(HitsTableModel.htmlStartTag + "Report &amp; IPED\n" + hit + " 123 " + hit
                    + " results".repeat(10) + HitsTableModel.htmlEndTag, 1, 1);
            table.setValueAt(HitsTableModel.htmlStartTag + "Long text " + hit + " results".repeat(110)
                    + HitsTableModel.htmlEndTag, 2, 1);
            assertEquals(originalHeight, table.getRowHeight());

            BufferedImage image = new BufferedImage(table.getWidth(), table.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics graphics = image.createGraphics();
            try {
                table.paint(graphics);
            } finally {
                graphics.dispose();
            }
            for (int row = 0; row < 3; row++) {
                Rectangle cell = table.getCellRect(row, 1, false);
                int top = cell.height;
                int bottom = -1;
                boolean highlighted = false;
                for (int x = cell.x; x < cell.x + cell.width; x++) {
                    for (int y = 0; y < cell.height; y++) {
                        int rgb = image.getRGB(x, cell.y + y);
                        if (rgb == Color.YELLOW.getRGB()) {
                            highlighted = true;
                        } else if (rgb == Color.BLACK.getRGB()) {
                            top = Math.min(top, y);
                            bottom = Math.max(bottom, y);
                        }
                    }
                }
                assertTrue(highlighted);
                assertTrue(bottom >= top);
                assertEquals(top, cell.height - 1 - bottom, 2);
            }
        });
    }

    @Test
    public void firstStrongCharacterDeterminesDirectionIgnoringMarkup() {
        assertTrue(BidiLineRenderer.isRtl("<html><pre>03 <font bgcolor=\"yellow\">عقد</font> IPED</pre></html>"));
        assertFalse(BidiLineRenderer.isRtl("<html><pre>Invoice 03 عقد</pre></html>"));
        assertFalse(BidiLineRenderer.isRtl("<html><pre>2026-05-07 03:42</pre></html>"));
    }

    @Test
    public void scrollBoundsFollowPaintedBodyAndMetadataHighlights() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String start = ATextViewer.HIGHLIGHT_START_TAG;
            String end = ATextViewer.HIGHLIGHT_END_TAG;
            String[] lines = {
                    "العربية ".repeat(20) + start + "عقد 123" + end + " English ".repeat(20),
                    "English ".repeat(20) + start + "عقد &amp; 123" + end + " العربية ".repeat(20),
                    "abc " + start + "مرحبا123abc" + end + " xyz",
                    "image:" + start + "Height" + end + ": " + "بيانات ".repeat(20),
                    "image:Height: " + "بيانات ".repeat(20) + start + "123 &amp; عقد" + end
            };
            JTable table = new JTable(lines.length, 1);
            table.applyComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
            table.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
            table.setShowGrid(false);
            table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            table.getColumnModel().getColumn(0).setPreferredWidth(4096);
            table.getColumnModel().getColumn(0).setCellRenderer(new BidiLineRenderer(row -> row >= 3));
            table.setSize(4096, table.getRowHeight() * lines.length);
            table.doLayout();
            JViewport viewport = new JViewport();
            viewport.setSize(300, table.getHeight());
            viewport.setView(table);
            for (int row = 0; row < lines.length; row++) {
                table.setValueAt("<html><pre>" + lines[row] + "</pre></html>", row, 0);
            }
            BufferedImage image = new BufferedImage(table.getWidth(), table.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics graphics = image.createGraphics();
            try {
                table.paint(graphics);
            } finally {
                graphics.dispose();
            }
            for (int row = 0; row < lines.length; row++) {
                Rectangle bounds;
                try {
                    bounds = BidiLineRenderer.getFirstHitBounds(table, row);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                assertNotNull(bounds);
                int minX = table.getWidth();
                int maxX = -1;
                Rectangle cell = table.getCellRect(row, 0, false);
                for (int x = 0; x < table.getWidth(); x++) {
                    for (int y = cell.y; y < cell.y + cell.height; y++) {
                        if (image.getRGB(x, y) == Color.YELLOW.getRGB()) {
                            minX = Math.min(minX, x);
                            maxX = Math.max(maxX, x);
                        }
                    }
                }
                assertTrue("No painted highlight in row " + row, maxX >= minX);
                assertTrue("Bounds miss highlight in row " + row + ": " + bounds + " vs " + minX + ".." + maxX,
                        bounds.x <= minX && bounds.x + bounds.width > maxX);
                table.scrollRectToVisible(bounds);
                Rectangle visible = viewport.getViewRect();
                assertTrue("Highlight is outside viewport in row " + row,
                        visible.x <= minX && visible.x + visible.width > maxX);
            }
        });
    }

    @Test
    public void metadataScrollBoundsUseDisplayScale() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            double scale = 1.5;
            BufferedImage image = new BufferedImage(6144, 24, BufferedImage.TYPE_INT_RGB);
            JTable table = new JTable(1, 1) {
                @Override
                public Graphics getGraphics() {
                    Graphics2D graphics = image.createGraphics();
                    graphics.scale(scale, scale);
                    return graphics;
                }
            };
            table.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
            table.setShowGrid(false);
            table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            table.getColumnModel().getColumn(0).setPreferredWidth(4096);
            table.getColumnModel().getColumn(0).setCellRenderer(new BidiLineRenderer(row -> true));
            table.setSize(4096, 16);
            table.doLayout();
            table.setValueAt("<html><pre>image:Height: " + "بيانات ".repeat(20)
                    + ATextViewer.HIGHLIGHT_START_TAG + "123 &amp; عقد" + ATextViewer.HIGHLIGHT_END_TAG
                    + "</pre></html>", 0, 0);
            Graphics graphics = table.getGraphics();
            try {
                table.paint(graphics);
            } finally {
                graphics.dispose();
            }
            Rectangle bounds;
            try {
                bounds = BidiLineRenderer.getFirstHitBounds(table, 0);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            assertNotNull(bounds);
            int minX = image.getWidth();
            int maxX = -1;
            for (int x = 0; x < image.getWidth(); x++) {
                for (int y = 0; y < image.getHeight(); y++) {
                    if (image.getRGB(x, y) == Color.YELLOW.getRGB()) {
                        minX = Math.min(minX, x);
                        maxX = Math.max(maxX, x);
                    }
                }
            }
            assertTrue(maxX >= minX);
            assertTrue("Bounds miss scaled highlight: " + bounds + " vs " + minX + ".." + maxX,
                    Math.floor(bounds.x * scale) <= minX && Math.ceil((bounds.x + bounds.width) * scale) > maxX);
        });
    }
}
