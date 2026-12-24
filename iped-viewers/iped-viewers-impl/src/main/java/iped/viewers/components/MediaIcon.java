package iped.viewers.components;

import java.awt.BasicStroke;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;

import javax.swing.Icon;

/**
 * Icons of the controls of the media player. They are drawn with the foreground
 * color of the component, so they fit any theme and screen scale.
 */
enum MediaIcon implements Icon {

    PLAY {
        @Override
        void draw(Graphics2D g) {
            fill(g, 4, 2, 14, 8, 4, 14);
        }
    },
    PAUSE {
        @Override
        void draw(Graphics2D g) {
            g.fill(new Rectangle2D.Double(3, 2, 4, 12));
            g.fill(new Rectangle2D.Double(9, 2, 4, 12));
        }
    },
    STOP {
        @Override
        void draw(Graphics2D g) {
            g.fill(new Rectangle2D.Double(3, 3, 10, 10));
        }
    },
    PREVIOUS_FRAME {
        @Override
        void draw(Graphics2D g) {
            fill(g, 10, 3, 3, 8, 10, 13);
            g.fill(new Rectangle2D.Double(11, 3, 2, 10));
        }
    },
    NEXT_FRAME {
        @Override
        void draw(Graphics2D g) {
            fill(g, 6, 3, 13, 8, 6, 13);
            g.fill(new Rectangle2D.Double(3, 3, 2, 10));
        }
    },
    WARNING {
        @Override
        void draw(Graphics2D g) {
            line(g, 8, 2, 14.5, 13.5);
            line(g, 14.5, 13.5, 1.5, 13.5);
            line(g, 1.5, 13.5, 8, 2);
            line(g, 8, 6.5, 8, 9);
            line(g, 8, 11.5, 8, 11.5);
        }
    },
    VOLUME {
        @Override
        void draw(Graphics2D g) {
            drawSpeaker(g);
            g.draw(new Arc2D.Double(6, 5, 6, 6, -50, 100, Arc2D.OPEN));
            g.draw(new Arc2D.Double(3, 2, 12, 12, -50, 100, Arc2D.OPEN));
        }
    },
    MUTED {
        @Override
        void draw(Graphics2D g) {
            drawSpeaker(g);
            line(g, 10.5, 6, 14.5, 10);
            line(g, 14.5, 6, 10.5, 10);
        }
    },
    FULL_SCREEN {
        @Override
        void draw(Graphics2D g) {
            line(g, 2, 6, 2, 2, 6, 2);
            line(g, 10, 2, 14, 2, 14, 6);
            line(g, 14, 10, 14, 14, 10, 14);
            line(g, 6, 14, 2, 14, 2, 10);
        }
    },
    EXIT_FULL_SCREEN {
        @Override
        void draw(Graphics2D g) {
            line(g, 6, 2, 6, 6, 2, 6);
            line(g, 14, 6, 10, 6, 10, 2);
            line(g, 10, 14, 10, 10, 14, 10);
            line(g, 2, 10, 6, 10, 6, 14);
        }
    },
    MENU {
        @Override
        void draw(Graphics2D g) {
            line(g, 3, 4, 13, 4);
            line(g, 3, 8, 13, 8);
            line(g, 3, 12, 13, 12);
        }
    };

    static final int SIZE = 16;

    abstract void draw(Graphics2D g);

    private static Path2D path(double... points) {
        Path2D path = new Path2D.Double();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) {
            path.lineTo(points[i], points[i + 1]);
        }
        return path;
    }

    private static void line(Graphics2D g, double... points) {
        g.draw(path(points));
    }

    private static void fill(Graphics2D g, double... points) {
        Path2D path = path(points);
        path.closePath();
        g.fill(path);
    }

    private static void drawSpeaker(Graphics2D g) {
        fill(g, 1, 6, 4, 6, 8, 2, 8, 14, 4, 10, 1, 10);
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g2.setColor(c.isEnabled() ? c.getForeground() : MediaPlayerPanel.mixWithBackground(c, 0.35));
        g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.translate(x, y);
        draw(g2);
        g2.dispose();
    }

    @Override
    public int getIconWidth() {
        return SIZE;
    }

    @Override
    public int getIconHeight() {
        return SIZE;
    }
}
