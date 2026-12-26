package iped.viewers.components;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.Objects;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.utils.ImageUtil;

/**
 * Shows the frames of the media player, as big as they fit. They can be
 * enlarged with the mouse wheel and dragged.
 */
class VideoSurface extends JComponent {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(VideoSurface.class);

    private static final double MAX_ZOOM = 16;

    // As in the viewer of images
    private static final int MAX_BLUR_SIZE = 512;
    private static final double BLUR_INTENSITY = 0.02;

    private final Runnable sizeListener;

    // Guarded by it: the image is painted while another thread gives the next one,
    // which then reuses it
    private final Object imageLock = new Object();
    private BufferedImage image;
    // The image with the filters that were set after it was given, or null if there
    // are none, and those it came with
    private BufferedImage filtered;
    private boolean imageGray;
    private boolean imageBlur;
    private boolean gray;
    private boolean blur;

    private String message;
    private MediaIcon icon;
    private double zoom = 1;
    // Point of the image at the center of the component, from 0 to 1
    private double centerX = 0.5;
    private double centerY = 0.5;

    /**
     * @param sizeListener
     *            told when the size wanted for the images may have changed, see
     *            {@link #getWantedSize}.
     */
    VideoSurface(Runnable sizeListener) {
        this.sizeListener = sizeListener;
        setOpaque(true);
        setFocusable(true);
        setBackground(Color.BLACK);
        setForeground(Color.GRAY);
        setPreferredSize(new Dimension(320, 240));
        setMinimumSize(new Dimension(40, 30));
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                sizeListener.run();
            }
        });
        MouseAdapter mouse = new MouseAdapter() {
            private Point last;

            @Override
            public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
                last = SwingUtilities.isLeftMouseButton(e) ? e.getPoint() : null;
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                Rectangle2D area = getImageArea();
                if (last != null && area != null) {
                    centerX -= (e.getX() - last.x) / area.getWidth();
                    centerY -= (e.getY() - last.y) / area.getHeight();
                    last = e.getPoint();
                    limitCenter();
                    repaint();
                }
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                zoom(Math.pow(1.2, -e.getPreciseWheelRotation()), e.getPoint());
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
    }

    /**
     * Shows an image. Can be called from any thread.
     *
     * @param image
     *            or null for none.
     * @return the one shown before, not used anymore.
     */
    BufferedImage setImage(BufferedImage image) {
        BufferedImage old;
        synchronized (imageLock) {
            old = this.image;
            this.image = image;
            filtered = null;
            imageGray = gray;
            imageBlur = blur;
        }
        repaint();
        return old;
    }

    /**
     * Sets the filters that the next images are asked with. The one being shown gets
     * those that it does not have: the next one may take long, or never come, e.g.
     * if the player failed.
     */
    void setFilters(boolean gray, boolean blur) {
        synchronized (imageLock) {
            this.gray = gray;
            this.blur = blur;
            filter(gray && !imageGray, blur && !imageBlur);
        }
        repaint();
    }

    /**
     * Filters the image being shown, whatever it came with: no other one will come,
     * and it may have been made before the filters were set.
     */
    void setLastImage() {
        synchronized (imageLock) {
            imageGray = false;
            imageBlur = false;
            filter(gray, blur);
        }
        repaint();
    }

    private void filter(boolean addGray, boolean addBlur) {
        filtered = null;
        if (image != null && (addGray || addBlur)) {
            try {
                BufferedImage result = addBlur ? ImageUtil.blur(image, MAX_BLUR_SIZE, BLUR_INTENSITY) : image;
                filtered = addGray ? ImageUtil.grayscale(result) : result;
            } catch (RuntimeException | OutOfMemoryError e) {
                // Black: it must not be seen without them
                LOGGER.warn("The frame can't be shown with the filters", e);
                filtered = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
            }
        }
    }

    /**
     * @return a copy of the image shown, or null if there is none.
     */
    BufferedImage copyImage() {
        synchronized (imageLock) {
            if (image == null) {
                return null;
            }
            BufferedImage copy = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = copy.createGraphics();
            g.drawImage(filtered != null ? filtered : image, 0, 0, image.getWidth(), image.getHeight(), null);
            g.dispose();
            return copy;
        }
    }

    /**
     * @return the size of the image shown, or null if there is none.
     */
    Dimension getImageSize() {
        synchronized (imageLock) {
            return image == null ? null : new Dimension(image.getWidth(), image.getHeight());
        }
    }

    /**
     * @param message
     *            shown over the image, or null.
     */
    void setMessage(String message) {
        if (!Objects.equals(message, this.message)) {
            this.message = message;
            repaint();
        }
    }

    /**
     * @param icon
     *            shown big if there is no image, or null.
     */
    void setIcon(MediaIcon icon) {
        this.icon = icon;
        repaint();
    }

    /**
     * Shows the whole image again.
     */
    void resetZoom() {
        if (zoom != 1) {
            zoom = 1;
            sizeListener.run();
        }
        centerX = 0.5;
        centerY = 0.5;
        repaint();
    }

    /**
     * Changes the zoom keeping a point of the image where it is.
     */
    private void zoom(double factor, Point point) {
        Rectangle2D area = getImageArea();
        if (area == null) {
            return;
        }
        double x = (point.x - area.getX()) / area.getWidth();
        double y = (point.y - area.getY()) / area.getHeight();
        double old = zoom;
        zoom = Math.max(1, Math.min(MAX_ZOOM, zoom * factor));
        double ratio = old / zoom;
        centerX = x + (centerX - x) * ratio;
        centerY = y + (centerY - y) * ratio;
        limitCenter();
        sizeListener.run();
        repaint();
    }

    private void limitCenter() {
        double margin = 0.5 / zoom;
        centerX = Math.max(margin, Math.min(1 - margin, centerX));
        centerY = Math.max(margin, Math.min(1 - margin, centerY));
    }

    /**
     * @return where the whole image is painted, part of which may be out of the
     *         component, or null if there is none.
     */
    private Rectangle2D getImageArea() {
        Dimension size = getImageSize();
        if (size == null) {
            return null;
        }
        double scale = Math.min(getWidth() / (double) size.width, getHeight() / (double) size.height) * zoom;
        double width = size.width * scale;
        double height = size.height * scale;
        return new Rectangle2D.Double(getWidth() / 2.0 - centerX * width, getHeight() / 2.0 - centerY * height, width,
                height);
    }

    /**
     * @return the size, in pixels of the screen, that the images should have at
     *         most.
     */
    Dimension getWantedSize() {
        GraphicsConfiguration configuration = getGraphicsConfiguration();
        double scale = configuration == null ? 1 : configuration.getDefaultTransform().getScaleX();
        return new Dimension((int) Math.ceil(getWidth() * scale * zoom), (int) Math.ceil(getHeight() * scale * zoom));
    }

    @Override
    protected void paintComponent(Graphics g) {
        g.setColor(getBackground());
        g.fillRect(0, 0, getWidth(), getHeight());
        Graphics2D g2 = (Graphics2D) g.create();
        Rectangle2D area = getImageArea();
        if (area != null) {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            synchronized (imageLock) {
                if (image != null) {
                    g2.drawImage(filtered != null ? filtered : image, (int) Math.round(area.getX()),
                            (int) Math.round(area.getY()), (int) Math.round(area.getWidth()),
                            (int) Math.round(area.getHeight()), null);
                }
            }
        } else if (icon != null) {
            paintBigIcon(g2);
        }
        if (message != null) {
            paintMessage(g2);
        }
        g2.dispose();
    }

    private void paintBigIcon(Graphics2D g) {
        Graphics2D g2 = (Graphics2D) g.create();
        double scale = Math.min(getWidth(), getHeight()) / 4.0 / MediaIcon.SIZE;
        g2.translate(getWidth() / 2.0, getHeight() / 2.0);
        g2.scale(scale, scale);
        icon.paintIcon(this, g2, -MediaIcon.SIZE / 2, -MediaIcon.SIZE / 2);
        g2.dispose();
    }

    private void paintMessage(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(getFont() != null ? getFont() : new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        FontMetrics metrics = g.getFontMetrics();
        String[] lines = message.split("\n");
        int y = (getHeight() - lines.length * metrics.getHeight()) / 2 + metrics.getAscent();
        for (String line : lines) {
            int width = metrics.stringWidth(line);
            int x = Math.max(4, (getWidth() - width) / 2);
            g.setColor(new Color(0, 0, 0, 160));
            g.fillRect(x - 4, y - metrics.getAscent(), width + 8, metrics.getHeight());
            g.setColor(Color.WHITE);
            g.drawString(line, x, y);
            y += metrics.getHeight();
        }
    }
}
