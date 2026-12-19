package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.Font;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;

import javax.swing.JScrollBar;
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
        grid.setData(new ByteArrayEditableData("ABCDEFGHIJKLMNOP".repeat(5).getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        grid.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        return grid;
    }

    @Test
    public void anchorsSectionsToTheRightAfterResize() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RtlCodeArea grid = grid();
            for (int width : new int[] { 320, 130, 80, 320, 800, 1024, 320 }) {
                grid.setSize(width, 150);
                BufferedImage image = paint(grid);
                Rectangle area = grid.getCodeSectionRectangle();
                int cell = grid.getCharWidth();
                int padding = Math.max(0, area.width - grid.getCharsPerLine() * cell);
                int preview = padding;
                int address = area.width + grid.getLineNumberSpace();
                int code = preview + (grid.getBytesPerLine() + 1) * cell;
                int y = area.y + 1;
                int height = grid.getLineHeight() - 2;
                assertTrue(hasText(image, address, y, area.x - grid.getLineNumberSpace(), height));
                assertEquals(0, grid.logicalX(address));
                int scroll = grid.getScrollPosition().getScrollCharPosition() * cell + grid.getScrollPosition().getScrollCharOffset();
                assertEquals(Math.max(0, grid.getCharsPerLine() * cell - area.width), scroll);
                if (scroll > 0) {
                    for (var component : grid.getComponents()) {
                        if (component instanceof JScrollBar bar && bar.getOrientation() == JScrollBar.HORIZONTAL) {
                            assertEquals(bar.getMaximum() - bar.getVisibleAmount(), bar.getValue());
                        }
                    }
                }
                if (scroll == 0) {
                    assertTrue(hasText(image, preview, y, cell * 4, height));
                    assertEquals(grid.getPreviewX(), grid.logicalX(preview));
                    assertEquals(area.x, grid.logicalX(code));
                }
                int visible = Math.min(4 * cell, area.width);
                assertTrue(hasText(image, area.width - visible, y, visible, height));
                if (padding > 0) {
                    assertEquals(0, grid.getScrollPosition().getScrollCharPosition());
                    assertEquals(0, grid.getScrollPosition().getScrollCharOffset());
                    assertFalse(hasText(image, 0, y, padding, height));
                    assertTrue(hasText(image, area.width - 2 * cell, 1, 2 * cell, area.y - 3));
                } else {
                    // Widen the panel with the narrow viewport scrolled into the hex section.
                    grid.getScrollPosition().setScrollCharPosition(20);
                    grid.getScrollPosition().setScrollCharOffset(2);
                }
            }
        });
    }

    @Test
    public void offsetsStayFixedWhileScrolling() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RtlCodeArea grid = grid();
            grid.setSize(320, 150);
            BufferedImage before = paint(grid);
            Rectangle area = grid.getCodeSectionRectangle();
            grid.getScrollPosition().setScrollCharPosition(20);
            BufferedImage after = paint(grid);
            assertEquals(20, grid.getScrollPosition().getScrollCharPosition());
            int address = area.width + grid.getLineNumberSpace();
            for (int y = area.y; y < area.y + 5 * grid.getLineHeight(); y++) {
                for (int x = address; x < area.width + area.x; x++) {
                    assertEquals(before.getRGB(x, y), after.getRGB(x, y));
                }
            }
            assertEquals(0, grid.logicalX(address));
            int x = grid.getCharWidth() * 3;
            assertEquals(area.x + grid.computeByteCharPos(2) * grid.getCharWidth(),
                    grid.logicalX(x) + 20 * grid.getCharWidth());
        });
    }

    @Test
    public void narrowViewStartsAtHexAndAllowsScrollingLeftToText() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RtlCodeArea grid = grid();
            grid.setSize(240, 150);
            paint(grid);
            JScrollBar bar = java.util.Arrays.stream(grid.getComponents())
                    .filter(c -> c instanceof JScrollBar scroll && scroll.getOrientation() == JScrollBar.HORIZONTAL)
                    .map(JScrollBar.class::cast).findFirst().orElseThrow();
            assertTrue(bar.isVisible());
            assertTrue(bar.getComponentOrientation().isLeftToRight());
            int right = bar.getMaximum() - bar.getVisibleAmount();
            assertTrue(right > (grid.getBytesPerLine() + 1) * grid.getCharWidth());
            assertEquals(right, bar.getValue());
            bar.setValue(0);
            BufferedImage text = paint(grid);
            assertEquals(0, bar.getValue());
            assertEquals(grid.getPreviewX(), grid.logicalX(0));
            assertTrue(hasText(text, 0, grid.getCodeSectionRectangle().y + 1, grid.getCharWidth() * 4, grid.getLineHeight() - 2));
            bar.setValue(right);
            paint(grid);
            assertEquals(right, bar.getValue());
            assertEquals(grid.getCodeSectionRectangle().x + right - (grid.getBytesPerLine() + 1) * grid.getCharWidth(),
                    grid.logicalX(0) + right);
        });
    }

    private static BufferedImage paint(RtlCodeArea grid) {
        int width = grid.getWidth();
        BufferedImage image = new BufferedImage(width, 150, BufferedImage.TYPE_INT_RGB);
        Graphics graphics = image.createGraphics();
        try {
            graphics.setClip(0, 0, width, 150);
            grid.paintComponent(graphics);
        } finally {
            graphics.dispose();
        }
        return image;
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
            int code = padding + (grid.getBytesPerLine() + 1) * width;
            assertEquals(0, grid.logicalX(area.width + grid.getLineNumberSpace()));
            for (int i = 0; i < grid.getBytesPerLine(); i++) {
                assertEquals(grid.getPreviewX() + i * width, grid.logicalX(padding + i * width));
                int offset = grid.computeByteCharPos(i) * width;
                assertEquals(area.x + offset, grid.logicalX(code + offset));
                assertEquals(area.x + offset + width, grid.logicalX(code + offset + width));
            }
            for (ViewMode mode : new ViewMode[] { ViewMode.CODE_MATRIX, ViewMode.TEXT_PREVIEW }) {
                grid.setViewMode(mode);
                grid.computePaintData();
                area = grid.getCodeSectionRectangle();
                assertEquals(0, grid.logicalX(area.width + grid.getLineNumberSpace()));
                assertEquals(area.x, grid.logicalX(area.width - grid.getCharsPerLine() * grid.getCharWidth()));
            }
        });
    }
}
