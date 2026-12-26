package iped.app.ui.bookmarks;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

import javax.swing.Icon;
import javax.swing.UIManager;

import iped.app.ui.IconManager;

/**
 * Icons of the buttons of the bookmarks manager, drawn as shapes, so they are
 * sharp in any scale. They are designed in a 16x16 grid and scaled to the size
 * of the icons of the tables.
 */
public class BookmarkManagerIcon implements Icon {

    public enum Type {
        ADD, REMOVE, DELETE, NEW, SAVE, ADD_SEARCH
    }

    private static final Color green = new Color(88, 160, 92);
    private static final Color red = new Color(214, 96, 88);
    private static final Color blue = new Color(60, 120, 150);

    private final Type type;

    public BookmarkManagerIcon(Type type) {
        this.type = type;
    }

    @Override
    public int getIconWidth() {
        return IconManager.getIconSize() - 2;
    }

    @Override
    public int getIconHeight() {
        return getIconWidth();
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.translate(x, y);
            double scale = getIconWidth() / 16.0;
            g2.scale(scale, scale);
            Color fg = UIManager.getColor("Label.foreground");
            if (fg == null) {
                fg = Color.darkGray;
            }
            fg = new Color(fg.getRed(), fg.getGreen(), fg.getBlue(), 190);
            switch (type) {
                case ADD:
                    paintSign(g2, green, true);
                    break;
                case REMOVE:
                    paintSign(g2, red, false);
                    break;
                case DELETE:
                    paintTrash(g2, fg);
                    break;
                case NEW:
                    paintBookmark(g2);
                    break;
                case SAVE:
                    paintDisk(g2);
                    break;
                case ADD_SEARCH:
                    paintAddSearch(g2, fg);
                    break;
            }
        } finally {
            g2.dispose();
        }
    }

    private static void paintSign(Graphics2D g2, Color color, boolean plus) {
        g2.setColor(color);
        g2.fill(new Ellipse2D.Double(1, 1, 14, 14));
        g2.setColor(Color.white);
        g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.draw(new Line2D.Double(4.8, 8, 11.2, 8));
        if (plus) {
            g2.draw(new Line2D.Double(8, 4.8, 8, 11.2));
        }
    }

    private static void paintTrash(Graphics2D g2, Color color) {
        g2.setColor(color);
        g2.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        // lid and handle
        g2.draw(new Line2D.Double(2.5, 4, 13.5, 4));
        Path2D handle = new Path2D.Double();
        handle.moveTo(6, 4);
        handle.lineTo(6.5, 2);
        handle.lineTo(9.5, 2);
        handle.lineTo(10, 4);
        g2.draw(handle);
        // body
        Path2D body = new Path2D.Double();
        body.moveTo(4, 6);
        body.lineTo(4.8, 14.2);
        body.lineTo(11.2, 14.2);
        body.lineTo(12, 6);
        g2.draw(body);
        g2.draw(new Line2D.Double(6.6, 7.8, 6.8, 12.2));
        g2.draw(new Line2D.Double(9.4, 7.8, 9.2, 12.2));
    }

    /**
     * The shape of the icon of the bookmarks in the tree.
     */
    private static void paintBookmark(Graphics2D g2) {
        Path2D shape = new Path2D.Double();
        shape.moveTo(1.5, 1.5);
        shape.lineTo(14.5, 1.5);
        shape.lineTo(14.5, 8.5);
        shape.curveTo(14.5, 11.5, 11, 13.5, 8, 14.8);
        shape.curveTo(5, 13.5, 1.5, 11.5, 1.5, 8.5);
        shape.closePath();
        g2.setColor(blue);
        g2.fill(shape);
        g2.setColor(Color.white);
        g2.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D inner = new Path2D.Double();
        inner.moveTo(4.3, 4);
        inner.lineTo(11.7, 4);
        inner.lineTo(11.7, 8.3);
        inner.curveTo(11.7, 10, 9.6, 11.2, 8, 12.1);
        inner.curveTo(6.4, 11.2, 4.3, 10, 4.3, 8.3);
        inner.closePath();
        g2.draw(inner);
    }

    private static void paintDisk(Graphics2D g2) {
        Path2D disk = new Path2D.Double();
        disk.moveTo(1.5, 1.5);
        disk.lineTo(12, 1.5);
        disk.lineTo(14.5, 4);
        disk.lineTo(14.5, 14.5);
        disk.lineTo(1.5, 14.5);
        disk.closePath();
        g2.setColor(blue);
        g2.fill(disk);
        g2.setColor(Color.white);
        // label and shutter
        g2.fill(new RoundRectangle2D.Double(4, 8.5, 8, 4.5, 1, 1));
        g2.fill(new RoundRectangle2D.Double(4.5, 1.5, 6.5, 4, 1, 1));
        g2.setColor(blue);
        g2.fill(new RoundRectangle2D.Double(8.5, 2.3, 1.6, 2.6, 0.5, 0.5));
    }

    private static void paintAddSearch(Graphics2D g2, Color color) {
        g2.setColor(color);
        g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.draw(new Ellipse2D.Double(1.5, 1.5, 9.5, 9.5));
        g2.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.draw(new Line2D.Double(10.2, 10.2, 14.2, 14.2));
        g2.setColor(green);
        g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.draw(new Line2D.Double(3.8, 6.25, 8.7, 6.25));
        g2.draw(new Line2D.Double(6.25, 3.8, 6.25, 8.7));
    }
}
