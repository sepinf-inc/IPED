package iped.viewers.components;

import java.awt.Canvas;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;

import javax.swing.Icon;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.jna.Native;

/**
 * Where the video is drawn by the player, an external process: a native
 * component, whose window is given to the player. Its window is replaced when
 * it is moved to another one, e.g. by the docking of the viewers or for the full
 * screen: on Windows the player gets a {@link VideoWindow} in it, which is moved
 * to the new one. Shows a message or an icon while there is no video.
 * <p>
 * The video can be enlarged with the mouse wheel and dragged. The window of the
 * player in it is disabled, so the events of the mouse come here.
 */
class VideoCanvas extends Canvas {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(VideoCanvas.class);

    /**
     * Told when the native window is created or destroyed, in the event dispatch
     * thread.
     */
    interface Listener {

        void windowCreated();

        /**
         * Called before it is destroyed.
         */
        void windowDestroyed();

        /**
         * The user changed the part of the video that is seen.
         */
        void zoomChanged(VideoZoom zoom);
    }

    /**
     * How long the player goes on without a component to show the video, in
     * milliseconds, as it may be on its way to another place.
     */
    private static final int AWAY_TIME = 1000;

    private final Listener listener;
    // Of the component itself, 0 if there is none
    private long componentId;
    // Inside it, null if it can't be used
    private volatile VideoWindow window;
    // The one given to the player
    private volatile long windowId;
    private final Timer awayTimer = new Timer(AWAY_TIME, e -> onAway());
    private String message;
    private Icon icon;
    // If the player draws the video in it, and if it must not be seen
    private volatile boolean videoActive;
    private volatile boolean covered;
    // If this component is to be seen, though it is hidden while there is no window
    // to hide in it
    private boolean visible = true;
    private final VideoZoom zoom = new VideoZoom();

    VideoCanvas(Listener listener) {
        this.listener = listener;
        setBackground(Color.BLACK);
        setForeground(new Color(0xD0D0D0));
        // The keys are taken by the panel
        setFocusable(false);
        MouseAdapter mouse = new MouseAdapter() {
            private Point last;

            @Override
            public void mousePressed(MouseEvent e) {
                last = SwingUtilities.isLeftMouseButton(e) ? e.getPoint() : null;
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (last != null && videoActive && zoom.getZoom() > 1) {
                    zoom.move(e.getX() - last.x, e.getY() - last.y);
                    listener.zoomChanged(zoom);
                }
                last = last == null ? null : e.getPoint();
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                double before = zoom.getZoom();
                if (videoActive) {
                    zoom.zoom(Math.pow(1.2, -e.getPreciseWheelRotation()), e.getX(), e.getY());
                }
                if (zoom.getZoom() != before) {
                    listener.zoomChanged(zoom);
                }
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
        awayTimer.setRepeats(false);
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (window != null && componentId != 0) {
                    window.resize(componentId);
                }
                zoom.setPlace(getWidth(), getHeight());
                if (zoom.getZoom() > 1) {
                    listener.zoomChanged(zoom);
                }
            }
        });
    }

    VideoZoom getZoom() {
        return zoom;
    }

    @Override
    public void addNotify() {
        super.addNotify();
        awayTimer.stop();
        try {
            componentId = Native.getComponentID(this);
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            LOGGER.warn("Window of the video not found", e);
            componentId = 0;
        }
        if (window == null && componentId != 0) {
            window = VideoWindow.create();
        }
        if (window != null && !window.enter(componentId)) {
            LOGGER.warn("The window of the video was not moved");
            if (windowId != 0) {
                onDestroyed();
            } else {
                disposeWindow();
            }
        }
        showWindow();
        if (windowId == 0 && componentId != 0) {
            windowId = window != null ? window.getId() : componentId;
            listener.windowCreated();
        }
    }

    @Override
    public void removeNotify() {
        if (windowId != 0) {
            if (window != null && window.leave()) {
                awayTimer.restart();
            } else {
                onDestroyed();
            }
        }
        componentId = 0;
        super.removeNotify();
    }

    /**
     * It is in no window since some time ago.
     */
    private void onAway() {
        if (windowId != 0 && !isDisplayable()) {
            onDestroyed();
        }
    }

    private void onDestroyed() {
        windowId = 0;
        listener.windowDestroyed();
        disposeWindow();
    }

    private void disposeWindow() {
        if (window != null) {
            window.dispose();
            window = null;
        }
    }

    /**
     * @return the id of its native window, 0 if there is none now. Can be called
     *         from any thread.
     */
    long getWindowId() {
        return windowId;
    }

    /**
     * @return its place in the pixels of the screens, which may be scaled, or null
     *         if it is not known.
     */
    Rectangle getPixelBounds() {
        VideoWindow current = window;
        return current == null ? null : current.getBounds();
    }

    /**
     * Sets a message shown when there is no video, or null.
     */
    void setMessage(String text) {
        message = text;
        repaint();
    }

    String getMessage() {
        return message;
    }

    /**
     * Sets an icon shown when there is no video, or null.
     */
    void setIcon(Icon icon) {
        this.icon = icon;
        repaint();
    }

    /**
     * @param active
     *            if the player draws the video in it: then nothing is painted here,
     *            as on X11 the player draws in this window itself, not in a child
     *            one.
     */
    void setVideoActive(boolean active) {
        if (videoActive != active) {
            videoActive = active;
            showWindow();
            if (!active) {
                repaint();
            }
        }
    }

    /**
     * Hides the video, whatever the player does, or shows it again. Can be called
     * from any thread.
     */
    void setCovered(boolean value) {
        covered = value;
        showWindow();
        repaint();
        SwingUtilities.invokeLater(() -> setVisible(visible));
    }

    private synchronized void showWindow() {
        VideoWindow current = window;
        if (current != null) {
            current.setVisible(videoActive && !covered);
        }
    }

    @Override
    public void setVisible(boolean value) {
        visible = value;
        super.setVisible(value && !(covered && window == null));
    }

    @Override
    public void update(Graphics g) {
        // Without clearing first, not to flicker
        paint(g);
    }

    @Override
    public void paint(Graphics g) {
        if (videoActive && !covered) {
            return;
        }
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setColor(getBackground());
        g2.fillRect(0, 0, getWidth(), getHeight());
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setColor(getForeground());
        int y = getHeight() / 2;
        if (icon != null) {
            // Twice as big
            Graphics2D gi = (Graphics2D) g2.create();
            gi.translate(getWidth() / 2 - icon.getIconWidth(), y - icon.getIconHeight() * 2);
            gi.scale(2, 2);
            icon.paintIcon(this, gi, 0, 0);
            gi.dispose();
            y += 8;
        }
        if (message != null) {
            g2.setFont(getFont() != null ? getFont().deriveFont(13f) : g2.getFont());
            FontMetrics metrics = g2.getFontMetrics();
            String[] lines = message.split("\n");
            y += (icon != null ? metrics.getAscent() : metrics.getAscent() / 2 - (lines.length - 1) * metrics.getHeight() / 2);
            for (String line : lines) {
                int width = metrics.stringWidth(line);
                g2.drawString(line, Math.max(4, (getWidth() - width) / 2), y);
                y += metrics.getHeight();
            }
        }
        g2.dispose();
    }
}
