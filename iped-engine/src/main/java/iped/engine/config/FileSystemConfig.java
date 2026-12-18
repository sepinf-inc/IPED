package iped.engine.config;

import java.io.IOException;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.Path;

import iped.utils.UTF8Properties;

public class FileSystemConfig extends AbstractPropertiesConfigurable {

    private static final long serialVersionUID = 1L;

    private static final String CONFIG_FILE = "FileSystemConfig.txt";

    private boolean toAddUnallocated = false;
    private boolean toAddFileSlacks = false;
    private boolean robustImageReading;
    // Adjusted to 1/6 rounded up (see #2480)
    private int numImageReaders = (Runtime.getRuntime().availableProcessors() + 5) / 6;
    private long unallocatedFragSize = 1 << 30;
    private long minOrphanSizeToIgnore = -1;
    private boolean ignoreHardLinks = true;
    private String skipFolderRegex = "";

    @Override
    public Filter<Path> getResourceLookupFilter() {
        return new Filter<Path>() {
            @Override
            public boolean accept(Path entry) throws IOException {
                return entry.endsWith(CONFIG_FILE);
            }
        };
    }

    @Override
    public void processProperties(UTF8Properties properties) {
        toAddUnallocated = properties.getBooleanProperty("addUnallocated", toAddUnallocated);
        toAddFileSlacks = properties.getBooleanProperty("addFileSlacks", toAddFileSlacks);
        robustImageReading = properties.getBooleanProperty("robustImageReading", robustImageReading);
        numImageReaders = properties.getIntProperty("numImageReaders", numImageReaders, "auto");
        unallocatedFragSize = properties.getLongProperty("unallocatedFragSize", unallocatedFragSize);
        minOrphanSizeToIgnore = properties.getLongProperty("minOrphanSizeToIgnore", minOrphanSizeToIgnore);
        ignoreHardLinks = properties.getBooleanProperty("ignoreHardLinks", ignoreHardLinks);

        String value = properties.getProperty("skipFolderRegex");
        if (value != null) {
            skipFolderRegex = value.trim();
        }
    }

    public String getSkipFolderRegex() {
        return skipFolderRegex;
    }

    public boolean isToAddUnallocated() {
        return toAddUnallocated;
    }

    public boolean isToAddFileSlacks() {
        return toAddFileSlacks;
    }

    public boolean isRobustImageReading() {
        return robustImageReading;
    }

    public void setRobustImageReading(boolean value) {
        this.robustImageReading = value;
    }

    public int getNumImageReaders() {
        return numImageReaders;
    }

    public long getUnallocatedFragSize() {
        return unallocatedFragSize;
    }

    public long getMinOrphanSizeToIgnore() {
        return minOrphanSizeToIgnore;
    }

    public boolean isIgnoreHardLinks() {
        return ignoreHardLinks;
    }

}
