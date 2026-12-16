package iped.app.ui;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.prefs.Preferences;

import iped.engine.data.IPEDSource;
import iped.utils.IOUtil;

/** Stores recent filter files beside the case's bookmarks, with the same temporary-directory fallback. */
final class RecentFilterFiles {

    private static final int LIMIT = 10;
    private final File stateFile;
    private final File cookie;

    RecentFilterFiles(IPEDSource source) {
        this(source.getModuleDir(), cookieFor(source.getModuleDir()));
    }

    RecentFilterFiles(File moduleDir, File cookie) {
        stateFile = new File(moduleDir, "recent-filters.properties");
        this.cookie = cookie;
    }

    private static File cookieFor(File moduleDir) {
        File indexDir = new File(moduleDir, IPEDSource.INDEX_DIR);
        String tempDir = System.getProperty("java.io.basetmpdir");
        if (tempDir == null) {
            tempDir = System.getProperty("java.io.tmpdir");
        }
        // Include the case path so two indexes with the same timestamp do not share a history.
        String caseId = Integer.toHexString(moduleDir.getAbsolutePath().hashCode());
        return new File(tempDir, "recent-filters-" + caseId + "-" + indexDir.lastModified() + ".properties");
    }

    List<File> get(boolean combinedOnly) throws IOException {
        Properties state = load();
        String prefix = prefix(combinedOnly);
        List<File> files = new ArrayList<>();
        for (int i = 0; i < LIMIT; i++) {
            String path = state.getProperty(prefix + i);
            if (path != null) {
                File file = new File(path);
                if (file.isFile()) {
                    files.add(file);
                }
            }
        }
        return files;
    }

    void remember(File file, boolean combinedOnly) throws IOException {
        Properties state = load();
        List<File> files = new ArrayList<>();
        String prefix = prefix(combinedOnly);
        for (int i = 0; i < LIMIT; i++) {
            String path = state.getProperty(prefix + i);
            if (path != null) {
                File previous = new File(path);
                if (previous.isFile()) {
                    files.add(previous);
                }
            }
        }
        File absoluteFile = file.getAbsoluteFile();
        files.removeIf(previous -> previous.equals(absoluteFile));
        files.add(0, absoluteFile);
        for (int i = 0; i < LIMIT; i++) {
            if (i < files.size()) {
                state.setProperty(prefix + i, files.get(i).getAbsolutePath());
            } else {
                state.remove(prefix + i);
            }
        }
        File destination = IOUtil.canWrite(stateFile)
                || (!stateFile.exists() && IOUtil.canCreateFile(stateFile.getParentFile())) ? stateFile : cookie;
        try {
            save(state, destination);
        } catch (IOException e) {
            if (destination.equals(cookie)) {
                throw e;
            }
            save(state, cookie);
        }
    }

    private Properties load() throws IOException {
        File source = cookie.isFile() && (!stateFile.isFile() || cookie.lastModified() > stateFile.lastModified())
                ? cookie : stateFile;
        Properties state = new Properties();
        if (source.isFile()) {
            try (FileInputStream input = new FileInputStream(source)) {
                state.load(input);
            }
        } else {
            // Entries created by earlier versions remain visible until the next filter is opened.
            Preferences previous = Preferences.userNodeForPackage(FiltersPanel.class);
            for (int i = 0; i < LIMIT; i++) {
                String manager = previous.get("recentManagerFilter." + i, null);
                String combined = previous.get("recentCombinedFilter." + i, null);
                if (manager != null) {
                    state.setProperty("manager." + i, manager);
                }
                if (combined != null) {
                    state.setProperty("combined." + i, combined);
                }
            }
        }
        return state;
    }

    private static void save(Properties state, File destination) throws IOException {
        try (FileOutputStream output = new FileOutputStream(destination)) {
            state.store(output, "Recent IPED filter files");
        }
    }

    private static String prefix(boolean combinedOnly) {
        return combinedOnly ? "combined." : "manager.";
    }
}
