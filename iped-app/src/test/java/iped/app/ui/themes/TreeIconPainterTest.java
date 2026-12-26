package iped.app.ui.themes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.ComponentOrientation;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import javax.swing.JTree;
import javax.swing.Painter;
import javax.swing.SwingUtilities;
import javax.swing.UIDefaults;

import org.junit.Test;

public class TreeIconPainterTest {
    @Test
    public void mirrorsCollapsedNodesAndKeepsExpandedNodesPointingDown() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (boolean rtl : new boolean[] { false, true }) {
                UIDefaults defaults = new UIDefaults();
                defaults.put("Tree.rightChildIndent", 4);
                ThemeManager.fixTreeExpandIcons(defaults, rtl);
                assertEquals(rtl ? 8 : 4, defaults.getInt("Tree.rightChildIndent"));

                JTree tree = new JTree();
                tree.applyComponentOrientation(rtl ? ComponentOrientation.RIGHT_TO_LEFT : ComponentOrientation.LEFT_TO_RIGHT);
                for (String state : new String[] { "Tree[Enabled].", "Tree[Enabled+Selected]." }) {
                    BufferedImage collapsed = paint(defaults, state + "collapsedIconPainter", tree);
                    // The triangle is wider at the base than at the tip.
                    assertTrue(alpha(collapsed, rtl ? 5 : 1, 1) > alpha(collapsed, rtl ? 1 : 5, 1));
                    BufferedImage expanded = paint(defaults, state + "expandedIconPainter", tree);
                    assertTrue(alpha(expanded, 1, 1) > alpha(expanded, 1, 5));
                }
            }
        });
    }

    @SuppressWarnings("unchecked")
    private BufferedImage paint(UIDefaults defaults, String key, JTree tree) {
        Painter<JTree> painter = (Painter<JTree>) defaults.get(key);
        BufferedImage image = new BufferedImage(7, 7, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            painter.paint(g, tree, 7, 7);
        } finally {
            g.dispose();
        }
        return image;
    }

    private int alpha(BufferedImage image, int x, int y) {
        return image.getRGB(x, y) >>> 24;
    }
}
