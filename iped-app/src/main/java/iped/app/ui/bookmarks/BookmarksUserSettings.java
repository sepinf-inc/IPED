package iped.app.ui.bookmarks;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.utils.UTF8Properties;

/**
 * Bookmark options of the user, valid for all cases, saved in the user home.
 * All options are disabled by default.
 */
public class BookmarksUserSettings {

    private static final Logger LOGGER = LoggerFactory.getLogger(BookmarksUserSettings.class);

    private static final File file = new File(System.getProperty("user.home") + "/.iped", "BookmarksSettings.txt");

    private static final String ADD_SEARCH_TO_HIGHLIGHTED_TERMS = "AddSearchToHighlightedTerms";

    private static final String SHOW_HIGHLIGHTED_TERMS_PANEL = "ShowHighlightedTermsPanel";

    // options and their comments, in the order they are saved
    private static final String[][] options = {
            { ADD_SEARCH_TO_HIGHLIGHTED_TERMS,
                    "Add the current search to the highlighted terms of bookmarks when items are added to them" },
            { SHOW_HIGHLIGHTED_TERMS_PANEL,
                    "Show the highlighted terms of the selected bookmark below the bookmarks tree" } };

    private static UTF8Properties props;

    public static boolean isAddSearchToHighlightedTerms() {
        return get(ADD_SEARCH_TO_HIGHLIGHTED_TERMS);
    }

    public static void setAddSearchToHighlightedTerms(boolean value) {
        set(ADD_SEARCH_TO_HIGHLIGHTED_TERMS, value);
    }

    public static boolean isShowHighlightedTermsPanel() {
        return get(SHOW_HIGHLIGHTED_TERMS_PANEL);
    }

    public static void setShowHighlightedTermsPanel(boolean value) {
        set(SHOW_HIGHLIGHTED_TERMS_PANEL, value);
    }

    private static synchronized boolean get(String key) {
        return Boolean.parseBoolean(getProps().getProperty(key, "false").trim());
    }

    private static synchronized void set(String key, boolean value) {
        getProps().setProperty(key, Boolean.toString(value));
        try {
            List<String> lines = new ArrayList<>();
            for (String[] option : options) {
                lines.add("# " + option[1]);
                lines.add(option[0] + " = " + props.getProperty(option[0], "false").trim());
            }
            file.getParentFile().mkdirs();
            Files.write(file.toPath(), lines);
        } catch (Exception e) {
            LOGGER.warn("Error writing " + file, e);
        }
    }

    private static UTF8Properties getProps() {
        if (props == null) {
            props = new UTF8Properties();
            if (file.exists()) {
                try {
                    props.load(file);
                } catch (Exception e) {
                    LOGGER.warn("Error reading " + file, e);
                }
            }
        }
        return props;
    }
}
