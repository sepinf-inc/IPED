package iped.app.ui.viewers;

import static org.junit.Assert.assertTrue;

import java.awt.ComponentOrientation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;

import javax.swing.JEditorPane;
import javax.swing.SwingUtilities;

import org.junit.Test;

public class RtlHelpViewerTest {
    @Test
    public void rangesReadLeftToRightAndCopyWithTheFieldFirst() throws Exception {
        Path root = Files.isDirectory(Path.of("iped-app")) ? Path.of("iped-app") : Path.of("");
        String html = Files.readString(root.resolve("resources/root/help/Help_ar.htm"));
        FutureTask<Void> check = new FutureTask<>(() -> {
            JEditorPane pane = new JEditorPane("text/html", "");
            pane.setComponentOrientation(ComponentOrientation.RIGHT_TO_LEFT);
            pane.setText(RtlHelpViewer.forSwing(html));
            pane.setSize(760, 10000);
            String text = pane.getDocument().getText(0, pane.getDocument().getLength());
            for (String query : new String[] { "الحجم:[5000 TO *]", "الحجم:{1000 TO 5000}",
                    "عرض\\ الصورة:[1 TO 5000]", "تاريخ\\ التعديل:[2015-01-31 TO 2015-03-31T12\\:59\\:59Z]" }) {
                assertTrue(query, RtlHelpViewer.plainQuery(text).contains(query));
                String range = query.substring(query.indexOf(':') + 1);
                int start = text.indexOf(range);
                int to = start + range.indexOf("TO");
                int colon = text.lastIndexOf(':', start);
                assertTrue(query, pane.modelToView2D(start + 1).getX() < pane.modelToView2D(to).getX());
                assertTrue(query, pane.modelToView2D(to).getX() < pane.modelToView2D(to + 3).getX());
                assertTrue(query, pane.modelToView2D(to + 3).getX() < pane.modelToView2D(colon).getX());
            }
            return null;
        });
        SwingUtilities.invokeAndWait(check);
        check.get();
    }
}
