package iped.app.ui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.text.NumberFormat;
import java.util.ArrayDeque;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import javax.swing.WindowConstants;

import iped.localization.LocaleResolver;
import iped.utils.UiUtil;

/**
 * Progress window of a copy of many files, with a bar for the whole copy and
 * another one for the file being copied.
 *
 * The thread that copies the files reports its progress with
 * {@link #startFile(String, long)}, {@link #setFileCopied(long)} and
 * {@link #endFile()}, which only store values. The window reads them with a
 * timer, instead of receiving an event for each file: thousands of small files
 * per second would flood the event queue.
 */
public class CopyProgressDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private static final int BAR_MAX = 1000;
    private static final int WIDTH = 440;
    // a longer destination is truncated
    private static final int MAX_DESTINATION_WIDTH = 560;
    private static final String[] SIZE_UNITS = { "KB", "MB", "GB", "TB" };

    private static final int REFRESH_MILLIS = 30;

    // The texts change slower than the bars, to be readable while small files are copied.
    private static final long TEXT_REFRESH_NANOS = 200_000_000L;

    // The bar of the file only moves for files that take longer than this, otherwise
    // it would keep jumping while files that take an instant are copied.
    private static final long SLOW_FILE_NANOS = 300_000_000L;

    // The progress is received in steps, so the bars follow it through a filter with
    // this time constant, sliding instead of jumping.
    private static final double BAR_SMOOTH_SECONDS = 0.4;

    // The remaining time is estimated from the bytes copied in the last seconds, after the first ones.
    private static final long SPEED_SAMPLE_NANOS = 1_000_000_000L;
    private static final long SPEED_WINDOW_NANOS = 12_000_000_000L;
    private static final long MIN_SPEED_WINDOW_NANOS = 1_000_000_000L;
    private static final long MIN_REMAINING_WINDOW_NANOS = 4_000_000_000L;

    private final String cancelQuestion;
    private final Runnable onCancel;
    private final String copyingText, ofText;
    private final JLabel destinationFileLabel = new JLabel(" ");
    private final JLabel destinationFolderLabel = new JLabel(" ");
    private final JPanel destinationFilePanel, destinationFolderPanel;
    private final JLabel totalLabel = new JLabel(" ");
    private final JLabel totalSizeLabel = new JLabel(" ", SwingConstants.RIGHT);
    private final JProgressBar totalBar = new JProgressBar(0, BAR_MAX);
    private final JLabel speedLabel = new JLabel(" ");
    private final JLabel remainingLabel = new JLabel(" ", SwingConstants.RIGHT);
    private final JLabel fileLabel = new JLabel(" ");
    private final JLabel fileSizeLabel = new JLabel(" ", SwingConstants.RIGHT);
    private final JProgressBar fileBar = new JProgressBar(0, BAR_MAX);
    private final JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
    private final Timer timer = new Timer(REFRESH_MILLIS, e -> refresh());

    // written by the thread that copies the files
    private volatile int numFiles;
    private volatile long totalSize = -1;
    private volatile long bytesDone;
    private volatile int filesDone;
    private volatile String fileName;
    private volatile long fileSize;
    private volatile long fileCopied;
    private volatile long fileStartNanos;

    // used only in the event dispatch thread
    private final SmoothValue totalShown = new SmoothValue(), fileShown = new SmoothValue();
    private long shownFileStartNanos;
    private long lastRefreshNanos, lastTextNanos;
    private long pauseStartNanos;

    // the copy waits while the user is asked to confirm the cancel
    private final Object pauseLock = new Object();
    private volatile boolean paused;
    private volatile long pausedNanos;
    // time and total bytes copied, one for each second
    private final ArrayDeque<long[]> speedSamples = new ArrayDeque<>();

    /**
     * @param title
     *            localized title of the window
     * @param copyingText
     *            localized "Copying", shown as "Copying 3 of 10"
     * @param ofText
     *            localized "of"
     * @param cancelQuestion
     *            localized question asked when the user cancels or closes the
     *            window, with the copy paused while it is shown
     * @param onCancel
     *            called when the user confirms the cancel
     */
    public CopyProgressDialog(Frame owner, String title, int numFiles, String copyingText, String ofText, String cancelQuestion,
            Runnable onCancel) {
        super(owner, title, false);
        this.numFiles = numFiles;
        this.copyingText = copyingText;
        this.ofText = ofText;
        this.cancelQuestion = cancelQuestion;
        this.onCancel = onCancel;

        JButton cancelButton = new JButton(Messages.getString("Cancel"));
        cancelButton.addActionListener(e -> askToCancel());
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                askToCancel();
            }
        });

        // a long file name must not change the size of the window: it is truncated by the label
        fileLabel.setMinimumSize(new Dimension(0, fileLabel.getPreferredSize().height));
        fileLabel.setPreferredSize(fileLabel.getMinimumSize());

        destinationFileLabel.setFont(destinationFileLabel.getFont().deriveFont(Font.BOLD));
        destinationFilePanel = createDestinationRow(Messages.getString("CopyProgressDialog.DestinationFile"), destinationFileLabel);
        destinationFolderPanel = createDestinationRow(Messages.getString("CopyProgressDialog.DestinationFolder"), destinationFolderLabel);

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(12, 14, 8, 14));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = 0;
        c.gridwidth = 2;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, 0, 4, 0);
        panel.add(destinationFilePanel, c);
        c.gridy = 1;
        c.insets = new Insets(0, 0, 16, 0);
        panel.add(destinationFolderPanel, c);

        c.gridy = 2;
        c.gridwidth = 1;
        c.insets = new Insets(0, 0, 4, 10);
        panel.add(totalLabel, c);
        c.gridx = 1;
        c.weightx = 0;
        c.insets = new Insets(0, 0, 4, 0);
        panel.add(totalSizeLabel, c);

        c.gridx = 0;
        c.gridy = 3;
        c.gridwidth = 2;
        c.weightx = 1;
        // the speed and the remaining time are close to the bar of the total, to which they belong
        c.insets = new Insets(0, 0, 2, 0);
        panel.add(totalBar, c);

        c.gridwidth = 1;
        c.gridy = 4;
        c.insets = new Insets(0, 0, 24, 10);
        panel.add(speedLabel, c);
        c.gridx = 1;
        c.weightx = 0;
        c.insets = new Insets(0, 0, 24, 0);
        panel.add(remainingLabel, c);

        c.gridx = 0;
        c.gridy = 5;
        c.weightx = 1;
        c.insets = new Insets(0, 0, 4, 10);
        panel.add(fileLabel, c);
        c.gridx = 1;
        c.weightx = 0;
        c.insets = new Insets(0, 0, 4, 0);
        panel.add(fileSizeLabel, c);

        c.gridx = 0;
        c.gridy = 6;
        c.gridwidth = 2;
        c.weightx = 1;
        c.insets = new Insets(0, 0, 10, 0);
        panel.add(fileBar, c);

        buttonPanel.add(cancelButton);
        c.gridy = 7;
        c.insets = new Insets(0, 0, 0, 0);
        panel.add(buttonPanel, c);

        setContentPane(panel);
        setResizable(false);
        fitToContents();
    }

    private static JPanel createDestinationRow(String title, JLabel value) {
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.add(new JLabel(title + ":"), BorderLayout.WEST);
        row.add(value, BorderLayout.CENTER);
        row.setVisible(false);
        return row;
    }

    private static void setDestinationText(JPanel row, JLabel label, String text) {
        label.setPreferredSize(null);
        label.setText(text);
        label.setToolTipText(text);
        Dimension size = label.getPreferredSize();
        label.setMinimumSize(new Dimension(0, size.height));
        label.setPreferredSize(new Dimension(Math.min(size.width, MAX_DESTINATION_WIDTH), size.height));
        row.setVisible(true);
    }

    private void fitToContents() {
        UiUtil.applyOrientation(this);
        pack();
        setSize(Math.max(WIDTH, getWidth()), getHeight());
        setLocationRelativeTo(getOwner());
    }

    /**
     * Shows where the files are copied to. Must be called in the event dispatch
     * thread, before the window is shown.
     *
     * @param fileName
     *            name of the file created in the folder, or null if the files are
     *            copied to the folder
     */
    public void setDestination(String fileName, File folder) {
        if (fileName != null) {
            setDestinationText(destinationFilePanel, destinationFileLabel, fileName);
        }
        if (folder != null) {
            setDestinationText(destinationFolderPanel, destinationFolderLabel, folder.getAbsolutePath());
        }
        fitToContents();
    }

    /**
     * Shows only the bar of the whole operation, following the number of items
     * reported with {@link #itemDone()}, for an export that does not copy files.
     * Must be called in the event dispatch thread, before the window is shown.
     */
    public void setItemsOnly() {
        for (JComponent component : new JComponent[] { totalSizeLabel, speedLabel, remainingLabel, fileLabel, fileSizeLabel, fileBar }) {
            component.setVisible(false);
        }
        buttonPanel.setBorder(BorderFactory.createEmptyBorder(14, 0, 0, 0));
        fitToContents();
    }

    /**
     * Reports that an item without content was done. Must always be called from the
     * same thread.
     */
    public void itemDone() {
        filesDone = filesDone + 1;
    }

    /**
     * Sets the number of files, when it is not known yet in the constructor. Can be
     * called from any thread.
     */
    public void setNumFiles(int numFiles) {
        this.numFiles = numFiles;
    }

    /**
     * Sets the sum of the sizes of all the files, shown with the bytes already
     * copied. Can be called from any thread.
     */
    public void setTotalSize(long totalSize) {
        this.totalSize = totalSize;
    }

    /**
     * Reports that the copy of a file started. Can be called from any thread.
     *
     * @param size
     *            size of the file, negative if unknown
     */
    public void startFile(String name, long size) {
        fileCopied = 0;
        fileSize = size;
        fileStartNanos = System.nanoTime();
        fileName = name;
    }

    /**
     * Reports the number of bytes already copied of the current file. Can be called
     * from any thread.
     */
    public void setFileCopied(long copied) {
        fileCopied = copied;
    }

    /**
     * Reports that the copy of the current file ended. Must always be called from
     * the same thread.
     */
    public void endFile() {
        fileName = null;
        // a cloned file is copied without reporting bytes
        bytesDone = bytesDone + (fileSize >= 0 ? fileSize : fileCopied);
        filesDone = filesDone + 1;
    }

    /**
     * Shows the window and starts updating it. Must be called in the event dispatch
     * thread.
     */
    public void start() {
        refresh();
        setVisible(true);
        timer.start();
    }

    /**
     * Closes the window. Must be called in the event dispatch thread.
     */
    public void close() {
        timer.stop();
        dispose();
    }

    private void refresh() {
        if (paused) {
            // the bars, the speed and the remaining time are kept as they were
            return;
        }
        int numFiles = this.numFiles;
        int done = filesDone;
        String name = fileName;
        long size = fileSize;
        long copied = fileCopied;
        boolean copying = name != null && done < numFiles;
        boolean slowFile = copying && System.nanoTime() - fileStartNanos >= SLOW_FILE_NANOS;
        double fileFraction = copying && size > 0 ? Math.min(1, (double) copied / size) : 0;

        long total = totalSize;
        long totalCopied = bytesDone + (copying ? copied : 0);
        // The total follows the bytes, like the text beside it. Without the sizes it follows the number of
        // files, counting the one being copied, or a single large file would leave it stopped.
        double totalFraction = total > 0 ? Math.min(1, (double) totalCopied / total)
                : (done + fileFraction) / Math.max(1, numFiles);

        long now = System.nanoTime();
        double seconds = Math.min(0.5, (now - lastRefreshNanos) / 1e9);
        lastRefreshNanos = now;
        totalBar.setValue((int) Math.round(BAR_MAX * totalShown.next(totalFraction, seconds)));
        long shownFile = slowFile ? fileStartNanos : 0;
        if (shownFile != shownFileStartNanos) {
            // the bar goes back at once when the file ends, and starts again for the next slow one
            shownFileStartNanos = shownFile;
            fileShown.reset();
        }
        fileBar.setValue((int) Math.round(BAR_MAX * fileShown.next(slowFile ? fileFraction : 0, seconds)));

        if (speedSamples.isEmpty() || now - speedSamples.getLast()[0] >= SPEED_SAMPLE_NANOS) {
            speedSamples.addLast(new long[] { now, totalCopied });
            while (now - speedSamples.getFirst()[0] > SPEED_WINDOW_NANOS) {
                speedSamples.removeFirst();
            }
            refreshSpeed(now, total, totalCopied);
        }

        if (lastTextNanos != 0 && now - lastTextNanos < TEXT_REFRESH_NANOS) {
            return;
        }
        lastTextNanos = now;
        totalLabel.setText(copyingText + " " + Math.min(numFiles, done + (copying ? 1 : 0)) + " " + ofText + " " + numFiles);
        totalSizeLabel.setText(total < 0 ? formatSize(totalCopied) : formatSize(Math.min(totalCopied, total)) + " " + ofText + " " + formatSize(total));
        if (!copying) {
            // between two files: the texts of the last one are kept
            return;
        }
        fileLabel.setText(name);
        fileLabel.setToolTipText(name);
        if (size < 0) {
            fileSizeLabel.setText(copied > 0 ? formatSize(copied) : " ");
        } else if (!slowFile || copied <= 0) {
            fileSizeLabel.setText(formatSize(size));
        } else {
            fileSizeLabel.setText(formatSize(Math.min(copied, size)) + " " + ofText + " " + formatSize(size));
        }
    }

    private void askToCancel() {
        setPaused(true);
        try {
            if (ConfirmDialog.yesNo(this, cancelQuestion, Messages.getString("Cancel"))) {
                onCancel.run();
            }
        } finally {
            setPaused(false);
        }
    }

    /**
     * While the copy is paused the window is not updated, and the time of the pause
     * is not counted in the speed nor in the remaining time.
     */
    private void setPaused(boolean paused) {
        synchronized (pauseLock) {
            this.paused = paused;
            pauseLock.notifyAll();
        }
        long now = System.nanoTime();
        if (paused) {
            pauseStartNanos = now;
        } else {
            long nanos = now - pauseStartNanos;
            for (long[] sample : speedSamples) {
                sample[0] += nanos;
            }
            lastRefreshNanos += nanos;
            pausedNanos = pausedNanos + nanos;
        }
    }

    /**
     * Waits while the user is asked to confirm the cancel. Must be called by the
     * thread that copies the files, between the blocks it writes.
     */
    public void awaitPause() {
        synchronized (pauseLock) {
            while (paused) {
                try {
                    pauseLock.wait();
                } catch (InterruptedException e) {
                    // the copy was cancelled
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * @return the time the copy was paused, in nanoseconds. Can be called from any
     *         thread.
     */
    public long getPausedNanos() {
        return pausedNanos;
    }

    private void refreshSpeed(long now, long total, long totalCopied) {
        long[] first = speedSamples.getFirst();
        long window = now - first[0];
        double speed = window < MIN_SPEED_WINDOW_NANOS ? 0 : (totalCopied - first[1]) * 1e9 / window;
        speedLabel.setText(speed < 1 ? " " : formatSize((long) speed) + "/s");
        if (total < 0) {
            remainingLabel.setText(" ");
        } else if (speed < 1 || window < MIN_REMAINING_WINDOW_NANOS) {
            // the first seconds are not enough for an estimate
            remainingLabel.setText(Messages.getString("CopyProgressDialog.RemainingCalculating"));
        } else {
            remainingLabel.setText(formatRemaining(Math.max(0, total - totalCopied) / speed));
        }
    }

    private static String formatRemaining(double seconds) {
        if (seconds < 50) {
            return Messages.getString("CopyProgressDialog.RemainingLessThanMinute");
        }
        long minutes = Math.round(seconds / 60);
        if (minutes < 60) {
            return Messages.getString("CopyProgressDialog.RemainingMinutes", minutes);
        }
        return Messages.getString("CopyProgressDialog.RemainingHours", minutes / 60, minutes % 60);
    }

    /**
     * Value of a bar, from 0 to 1, that follows the progress received in steps
     * at its estimated speed, so that it moves evenly and does not stay behind
     * (a critically damped g-h filter). It never goes back.
     */
    private static class SmoothValue {

        private double value, speed, shown;

        void reset() {
            value = speed = shown = 0;
        }

        double next(double target, double seconds) {
            if (seconds > 0) {
                double theta = Math.exp(-seconds / BAR_SMOOTH_SECONDS);
                double predicted = value + speed * seconds;
                double error = target - predicted;
                value = predicted + (1 - theta * theta) * error;
                speed = Math.max(0, speed + (1 - theta) * (1 - theta) * error / seconds);
                shown = Math.max(shown, Math.min(1, value));
            }
            return shown;
        }
    }

    /**
     * Formats a size in bytes with a unit, like "1,5 GB".
     */
    static String formatSize(long size) {
        if (size < 1024) {
            return size + " B";
        }
        NumberFormat sizeFormat = NumberFormat.getNumberInstance(LocaleResolver.getLocale());
        sizeFormat.setMinimumFractionDigits(1);
        sizeFormat.setMaximumFractionDigits(1);
        double value = size / 1024d;
        int unit = 0;
        while (value >= 1024 && unit < SIZE_UNITS.length - 1) {
            value /= 1024;
            unit++;
        }
        return sizeFormat.format(value) + " " + SIZE_UNITS[unit];
    }
}
