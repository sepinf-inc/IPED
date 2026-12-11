package iped.app.ui;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import iped.app.ui.io.FilterStateIO;
import iped.engine.data.IPEDSource;
import iped.utils.IOUtil;

/**
 * In-memory undo/redo snapshots, saved asynchronously beside the case's
 * bookmarks.
 */
final class FilterStateHistory {
    private static final Logger LOGGER = LoggerFactory.getLogger(FilterStateHistory.class);
    private static final int LIMIT = 30;
    private static final Gson GSON = new Gson();

    private final FilterManager manager;
    private final FiltersPanel panel;
    private final JButton backButton;
    private final JButton forwardButton;
    private final File stateFile;
    private final File cookie;
    private final List<String> entries = new ArrayList<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "filter-state-history-writer");
        thread.setDaemon(true);
        return thread;
    });
    private int position = -1;
    private boolean restoring;
    private int batchDepth;
    private String pendingWrite;
    private boolean writeScheduled;
    private boolean closed;

    FilterStateHistory(IPEDSource source, FilterManager manager, FiltersPanel panel,
            JButton backButton, JButton forwardButton) {
        this.manager = manager;
        this.panel = panel;
        this.backButton = backButton;
        this.forwardButton = forwardButton;
        File moduleDir = source.getModuleDir();
        stateFile = new File(moduleDir, "filter-history.json");
        File indexDir = new File(moduleDir, IPEDSource.INDEX_DIR);
        String tempDir = System.getProperty("java.io.basetmpdir");
        if (tempDir == null)
            tempDir = System.getProperty("java.io.tmpdir");
        String caseId = Integer.toHexString(moduleDir.getAbsolutePath().hashCode());
        cookie = new File(tempDir, "filter-history-" + caseId + "-" + indexDir.lastModified() + ".json");
        read();
        updateButtons();
    }

    void recordIfChanged() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::recordIfChanged);
            return;
        }
        if (restoring || manager.isRestoringState() || batchDepth > 0) return;
        try {
            String snapshot = FilterStateIO.snapshotManager(manager, panel);
            if (position >= 0 && snapshot.equals(entries.get(position)))
                return;
            position = append(entries, position, snapshot);
            updateButtons();
            persistAsync();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not capture filter history", e);
        }
    }

    void recordAfterBatch(Runnable action) {
        batchDepth++;
        try {
            action.run();
        } finally {
            batchDepth--;
            if (batchDepth == 0) recordIfChanged();
        }
    }

    static int append(List<String> entries, int position, String snapshot) {
        while (entries.size() > position + 1)
            entries.remove(entries.size() - 1);
        entries.add(snapshot);
        if (entries.size() > LIMIT)
            entries.remove(0);
        return entries.size() - 1;
    }

    void back() {
        restore(position - 1);
    }

    void forward() {
        restore(position + 1);
    }

    private void restore(int target) {
        if (target < 0 || target >= entries.size() || restoring)
            return;
        restoring = true;
        try {
            FilterStateIO.restoreManager(entries.get(target), manager, panel);

            position = target;
            updateButtons();
            persistAsync();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not restore filter history", e);
            JOptionPane.showMessageDialog(panel, e.getMessage(), Messages.get("FiltersPanel.StateError"),
                    JOptionPane.ERROR_MESSAGE);
        } finally {
            restoring = false;
        }
    }

    private void updateButtons() {
        FiltersPanel.updateHistoryButton(backButton, position > 0, "FiltersPanel.HistoryBack");
        FiltersPanel.updateHistoryButton(forwardButton,
                position >= 0 && position < entries.size() - 1,
                "FiltersPanel.HistoryForward");
    }

    private void read() {
        File source = cookie.isFile() && (!stateFile.isFile() || cookie.lastModified() > stateFile.lastModified())
                ? cookie
                : stateFile;
        if (!source.isFile())
            return;
        try {
            JsonObject document = JsonParser.parseString(
                    new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8)).getAsJsonObject();
            if (!"iped-filter-history".equals(document.get("format").getAsString())
                    || document.get("version").getAsInt() != 1)
                throw new IOException("Unsupported filter history");
            JsonArray saved = document.getAsJsonArray("entries");
            for (JsonElement entry : saved)
                entries.add(entry.getAsString());
            int removed = Math.max(0, entries.size() - LIMIT);
            while (entries.size() > LIMIT)
                entries.remove(0);
            position = Math.min(Math.max(document.get("position").getAsInt() - removed, 0), entries.size() - 1);
        } catch (IOException | RuntimeException e) {
            entries.clear();
            position = -1;
            LOGGER.warn("Could not read filter history from {}", source, e);
        }
    }

    private void persistAsync() {
        JsonObject document = new JsonObject();
        document.addProperty("format", "iped-filter-history");
        document.addProperty("version", 1);
        document.addProperty("position", position);
        JsonArray saved = new JsonArray();
        for (String entry : entries)
            saved.add(entry);
        document.add("entries", saved);
        String json = GSON.toJson(document);
        synchronized (this) {
            if (closed)
                return;
            pendingWrite = json;
            if (!writeScheduled) {
                writeScheduled = true;
                writer.execute(this::writePending);
            }
        }
    }

    private void writePending() {
        while (true) {
            String json;
            synchronized (this) {
                json = pendingWrite;
                pendingWrite = null;
                if (json == null) {
                    writeScheduled = false;
                    return;
                }
            }
            File destination = IOUtil.canWrite(stateFile)
                    || (!stateFile.exists() && IOUtil.canCreateFile(stateFile.getParentFile())) ? stateFile : cookie;
            try {
                write(destination.toPath(), json);
            } catch (IOException e) {
                if (!destination.equals(cookie)) {
                    try {
                        write(cookie.toPath(), json);
                        continue;
                    } catch (IOException fallback) {
                        e.addSuppressed(fallback);
                    }
                }
                LOGGER.warn("Could not save filter history", e);
            }
        }
    }

    private static void write(Path destination, String json) throws IOException {
        Path temporary = Files.createTempFile(destination.getParent(), ".filter-history-", ".json");
        try {
            Files.write(temporary, json.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    void close() {
        synchronized (this) {
            closed = true;
        }
        writer.shutdown();
        try {
            if (!writer.awaitTermination(30, TimeUnit.SECONDS)) {
                LOGGER.warn("Timed out while saving filter history");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
