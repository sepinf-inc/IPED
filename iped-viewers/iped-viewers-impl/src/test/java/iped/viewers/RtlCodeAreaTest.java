package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.Font;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;

import javax.swing.SwingUtilities;

import org.exbin.deltahex.ViewMode;
import org.exbin.utils.binary_data.ByteArrayEditableData;
import org.junit.Test;

public class RtlCodeAreaTest {
    private static RtlCodeArea grid() {
        // DeltaHex obtains the font metrics from the component's graphics.
        BufferedImage image = new BufferedImage(800, 150, BufferedImage.TYPE_INT_RGB);
        RtlCodeArea grid = new RtlCodeArea() {
            @Override
            public Graphics getGraphics() {
                return image.createGraphics();
            }
        };
        grid.setSize(image.getWidth(), image.getHeight());
        grid.setData(new ByteArrayEditableData(new byte[] { 0x50, 0x4b, 0x41, 0x42 }));
        grid.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        return grid;
    }

    @Test
    public void anchorsSectionsToTheRightAfterResize() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RtlCodeArea grid = grid();
            for (int width : new int[] { 320, 800, 1024, 320 }) {
                grid.setSize(width, 150);
                BufferedImage image = new BufferedImage(width, 150, BufferedImage.TYPE_INT_RGB);
                Graphics graphics = image.createGraphics();
                try {
                    graphics.setClip(0, 0, width, 150);
                    grid.paintComponent(graphics);
                } finally {
                    graphics.dispose();
                }
                Rectangle area = grid.getCodeSectionRectangle();
                int cell = grid.getCharWidth();
                int padding = Math.max(0, area.width - grid.getCharsPerLine() * cell);
                int preview = area.x + padding;
                int code = preview + (grid.getBytesPerLine() + 1) * cell;
                int y = area.y + 1;
                int height = grid.getLineHeight() - 2;
                assertTrue(hasText(image, preview, y, cell * 4, height));
                assertTrue(hasText(image, code, y, cell * 4, height));
                assertEquals(grid.getPreviewX(), grid.logicalX(preview));
                assertEquals(area.x, grid.logicalX(code));
                if (padding > 0) {
                    assertEquals(0, grid.getScrollPosition().getScrollCharPosition());
                    assertEquals(0, grid.getScrollPosition().getScrollCharOffset());
                    assertFalse(hasText(image, 0, y, padding, height));
                    assertTrue(hasText(image, area.x + area.width - 2 * cell, 1, 2 * cell, area.y - 3));
                } else {
                    // Widen the panel with the narrow viewport scrolled into the hex section.
                    grid.getScrollPosition().setScrollCharPosition(20);
                    grid.getScrollPosition().setScrollCharOffset(2);
                }
            }
        });
    }

    private static boolean hasText(BufferedImage image, int x, int y, int width, int height) {
        int background = image.getRGB(x, y);
        for (int i = x; i < x + width; i++) {
            for (int j = y; j < y + height; j++) {
                if (image.getRGB(i, j) != background) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    public void swapsSectionsWithoutReversingBytes() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RtlCodeArea grid = grid();
            Rectangle area = grid.getCodeSectionRectangle();
            int width = grid.getCharWidth();
            int padding = area.width - grid.getCharsPerLine() * width;
            int code = padding + area.x + (grid.getBytesPerLine() + 1) * width;
            assertEquals(0, grid.logicalX(padding));
            for (int i = 0; i < grid.getBytesPerLine(); i++) {
                assertEquals(grid.getPreviewX() + i * width, grid.logicalX(padding + area.x + i * width));
                int offset = grid.computeByteCharPos(i) * width;
                assertEquals(area.x + offset, grid.logicalX(code + offset));
                assertEquals(area.x + offset + width, grid.logicalX(code + offset + width));
            }
            for (ViewMode mode : new ViewMode[] { ViewMode.CODE_MATRIX, ViewMode.TEXT_PREVIEW }) {
                grid.setViewMode(mode);
                assertEquals(code, grid.logicalX(code));
            }
        });
    }
}
