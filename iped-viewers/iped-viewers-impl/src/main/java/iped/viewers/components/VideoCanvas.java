package iped.viewers.components;

import java.awt.Canvas;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

import javax.swing.Icon;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.jna.Native;

/**
 * Where the video is drawn by the player, an external process: a native
 * component, whose window is given to the player. Its window is replaced when
 * it is moved to another one, e.g. by the docking of the viewers. Shows a
 * message or an icon while there is no video.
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
    }

    private final Listener listener;
    private volatile long windowId;
    private String message;
    private Icon icon;
    // If the player draws the video in it
    private volatile boolean videoActive;

    VideoCanvas(Listener listener) {
        this.listener = listener;
        setBackground(Color.BLACK);
        setForeground(new Color(0xD0D0D0));
        // The keys are taken by the panel
        setFocusable(false);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        try {
            windowId = Native.getComponentID(this);
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            LOGGER.warn("Window of the video not found", e);
            windowId = 0;
        }
        if (windowId != 0) {
            listener.windowCreated();
        }
    }

    @Override
    public void removeNotify() {
        if (windowId != 0) {
            windowId = 0;
            listener.windowDestroyed();
        }
        super.removeNotify();
    }

    /**
     * @return the id of its native window, 0 if there is none now. Can be called
     *         from any thread.
     */
    long getWindowId() {
        return windowId;
    }

    /**
     * Sets a message shown when there is no video, or null.
     */
    void setMessage(String text) {
        message = text;
        repaint();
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
            if (!active) {
                repaint();
            }
        }
    }

    @Override
    public void update(Graphics g) {
        // Without clearing first, not to flicker
        paint(g);
    }

    @Override
    public void paint(Graphics g) {
        if (videoActive) {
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
