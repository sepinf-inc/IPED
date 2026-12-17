package iped.viewers;

import java.awt.Component;
import java.awt.ComponentOrientation;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

import javax.swing.JScrollBar;

import org.exbin.deltahex.ViewMode;
import org.exbin.deltahex.swing.CodeArea;

/**
 * DeltaHex paints offsets, code, decoded text and both carets in one LTR grid.
 * Reorder complete cells in the viewport so numbers and glyphs remain readable.
 * All data, search and clipboard operations still use the original offsets.
 */
class RtlCodeArea extends CodeArea {
    private static final long serialVersionUID = 1L;
    private transient BufferedImage buffer;

    RtlCodeArea() {
        for (Component child : getComponents()) {
            if (child instanceof JScrollBar bar && bar.getOrientation() == JScrollBar.HORIZONTAL) {
                bar.setComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
            }
        }
    }

    @Override
    public void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics;
        double scale = g.getTransform().getScaleX();
        int width = (int) Math.ceil(getWidth() * scale);
        int height = (int) Math.ceil(getHeight() * scale);
        if (width <= 0 || height <= 0) {
            return;
        }
        if (buffer == null || buffer.getWidth() != width || buffer.getHeight() != height) {
            buffer = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        }
        Graphics2D grid = buffer.createGraphics();
        try {
            grid.scale(scale, scale);
            grid.setFont(g.getFont());
            grid.setColor(getBackground());
            grid.fillRect(0, 0, getWidth(), getHeight());
            grid.setClip(0, 0, getWidth(), getHeight());
            super.paintComponent(grid);
        } finally {
            grid.dispose();
        }

        Rectangle area = getCodeSectionRectangle();
        int right = area.x + area.width;
        for (int x = 0; x < right;) {
            int end = cellEnd(x, right);
            g.drawImage(buffer, right - end, 0, right - x, getHeight(), (int) Math.round(x * scale), 0,
                    (int) Math.round(end * scale), height, null);
            x = end;
        }
    }

    // Offsets and each byte's digits form indivisible cells. Preview characters and gaps use one column.
    private int cellEnd(int x, int right) {
        int left = getCodeSectionRectangle().x;
        if (x < left) {
            // Keep the separator between the row address and the first byte.
            int addressEnd = left - getLineNumberSpace();
            return x < addressEnd ? addressEnd : left;
        }
        int width = getCharWidth();
        if (width <= 0) {
            return right;
        }
        ScrollPosition scroll = getScrollPosition();
        int offset = x - left + scroll.getScrollCharOffset();
        int column = scroll.getScrollCharPosition() + offset / width;
        int span = 1;
        if (getViewMode() != ViewMode.TEXT_PREVIEW && column < computeByteCharPos(getBytesPerLine(), false)) {
            int index = computeByteOffsetPerCodeCharOffset(column);
            span = Math.max(1, computeByteCharPos(index) + getCodeType().getMaxDigits() - column);
        }
        return Math.min(right, x + span * width - offset % width);
    }

    int logicalX(int x) {
        Rectangle area = getCodeSectionRectangle();
        int right = area.x + area.width;
        if (right <= 0) {
            return x;
        }
        if (x < 0 || x >= right) {
            return right - 1 - x;
        }
        int target = right - 1 - x;
        int start = 0;
        int end = cellEnd(start, right);
        while (target >= end) {
            start = end;
            end = cellEnd(start, right);
        }
        return start + x - (right - end);
    }

    private void dispatchInGrid(MouseEvent event, Consumer<MouseEvent> dispatch) {
        int delta = logicalX(event.getX()) - event.getX();
        event.translatePoint(delta, 0);
        try {
            dispatch.accept(event);
        } finally {
            event.translatePoint(-delta, 0);
        }
    }

    @Override
    protected void processMouseEvent(MouseEvent event) {
        if (event.getID() == MouseEvent.MOUSE_PRESSED && event.getButton() == MouseEvent.BUTTON1) {
            dispatchInGrid(event, super::processMouseEvent);
        } else {
            super.processMouseEvent(event);
        }
    }

    @Override
    protected void processMouseMotionEvent(MouseEvent event) {
        dispatchInGrid(event, super::processMouseMotionEvent);
    }

    @Override
    public void paintImmediately(Rectangle bounds) {
        // Caret blink requests use DeltaHex's original coordinates.
        super.paintImmediately(0, bounds.y, getWidth(), bounds.height);
    }
}
