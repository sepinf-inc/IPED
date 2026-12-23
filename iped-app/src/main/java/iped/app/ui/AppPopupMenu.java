package iped.app.ui;

import java.awt.Component;

import javax.swing.JPopupMenu;

import iped.utils.UiUtil;

/** Popups live outside the invoker's component hierarchy and may rebuild their items on each show. */
public class AppPopupMenu extends JPopupMenu {
    private static final long serialVersionUID = 1L;

    public AppPopupMenu() {
    }

    public AppPopupMenu(String label) {
        super(label);
    }

    @Override
    public void show(Component invoker, int x, int y) {
        UiUtil.applyOrientation(this);
        super.show(invoker, x, y);
    }
}
