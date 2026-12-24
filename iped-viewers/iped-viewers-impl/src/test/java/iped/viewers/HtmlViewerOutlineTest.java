package iped.viewers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import iped.utils.RtlPath;
import iped.utils.UiUtil;
import iped.utils.WebViewText;
import javafx.application.Platform;
import javafx.concurrent.Worker;

public class HtmlViewerOutlineTest {
    @Test
    public void highlightsVisibleNameAndPathWithoutChangingCopyableText() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        String name = "عقد-Report.pdf";
        String html = "<html dir=rtl><body>" + WebViewText.render(UiUtil.formatFileName(name, false), name)
                + new RtlPath(List.of("data", "/", name)).html() + "</body></html>";
        HtmlViewer viewer = new HtmlViewer();
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Platform.runLater(() -> {
            viewer.webEngine.getLoadWorker().stateProperty().addListener((o, previous, state) -> {
                if (state == Worker.State.SUCCEEDED) {
                    loaded.complete(null);
                }
            });
            viewer.webEngine.loadContent(html);
        });
        loaded.get(30, TimeUnit.SECONDS);
        String text = "document.body.textContent";
        Object original = js(viewer, text);
        String outlines = "document.querySelectorAll('svg path[id^=outline-]').length";
        for (String term : List.of("عقد", "report", "pdf", "")) {
            CompletableFuture<Integer> count = new CompletableFuture<>();
            viewer.searchInViewer(term, (current, total) -> count.complete(total));
            int expected = term.isEmpty() ? 0 : 2;
            assertEquals(expected, count.get(30, TimeUnit.SECONDS).intValue());
            assertEquals(expected, js(viewer, outlines));
            assertEquals(original, js(viewer, text));
            if (expected > 0) {
                viewer.scrollToNextHit(true);
                assertEquals("#F79131", js(viewer, "document.getElementById('outline-ipedHit-1').getAttribute('fill')"));
            }
        }
    }

    private Object js(HtmlViewer viewer, String script) throws Exception {
        FutureTask<Object> result = new FutureTask<>(() -> viewer.webEngine.executeScript(script));
        Platform.runLater(result);
        return result.get(30, TimeUnit.SECONDS);
    }
}