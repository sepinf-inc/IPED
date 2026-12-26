package iped.app.ui.bookmarks;

import java.awt.Component;
import java.awt.ComponentOrientation;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

import javax.swing.JSplitPane;
import javax.swing.border.Border;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import javax.swing.plaf.basic.BasicSplitPaneUI;

/**
 * A vertical split pane whose divider is a thin line with a small grip. The
 * bottom component keeps its height when the split pane is resized.
 */
public class DividerSplitPane extends JSplitPane {

    private static final long serialVersionUID = 1L;

    public static final int DIVIDER_SIZE = 9;

    public DividerSplitPane(Component top, Component bottom) {
        super(VERTICAL_SPLIT, true, top, bottom);
        setResizeWeight(1);
        setBorder(null);
    }

    /**
     * Swing swaps the components of a right-to-left split pane, even if it is a
     * vertical one. Only the orientation of the components must change.
     */
    @Override
    public void setComponentOrientation(ComponentOrientation o) {
        super.setComponentOrientation(ComponentOrientation.LEFT_TO_RIGHT);
    }

    @Override
    public void updateUI() {
        setUI(new BasicSplitPaneUI() {
            @Override
            public BasicSplitPaneDivider createDefaultDivider() {
                return new BasicSplitPaneDivider(this) {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public void setBorder(Border border) {
                    }

                    @Override
                    public void paint(Graphics g) {
                        Graphics2D g2 = (Graphics2D) g.create();
                        try {
                            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                            int w = getWidth(), h = getHeight(), y = h / 2;
                            g2.setColor(BookmarkUIUtil.getTextColor(false));
                            g2.drawLine(0, y, w, y);
                            int gw = 20, gh = Math.min(4, h - 2);
                            int gx = (w - gw) / 2, gy = (h - gh) / 2;
                            g2.setColor(getBackground());
                            g2.fillRoundRect(gx, gy, gw, gh, 3, 3);
                            g2.setColor(BookmarkUIUtil.getTextColor(false));
                            g2.drawRoundRect(gx, gy, gw, gh, 3, 3);
                        } finally {
                            g2.dispose();
                        }
                    }
                };
            }
        });
        if (getDividerSize() > 0) {
            setDividerSize(DIVIDER_SIZE);
        }
        setBorder(null);
    }
}
