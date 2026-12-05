package iped.utils;

import java.lang.Thread.UncaughtExceptionHandler;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javafx.application.Platform;

/**
 * Ignores an error of JavaFX 25 that is logged when a JFXPanel is removed from
 * its container right after being added, as the docking framework does while
 * it creates the layout: the update of the scene state, scheduled when the
 * panel is added, runs after the scene was disposed and throws a
 * NullPointerException. It is harmless and it was fixed in JavaFX 26
 * (JDK-8255248, JDK-8334593) by skipping that update, which is what happens
 * when the error is ignored here.
 * <p>
 * TODO remove this class when the JavaFX used is 26 or newer, or the fix is
 * backported to JavaFX 25.
 */
public class JFXPanelErrorFilter {

    private static final Logger LOGGER = LoggerFactory.getLogger(JFXPanelErrorFilter.class);

    private static final String ERROR_CLASS = "com.sun.javafx.tk.quantum.GlassScene";
    private static final String ERROR_METHOD = "updateSceneState";

    private static final AtomicBoolean installed = new AtomicBoolean();

    /**
     * Installs the filter in the JavaFX thread, once. Must be called after JavaFX
     * was started, for example by the creation of a JFXPanel.
     */
    public static void install() {
        if (installed.getAndSet(true)) {
            return;
        }
        Platform.runLater(() -> {
            Thread thread = Thread.currentThread();
            UncaughtExceptionHandler previous = thread.getUncaughtExceptionHandler();
            thread.setUncaughtExceptionHandler((t, e) -> {
                if (isDisposedSceneError(e)) {
                    LOGGER.debug("Ignored error of a disposed JavaFX scene: {}", e.toString());
                } else {
                    previous.uncaughtException(t, e);
                }
            });
        });
    }

    static boolean isDisposedSceneError(Throwable e) {
        if (!(e instanceof NullPointerException)) {
            return false;
        }
        StackTraceElement[] stack = e.getStackTrace();
        return stack.length > 0 && ERROR_CLASS.equals(stack[0].getClassName())
                && ERROR_METHOD.equals(stack[0].getMethodName());
    }

}
