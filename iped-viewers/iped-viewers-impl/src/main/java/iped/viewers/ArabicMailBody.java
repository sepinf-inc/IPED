package iped.viewers;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.slf4j.LoggerFactory;

import iped.localization.LocaleResolver;
import iped.utils.UiUtil;
import javafx.scene.web.WebEngine;
import netscape.javascript.JSObject;

final class ArabicMailBody {
    private ArabicMailBody() {
    }

    static String startTag() {
        // JavaFX WebKit overlays the vertical scrollbar without reducing the document width.
        String gutter = UiUtil.isRightToLeft() ? "padding-right:18px;" : "";
        return "<body style=\"background-color:white;text-align:left;font-family:arial;color:black;font-size:14px;margin:0px;"
                + gutter + "\">";
    }

    static boolean enabled() {
        // Arabic text in the message needs shaping even when the UI is left-to-right.
        return !UiUtil.isRightToLeft() || "ar".equals(LocaleResolver.getLocale().getLanguage());
    }

    static Runnable decorate(WebEngine engine) {
        if (!enabled()) {
            return null;
        }
        try (InputStream script = ArabicMailBody.class.getResourceAsStream("ArabicMailBody.js")) {
            if (script == null) {
                throw new IOException("Missing ArabicMailBody.js");
            }
            String source = new String(script.readAllBytes(), StandardCharsets.UTF_8);
            if (engine.executeScript(source) instanceof JSObject decoration) {
                return () -> decoration.call("restore");
            }
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(ArabicMailBody.class).warn("Could not shape Arabic mail text", e);
        }
        return null;
    }
}
