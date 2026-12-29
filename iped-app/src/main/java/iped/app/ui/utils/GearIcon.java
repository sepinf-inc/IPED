package iped.app.ui.utils;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;

import javax.swing.Icon;

import iped.app.ui.IconManager;

/**
 * A gray gear with a black outline and a soft light border, that is almost not
 * seen in light themes, but makes the outline visible in dark ones. It is drawn
 * as a shape, so it is sharp in any scale. It is designed in a 16x16 grid and
 * scaled to the size of the icons of the tables.
 */
public class GearIcon implements Icon {

    private static final Color fillColor = new Color(160, 160, 160);
    private static final Color outlineColor = Color.black;
    private static final Color borderColor = new Color(225, 225, 225, 170);
    private static final Stroke outlineStroke = new BasicStroke(1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final Stroke borderStroke = new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final int numTeeth = 8;
    private static final Area gear = createGear();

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
            g2.setColor(borderColor);
            g2.setStroke(borderStroke);
            g2.draw(gear);
            g2.setColor(fillColor);
            g2.fill(gear);
            g2.setColor(outlineColor);
            g2.setStroke(outlineStroke);
            g2.draw(gear);
        } finally {
            g2.dispose();
        }
    }

    private static Area createGear() {
        Area area = new Area(new Ellipse2D.Double(3.2, 3.2, 9.6, 9.6));
        Path2D tooth = new Path2D.Double();
        tooth.moveTo(6.4, 4.5);
        tooth.lineTo(6.9, 1.3);
        tooth.lineTo(9.1, 1.3);
        tooth.lineTo(9.6, 4.5);
        tooth.closePath();
        for (int i = 0; i < numTeeth; i++) {
            area.add(new Area(AffineTransform.getRotateInstance(2 * Math.PI * i / numTeeth, 8, 8).createTransformedShape(tooth)));
        }
        area.subtract(new Area(new Ellipse2D.Double(5.9, 5.9, 4.2, 4.2)));
        return area;
    }
}
