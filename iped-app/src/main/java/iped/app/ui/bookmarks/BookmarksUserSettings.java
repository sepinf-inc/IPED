package iped.app.ui.bookmarks;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.utils.UTF8Properties;

/**
 * Bookmark options of the user, valid for all cases, saved in the user home.
 */
public class BookmarksUserSettings {

    private static final Logger LOGGER = LoggerFactory.getLogger(BookmarksUserSettings.class);

    private static final File file = new File(System.getProperty("user.home") + "/.iped", "BookmarksSettings.txt");

    private static final String SHOW_HIGHLIGHTED_TERMS_PANEL = "ShowHighlightedTermsPanel";

    private static Boolean showHighlightedTermsPanel;

    public static synchronized boolean isShowHighlightedTermsPanel() {
        if (showHighlightedTermsPanel == null) {
            showHighlightedTermsPanel = false;
            if (file.exists()) {
                try {
                    UTF8Properties props = new UTF8Properties();
                    props.load(file);
                    String value = props.getProperty(SHOW_HIGHLIGHTED_TERMS_PANEL);
                    if (value != null) {
                        showHighlightedTermsPanel = Boolean.parseBoolean(value.trim());
                    }
                } catch (Exception e) {
                    LOGGER.warn("Error reading " + file, e);
                }
            }
        }
        return showHighlightedTermsPanel;
    }

    public static synchronized void setShowHighlightedTermsPanel(boolean show) {
        showHighlightedTermsPanel = show;
        try {
            file.getParentFile().mkdirs();
            Files.write(file.toPath(),
                    List.of("# Show the highlighted terms of the selected bookmark below the bookmarks tree",
                            SHOW_HIGHLIGHTED_TERMS_PANEL + " = " + show));
        } catch (Exception e) {
            LOGGER.warn("Error writing " + file, e);
        }
    }
}
