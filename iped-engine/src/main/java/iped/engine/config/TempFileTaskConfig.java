package iped.engine.config;

import iped.utils.UTF8Properties;

public class TempFileTaskConfig extends AbstractTaskPropertiesConfig {

    private static final long serialVersionUID = 1L;
    private static final String CONFIG_FILE = "TempFileTaskConfig.txt";

    private static final String MIN_FREE_SPACE = "minFreeSpaceToKeepFiles";
    private static final String MIN_FREE_PERCENT = "minFreePercentToKeepFiles";
    private static final String FREE_SPACE_CHECK_INTERVAL = "freeSpaceCheckInterval";

    public static final long DEFAULT_MIN_FREE_SPACE = 10L << 30;
    public static final int DEFAULT_MIN_FREE_PERCENT = 20;
    public static final long DEFAULT_FREE_SPACE_CHECK_INTERVAL = 1000;

    private long maxFileSize = 1L << 30;
    private long minFreeSpaceToKeepFiles = DEFAULT_MIN_FREE_SPACE;
    private int minFreePercentToKeepFiles = DEFAULT_MIN_FREE_PERCENT;
    private long freeSpaceCheckInterval = DEFAULT_FREE_SPACE_CHECK_INTERVAL;

    @Override
    public void processProperties(UTF8Properties properties) {
        maxFileSize = properties.getLongProperty("maxFileSize", maxFileSize);

        minFreeSpaceToKeepFiles = properties.getLongProperty(MIN_FREE_SPACE, minFreeSpaceToKeepFiles);
        minFreePercentToKeepFiles = properties.getIntProperty(MIN_FREE_PERCENT, minFreePercentToKeepFiles);
        freeSpaceCheckInterval = properties.getLongProperty(FREE_SPACE_CHECK_INTERVAL, freeSpaceCheckInterval);
        if (minFreeSpaceToKeepFiles < 0 || freeSpaceCheckInterval < 0) {
            throw new IllegalArgumentException("'" + MIN_FREE_SPACE + "' and '" + FREE_SPACE_CHECK_INTERVAL + "' can not be negative.");
        }
        if (minFreePercentToKeepFiles < 0 || minFreePercentToKeepFiles > 100) {
            throw new IllegalArgumentException("'" + MIN_FREE_PERCENT + "' must be between 0 and 100.");
        }
    }

    @Override
    public String getTaskEnableProperty() {
        return "";
    }

    @Override
    public String getTaskConfigFileName() {
        return CONFIG_FILE;
    }

    public long getMaxFileSize() {
        return maxFileSize;
    }

    /**
     * Free space, in bytes, that the temp folder must have for an item sent back to
     * the processing queue to keep its temp file.
     */
    public long getMinFreeSpaceToKeepFiles() {
        return minFreeSpaceToKeepFiles;
    }

    /**
     * Free space, as a percentage of the volume, that the temp folder must have for
     * an item sent back to the processing queue to keep its temp file.
     */
    public int getMinFreePercentToKeepFiles() {
        return minFreePercentToKeepFiles;
    }

    /**
     * Interval, in milliseconds, between two checks of the free space of the temp
     * folder.
     */
    public long getFreeSpaceCheckInterval() {
        return freeSpaceCheckInterval;
    }
}
