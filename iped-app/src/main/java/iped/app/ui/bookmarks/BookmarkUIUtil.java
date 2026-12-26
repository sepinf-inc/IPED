package iped.app.ui.bookmarks;

import java.awt.Color;
import java.awt.Insets;

import javax.swing.BorderFactory;
import javax.swing.UIManager;
import javax.swing.text.JTextComponent;

/**
 * Helpers shared by the bookmarks manager and the highlighted terms panel, so
 * both look alike.
 */
public class BookmarkUIUtil {

    private BookmarkUIUtil() {
    }

    /**
     * @return the color of the text of a label, between the colors of the text and
     *         of the background if not enabled, so it is lighter in light themes
     *         and darker in dark ones. It is not a UIResource, which Nimbus would
     *         replace by its own color.
     */
    public static Color getTextColor(boolean enabled) {
        Color fg = UIManager.getColor("Label.foreground");
        if (fg == null) {
            fg = Color.black;
        }
        if (enabled) {
            return new Color(fg.getRGB());
        }
        Color bg = UIManager.getColor("Panel.background");
        if (bg == null) {
            bg = Color.lightGray;
        }
        float w = 0.6f;
        return new Color(Math.round(fg.getRed() * (1 - w) + bg.getRed() * w),
                Math.round(fg.getGreen() * (1 - w) + bg.getGreen() * w),
                Math.round(fg.getBlue() * (1 - w) + bg.getBlue() * w));
    }

    /**
     * Leaves less space above and below the text.
     */
    public static void reduceVerticalInsets(JTextComponent text) {
        Insets insets = text.getInsets();
        text.setBorder(BorderFactory.createEmptyBorder(insets.top / 2, insets.left, insets.bottom / 2, insets.right));
    }
}
