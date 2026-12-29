package iped.app.ui;

import java.awt.Component;
import java.awt.ComponentOrientation;
import java.awt.Container;

import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JTextField;

import iped.utils.UiUtil;

/** Apply the case locale after the look and feel has created the file chooser controls. */
public class AppFileChooser extends JFileChooser {
    private static final long serialVersionUID = 1L;

    @Override
    protected JDialog createDialog(Component parent) {
        if (UiUtil.isRightToLeft()) {
            UiUtil.applyOrientation(this);
            keepPathsLeftToRight(this);
        }
        return super.createDialog(parent);
    }

    private static void keepPathsLeftToRight(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JTextField) {
                child.setComponentOrientation(ComponentOrientation.LEFT_TO_RIGHT);
            } else if (child instanceof Container nested) {
                keepPathsLeftToRight(nested);
            }
        }
    }
}
