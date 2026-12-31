package iped.viewers.components;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.util.function.DoubleFunction;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;

/**
 * A bar with the position of the media player, or its volume, which goes to
 * where it is clicked, unlike a slider.
 */
class MediaBar extends JComponent {

    private static final long serialVersionUID = 1L;

    private static final int HANDLE = 10;
    private static final int THICKNESS = 4;

    /**
     * Told when the user changes the value.
     */
    interface Listener {

        /**
         * @param value
         *            from 0 to 1.
         * @param adjusting
         *            if the user is still dragging.
         */
        void changed(double value, boolean adjusting);
    }

    private final Listener listener;
    private final DoubleFunction<String> formatter;
    // From 0 to 1
    private double value;
    private boolean dragging;

    /**
     * @param formatter
     *            gives the text of a value, shown when the mouse is over it.
     */
    MediaBar(Listener listener, DoubleFunction<String> formatter, int width) {
        this.listener = listener;
        this.formatter = formatter;
        setPreferredSize(new Dimension(width, 18));
        setMinimumSize(new Dimension(40, 18));
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (isEnabled() && SwingUtilities.isLeftMouseButton(e)) {
                    dragging = true;
                    change(e, true);
                }
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (dragging) {
                    change(e, true);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (dragging && SwingUtilities.isLeftMouseButton(e)) {
                    dragging = false;
                    change(e, false);
                }
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        setToolTipText("");
    }

    private double getValue(MouseEvent e) {
        double length = Math.max(1, getWidth() - HANDLE);
        return Math.max(0, Math.min(1, (e.getX() - HANDLE / 2.0) / length));
    }

    private void change(MouseEvent e, boolean adjusting) {
        value = getValue(e);
        repaint();
        listener.changed(value, adjusting);
    }

    /**
     * Sets the value, unless the user is dragging it.
     */
    void setValue(double value) {
        double limited = Double.isNaN(value) ? 0 : Math.max(0, Math.min(1, value));
        if (!dragging && limited != this.value) {
            this.value = limited;
            repaint();
        }
    }

    @Override
    public String getToolTipText(MouseEvent e) {
        return isEnabled() ? formatter.apply(getValue(e)) : null;
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        double length = Math.max(0, getWidth() - HANDLE);
        double x = HANDLE / 2.0;
        double y = (getHeight() - THICKNESS) / 2.0;
        g2.setColor(MediaPlayerPanel.mixWithBackground(this, 0.3));
        g2.fill(new RoundRectangle2D.Double(x, y, length, THICKNESS, THICKNESS, THICKNESS));
        if (isEnabled()) {
            Color color = MediaPlayerPanel.getHighlight();
            g2.setColor(color);
            g2.fill(new RoundRectangle2D.Double(x, y, length * value, THICKNESS, THICKNESS, THICKNESS));
            g2.fill(new Ellipse2D.Double(length * value, (getHeight() - HANDLE) / 2.0, HANDLE, HANDLE));
        }
        g2.dispose();
    }
}
