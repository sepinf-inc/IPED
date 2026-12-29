package iped.app.ui.bookmarks;

import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;

/**
 * The colors to choose for a bookmark, shown below a button, over the window on
 * its left.
 */
public class BookmarkColorPopup {

    /**
     * @param invoker
     *            the button that shows the colors
     * @param current
     *            the color of the bookmark, checked in the colors
     * @param onSelect
     *            receives the color chosen
     */
    public static void show(Component invoker, Color current, Consumer<Color> onSelect) {
        if (current == null) {
            current = BookmarkStandardColors.defaultColor;
        }
        JPopupMenu popup = new JPopupMenu();
        JPanel colorGrid = new JPanel(new GridLayout(BookmarkStandardColors.numStandardColors / 9, 10, 2, 2));
        colorGrid.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        int numColors = BookmarkStandardColors.colors.length + 1;
        int x = 0;
        int y = 0;
        boolean seen = false;
        for (int i = 0; i < numColors; i++) {
            // 9 columns of standard colors and a last one with the grays
            int idx = x < 9 ? x + y * 9 : BookmarkStandardColors.numStandardColors + y;
            Color color = idx < BookmarkStandardColors.colors.length ? BookmarkStandardColors.colors[idx] : null;
            boolean checked = false;
            if (color == null) {
                if (seen) {
                    break;
                }
                // the current color is not a standard one
                color = current;
                checked = true;
            } else if (color.equals(current)) {
                checked = true;
                seen = true;
            }
            Color buttonColor = color;
            JButton but = new JButton(BookmarkIcon.getIcon(color, checked));
            but.setFocusPainted(false);
            but.setBorder(null);
            but.setContentAreaFilled(false);
            but.addActionListener(e -> {
                popup.setVisible(false);
                onSelect.accept(buttonColor);
            });
            colorGrid.add(but);
            if (++x == 10) {
                x = 0;
                y++;
            }
        }
        popup.add(colorGrid);
        Dimension size = popup.getPreferredSize();
        popup.show(invoker, invoker.getWidth() - size.width, invoker.getHeight());
    }
}
