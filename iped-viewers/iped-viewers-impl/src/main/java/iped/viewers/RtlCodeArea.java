package iped.viewers;

import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

import org.exbin.deltahex.ViewMode;
import org.exbin.deltahex.swing.CodeArea;
import org.exbin.utils.binary_data.BinaryData;

/** Place offsets on the right without reversing the digits, bytes or decoded text. */
class RtlCodeArea extends CodeArea {
    private static final long serialVersionUID = 1L;
    private transient BufferedImage buffer;
    private int lastOverflow = -1;

    @Override
    public void setData(BinaryData data) {
        lastOverflow = -1;
        super.setData(data);
    }

    @Override
    public void paintComponent(Graphics graphics) {
        if (getCharWidth() <= 0) {
            super.paintComponent(graphics);
            return;
        }
        Graphics2D g = (Graphics2D) graphics;
        double scale = g.getTransform().getScaleX();
        int width = (int) Math.ceil(getWidth() * scale);
        int height = (int) Math.ceil(getHeight() * scale);
        if (width <= 0 || height <= 0) {
            return;
        }
        // A previous maximum value would prevent Swing from growing the scrollbar extent.
        if (buffer != null && buffer.getWidth() < width && scrollX() > 0) {
            getScrollPosition().setScrollCharPosition(0);
            getScrollPosition().setScrollCharOffset(0);
            updateScrollBars();
            lastOverflow = -1;
        }
        if (buffer == null || buffer.getWidth() != width || buffer.getHeight() != height) {
            buffer = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        }

        // DeltaHex refreshes the grid dimensions during painting after a resize.
        boolean dual = getViewMode() == ViewMode.DUAL;
        int originX = dual ? Math.max(0, scrollX() - (getBytesPerLine() + 1) * getCharWidth()) : scrollX();
        paintGrid(scale, originX);
        Rectangle area = getCodeSectionRectangle();
        int left = area.x;
        int right = left + area.width;
        int cell = getCharWidth();
        int textWidth = getBytesPerLine() * cell;
        // Anchor the hex columns next to the offset gutter when the viewport
        // changes. Ordinary repaints must preserve manual horizontal scrolling.
        int overflow = Math.max(0, getCharsPerLine() * cell - area.width);
        if (overflow != lastOverflow) {
            lastOverflow = overflow;
            int target = overflow;
            if (getHorizontalScrollMode() == HorizontalScrollMode.PER_CHAR) {
                target = ((overflow + cell - 1) / cell) * cell;
            }
            getScrollPosition().setScrollCharPosition(target / cell);
            getScrollPosition().setScrollCharOffset(target % cell);
            updateScrollBars();
            int origin = dual ? Math.max(0, scrollX() - textWidth - cell) : scrollX();
            if (origin != originX) {
                paintGrid(scale, origin);
            }
        }
        int scroll = scrollX();
        int end = left + textWidth - scroll;
        int codeStart = end + cell;

        // Keep the address gutter fixed at the right edge, with its divider facing the data.
        int divider = Math.min(left, getLineNumberSpace());
        copy(g, scale, left - divider, area.width, divider);
        copy(g, scale, 0, area.width + divider, left - divider);
        int padding = leftPadding();
        copy(g, scale, right - padding, 0, padding);
        if (!dual) {
            copy(g, scale, left, padding, area.width - padding);
            return;
        }

        int shift = padding - left;
        int dest = Math.max(left, codeStart);
        int dataEnd = getPreviewX() + textWidth - scroll;
        copy(g, scale, left, dest + shift, Math.min(dataEnd, right) - dest);
        if (codeStart > left) {
            int preview = getPreviewX() - left;
            int origin = preview + textWidth <= area.width ? 0 : preview + scroll;
            if (origin != 0) {
                paintGrid(scale, origin);
            }
            copy(g, scale, getPreviewX() + scroll - origin, padding, Math.min(end, right) - left);
            int gap = Math.max(left, end);
            if (origin != 0 && gap < right) {
                origin = preview - cell;
                paintGrid(scale, origin);
            }
            copy(g, scale, getPreviewX() - cell - origin + gap - end, gap + shift, Math.min(codeStart, right) - gap);
        }
    }

    private int leftPadding() {
        return Math.max(0, getCodeSectionRectangle().width - getCharsPerLine() * getCharWidth());
    }

    private int scrollX() {
        return getScrollPosition().getScrollCharPosition() * getCharWidth() + getScrollPosition().getScrollCharOffset();
    }

    private void paintGrid(double scale, int origin) {
        Graphics2D grid = buffer.createGraphics();
        ScrollPosition position = getScrollPosition();
        int saved = scrollX();
        try {
            position.setScrollCharPosition(origin / getCharWidth());
            position.setScrollCharOffset(origin % getCharWidth());
            grid.scale(scale, scale);
            grid.setFont(getFont());
            grid.setClip(0, 0, getWidth(), getHeight());
            grid.setColor(getBackground());
            grid.fillRect(0, 0, getWidth(), getHeight());
            super.paintComponent(grid);
        } finally {
            position.setScrollCharPosition(saved / getCharWidth());
            position.setScrollCharOffset(saved % getCharWidth());
            grid.dispose();
        }
    }

    private void copy(Graphics2D g, double scale, int source, int dest, int length) {
        if (length > 0) {
            g.drawImage(buffer, dest, 0, dest + length, getHeight(), (int) Math.round(source * scale), 0,
                    (int) Math.round((source + length) * scale), buffer.getHeight(), null);
        }
    }

    int logicalX(int x) {
        Rectangle area = getCodeSectionRectangle();
        int left = area.x;
        if (x >= area.width) {
            int divider = Math.min(left, getLineNumberSpace());
            int addressX = x - area.width - divider;
            return addressX < 0 ? left + addressX : addressX;
        }
        x += left - leftPadding();
        if (x < left || getViewMode() != ViewMode.DUAL) {
            return Math.max(0, x);
        }
        int offset = x - left + scrollX();
        int textWidth = getBytesPerLine() * getCharWidth();
        if (offset < textWidth) {
            return x + getPreviewX() - left;
        }
        if (offset < textWidth + getCharWidth()) {
            return x + getPreviewX() - left - textWidth - getCharWidth();
        }
        return x - textWidth - getCharWidth();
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
        super.paintImmediately(0, bounds.y, getWidth(), bounds.height);
    }
}
