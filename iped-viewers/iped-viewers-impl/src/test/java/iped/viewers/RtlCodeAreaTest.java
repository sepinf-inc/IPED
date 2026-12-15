package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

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
        grid.setData(new ByteArrayEditableData(new byte[] { 0x50, 0x4b, 0x03, 0x04 }));
        grid.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        return grid;
    }

    @Test
    public void reversesByteCellsButPreservesDigitsAndTheirAddresses() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RtlCodeArea grid = grid();
            Rectangle area = grid.getCodeSectionRectangle();
            int width = grid.getCharWidth();
            int right = area.x + area.width;
            int addressWidth = area.x - grid.getLineNumberSpace();
            assertEquals(0, grid.logicalX(right - addressWidth));
            for (int i = 0; i < grid.getBytesPerLine(); i++) {
                int x = area.x + grid.computeByteCharPos(i) * width;
                assertEquals(x, grid.logicalX(right - x - 2 * width));
                assertEquals(x + width, grid.logicalX(right - x - width));
                int text = grid.getPreviewX() + i * width;
                assertEquals(text, grid.logicalX(right - text - width));
            }
        });
    }

    @Test
    public void everyPixelHasOneSourceEvenWhenScrolledAndGrouped() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RtlCodeArea grid = grid();
            grid.setSize(320, 150);
            grid.setByteGroupSize(2);
            grid.setSpaceGroupSize(4);
            for (ViewMode mode : ViewMode.values()) {
                grid.setViewMode(mode);
                grid.getScrollPosition().setScrollCharOffset(3);
                Rectangle area = grid.getCodeSectionRectangle();
                boolean[] seen = new boolean[area.x + area.width];
                for (int x = 0; x < seen.length; x++) {
                    int source = grid.logicalX(x);
                    assertFalse(seen[source]);
                    seen[source] = true;
                }
            }
        });
    }
}
