package iped.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class JFXPanelErrorFilterTest {

    private static <T extends Throwable> T withStack(T e, String className, String method) {
        e.setStackTrace(new StackTraceElement[] { new StackTraceElement(className, method, "File.java", 1),
                new StackTraceElement("com.sun.javafx.tk.quantum.EmbeddedScene", "lambda$setPixelScaleFactors$1",
                        "EmbeddedScene.java", 158) });
        return e;
    }

    @Test
    public void testDisposedSceneErrorIsIgnored() {
        assertTrue(JFXPanelErrorFilter.isDisposedSceneError(
                withStack(new NullPointerException(), "com.sun.javafx.tk.quantum.GlassScene", "updateSceneState")));
    }

    @Test
    public void testOtherErrorsAreNotIgnored() {
        // other exception at the same place
        assertFalse(JFXPanelErrorFilter.isDisposedSceneError(
                withStack(new IllegalStateException(), "com.sun.javafx.tk.quantum.GlassScene", "updateSceneState")));
        // same exception elsewhere
        assertFalse(JFXPanelErrorFilter.isDisposedSceneError(
                withStack(new NullPointerException(), "com.sun.javafx.tk.quantum.GlassScene", "sceneChanged")));
        assertFalse(JFXPanelErrorFilter
                .isDisposedSceneError(withStack(new NullPointerException(), "iped.viewers.HtmlViewer", "loadFile")));
        // no stack trace
        NullPointerException noStack = new NullPointerException();
        noStack.setStackTrace(new StackTraceElement[0]);
        assertFalse(JFXPanelErrorFilter.isDisposedSceneError(noStack));
    }

}
