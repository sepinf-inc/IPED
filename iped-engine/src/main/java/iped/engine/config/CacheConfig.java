package iped.engine.config;

import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.configuration.IConfigurationDirectory;
import iped.engine.core.Manager;
import iped.engine.sleuthkit.SleuthkitServer;
import iped.engine.util.Util;
import iped.utils.UTF8Properties;

public class CacheConfig extends AbstractPropertiesConfigurable {

    private static final long serialVersionUID = 3652846422867916097L;

    private static Logger logger = LoggerFactory.getLogger(CacheConfig.class);

    public static final String CONFIG_FILE = "CacheConfig.txt";
    private static final String CACHE_DIR_INTERNAL = "cache";

    private static final String MODE_PROP = "mode";
    private static final String CACHE_DIR_PROP = "cacheDir";
    private static final String REDIS_URL_PROP = "redisUrl";

    private static final String DISK_POOL_SIZE_IN_MB_PROP = "diskPoolSizeInMB";
    private static final String OFF_HEAP_POOL_SIZE_IN_MB_PROP = "offHeapPoolSizeInMB";
    private static final String HEAP_POOL_ENTRIES_PROP = "heapPoolEntries";

    private static final int ONE_MB = 1024 * 1024;
    private static final double DEFAULT_AUTO_OFF_HEAP_FACTOR = 0.01; // 1%

    private CacheMode mode;

    private File cacheDir;
    private CacheDirMode cacheDirMode;

    private String redisUrl;

    private long heapPoolEntries;
    private long offHeapPoolSize;
    private long diskPoolSize;

    private boolean autoOffHeapPoolSize;

    public enum CacheMode {
        memoryOnly, disk, redis;
    }

    public enum CacheDirMode {
        global, internal, temp, userDefined;
    }

    public static final DirectoryStream.Filter<Path> filter = new Filter<Path>() {
        @Override
        public boolean accept(Path entry) throws IOException {
            return entry.endsWith(CONFIG_FILE);
        }
    };

    @Override
    public Filter<Path> getResourceLookupFilter() {
        return filter;
    }

    // Runs initialize() after deserialization
    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();

        // if SleuthkitServer or ForkServer is running, the Xmx is smaller, so adjust the factor
        String mainClass = Util.getMainClass();
        if (StringUtils.equalsAny(mainClass, SleuthkitServer.class.getName(), "iped.parsers.fork.ForkServer")) {
            if (autoOffHeapPoolSize) {
                parseAutoOffHeapPoolSize(0.04); // 4%
            }
        }
    }

    @Override
    public void processProperties(UTF8Properties properties) {

        mode = CacheMode.valueOf(properties.getProperty(MODE_PROP));

        switch (mode) {
        case disk:
            parserCacheDir(properties);
            break;

        case redis:
            parserRedisUrl(properties);
            break;

        default:
            break;
        }

        heapPoolEntries = Long.parseLong(properties.getProperty(HEAP_POOL_ENTRIES_PROP).trim());

        String offHeapPoolSizeInMBValue = properties.getProperty(OFF_HEAP_POOL_SIZE_IN_MB_PROP);
        autoOffHeapPoolSize = "auto".equalsIgnoreCase(offHeapPoolSizeInMBValue);
        if (autoOffHeapPoolSize) {
            parseAutoOffHeapPoolSize(DEFAULT_AUTO_OFF_HEAP_FACTOR);
        } else {
            offHeapPoolSize = Long.parseLong(offHeapPoolSizeInMBValue) * ONE_MB;
        }
    }

    private void parserCacheDir(UTF8Properties properties) {
        String cacheDirValue = properties.getProperty(CACHE_DIR_PROP);
        try {
            cacheDirMode = CacheDirMode.valueOf(cacheDirValue);
        } catch (IllegalArgumentException e) {
            cacheDirMode = CacheDirMode.userDefined;
        }

        switch (cacheDirMode) {
        case global:
            cacheDir = new File(System.getProperty("user.home"), ".iped/cache");
            break;

        case internal:
            // cacheDir depends on the case folder, see resolveCacheDir()
            break;

        case temp:
            try {
                cacheDir = Files.createTempDirectory("ehcache").toFile();
            } catch (IOException e) {
                throw new RuntimeException("Error creating cacheDir", e);
            }
            break;

        case userDefined:
            cacheDir = new File(cacheDirValue);
            if (!cacheDir.isDirectory() && !cacheDir.mkdirs()) {
                throw new IllegalArgumentException("cacheDir is not valid: " + cacheDir);
            }
            logger.info("Using cache directory at {}", cacheDir.getAbsolutePath());
            break;
        }

        diskPoolSize = Long.parseLong(properties.getProperty(DISK_POOL_SIZE_IN_MB_PROP)) * ONE_MB;
    }

    /**
     * Returns the folder of the disk cache of the given processing. The internal
     * folder depends on the case being processed, so it is only known here.
     */
    public File resolveCacheDir(Manager manager) {

        if (cacheDirMode != CacheDirMode.internal) {
            return cacheDir;
        }

        if (manager.getCaseData().isIpedReport()) {
            // uses cache from original case folder
            String ipedRoot = System.getProperty(IConfigurationDirectory.IPED_APP_ROOT);
            return new File(ipedRoot, CACHE_DIR_INTERNAL);
        }

        // uses cache from current case folder
        return new File(manager.getOutputFolder(), CACHE_DIR_INTERNAL);
    }

    /**
     * Identifies the cache storage defined by this configuration. Configurations
     * with the same key share the same cache provider in a process.
     */
    public String getInstanceKey() {
        return mode + "|" + cacheDirMode + "|" + cacheDir + "|" + redisUrl;
    }

    private void parserRedisUrl(UTF8Properties properties) {
        String redisUrlValue = properties.getProperty(REDIS_URL_PROP);
        redisUrlValue = StringUtils.trimToEmpty(redisUrlValue);
        if (!redisUrlValue.startsWith("redis://") && !redisUrlValue.startsWith("rediss://")) {
            throw new IllegalArgumentException("Invalid redisUrl. Use the form redis://<host>:<port> or rediss://<host>:<port>");
        }

        redisUrl = redisUrlValue;
    }

    /**
     * If "auto", calculate x% of the maximum direct memory size (-XX:MaxDirectMemorySize).
     */
    private void parseAutoOffHeapPoolSize(double factor) {
        long totalPhysicalMemoryBytes = Util.getMaxDirectMemory();
        offHeapPoolSize = (long) (totalPhysicalMemoryBytes * factor);
        logger.info("Auto-configured offHeapPoolSize to {} MB", (long) (offHeapPoolSize / ONE_MB));
    }

    public CacheMode getMode() {
        return mode;
    }

    public boolean isTempCacheDir() {
        return cacheDirMode == CacheDirMode.temp;
    }

    public String getRedisUrl() {
        return redisUrl;
    }

    public long getHeapPoolEntries() {
        return heapPoolEntries;
    }

    public long getOffHeapPoolSize() {
        return offHeapPoolSize;
    }

    public long getDiskPoolSize() {
        return diskPoolSize;
    }
}
