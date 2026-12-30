package iped.app.ui;

import java.awt.Component;

import javax.swing.JOptionPane;
import javax.swing.UIManager;

/**
 * Questions with localized buttons, always shown in the order "Yes" and "No".
 */
public class ConfirmDialog {

    /**
     * Asks a question with "No" as the default answer.
     *
     * @return true if the user answered "Yes"
     */
    public static boolean yesNo(Component parent, String message, String title) {
        return yesNo(parent, message, title, false);
    }

    /**
     * @param yesIsDefault
     *            which answer is selected when the question is shown
     * @return true if the user answered "Yes"
     */
    public static boolean yesNo(Component parent, String message, String title, boolean yesIsDefault) {
        String yes = Messages.getString("Yes");
        String no = Messages.getString("No");
        // some look and feels show the buttons from the last to the first
        boolean reversed = UIManager.getBoolean("OptionPane.isYesLast");
        Object[] options = reversed ? new Object[] { no, yes } : new Object[] { yes, no };
        int result = JOptionPane.showOptionDialog(parent, message, title, JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE, null, options,
                yesIsDefault ? yes : no);
        return result >= 0 && options[result] == yes;
    }

}
