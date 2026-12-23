package iped.app.ui.utils;

import static org.junit.Assert.assertEquals;

import java.awt.Color;
import java.awt.ComponentOrientation;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import javax.swing.Icon;
import javax.swing.SwingUtilities;

import org.junit.Test;

import bibliothek.gui.dock.DefaultDockable;
import bibliothek.gui.dock.action.SelectableDockAction;
import bibliothek.gui.dock.themes.basic.action.BasicSelectableHandler;
import iped.app.ui.controls.CustomButton;
import iped.utils.IconUtil;

public class CCustomCheckBoxTest {

    @Test
    public void timelineClockUsesRedFaceOnlyWhenSelected() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            checkClock(ComponentOrientation.LEFT_TO_RIGHT);
            checkClock(ComponentOrientation.RIGHT_TO_LEFT);
        });
    }

    private void checkClock(ComponentOrientation orientation) {
        String path = "/iped/app/ui/";
        Icon clock = IconUtil.getToolbarIcon("time", path);
        Icon activeClock = IconUtil.getToolbarIcon("timeon", path);
        CCustomCheckBox action = new CCustomCheckBox("Timeline", clock, activeClock) {
            @Override
            protected void changed() {
            }
        };
        DefaultDockable dockable = new DefaultDockable();
        SelectableDockAction check = (SelectableDockAction) action.intern();
        check.bind(dockable);
        BasicSelectableHandler.Check handler = new BasicSelectableHandler.Check(check, dockable);
        CustomButton button = new CustomButton(handler, handler);
        button.applyComponentOrientation(orientation);
        handler.setModel(button.getModel());
        handler.bind();
        try {
            assertRedFace(button, button.getModel().getPaintIcon(), false);
            handler.triggered();
            assertRedFace(button, button.getModel().getPaintIcon(), true);
            assertRedFace(button, action.getSelectedHoverIcon(), true);
            assertRedFace(button, action.getSelectedPressedIcon(), true);
            handler.triggered();
            assertRedFace(button, button.getModel().getPaintIcon(), false);
        } finally {
            handler.unbind();
            check.unbind(dockable);
        }
    }

    private void assertRedFace(CustomButton button, Icon icon, boolean expected) {
        BufferedImage image = new BufferedImage(icon.getIconWidth(), icon.getIconHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            icon.paintIcon(button, g, 0, 0);
        } finally {
            g.dispose();
        }
        // Sample the clock face away from the hands and tick marks.
        Color face = new Color(image.getRGB(image.getWidth() / 3, image.getHeight() / 3));
        assertEquals(expected, face.getRed() > face.getGreen() + 100);
    }
}
