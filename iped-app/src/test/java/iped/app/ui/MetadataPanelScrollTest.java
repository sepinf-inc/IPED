package iped.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.ComponentOrientation;
import java.awt.Point;

import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;

import org.junit.Test;

import iped.app.metadata.ValueCount;

public class MetadataPanelScrollTest {
    @Test
    public void alignsNewResultsWithoutOverridingManualScroll() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (boolean rtl : new boolean[] { true, false }) {
                JList<ValueCount> list = new JList<>();
                JScrollPane scroll = MetadataPanel.createValueScrollPane(list);
                scroll.applyComponentOrientation(rtl ? ComponentOrientation.RIGHT_TO_LEFT : ComponentOrientation.LEFT_TO_RIGHT);
                JViewport viewport = scroll.getViewport();
                list.setListData(new ValueCount[50]);
                viewport.doLayout();
                scroll.setSize(310, 180);
                layout(scroll);
                int right = list.getWidth() - viewport.getWidth();
                assertTrue(right > 0);
                assertEquals(rtl ? right : 0, viewport.getViewPosition().x);

                viewport.setViewPosition(new Point(320, 36));
                layout(scroll);
                assertEquals(new Point(320, 36), viewport.getViewPosition());

                list.setListData(new ValueCount[60]);
                layout(scroll);
                assertEquals(new Point(rtl ? right : 320, 36), viewport.getViewPosition());
            }
        });
    }

    private static void layout(JScrollPane scroll) {
        scroll.doLayout();
        scroll.getViewport().doLayout();
    }
}
