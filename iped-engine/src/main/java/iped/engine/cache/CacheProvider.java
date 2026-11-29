package iped.engine.cache;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.commons.io.FileUtils;
import org.ehcache.Cache;
import org.ehcache.CacheManager;
import org.ehcache.CachePersistenceException;
import org.ehcache.PersistentCacheManager;
import org.ehcache.config.builders.CacheConfigurationBuilder;
import org.ehcache.config.builders.CacheManagerBuilder;
import org.ehcache.config.builders.ResourcePoolsBuilder;
import org.ehcache.config.units.EntryUnit;
import org.ehcache.config.units.MemoryUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.cache.ICache;
import iped.cache.ICacheProvider;
import iped.engine.config.CacheConfig;
import iped.engine.config.CacheConfig.CacheMode;
import iped.engine.core.Manager;
import iped.exception.IPEDException;

/**
 * Caches of the current process. Forked parsing processes do not have their
 * own caches, they use the ones of the main process.
 */
public class CacheProvider implements ICacheProvider, AutoCloseable {

    private static Logger logger = LoggerFactory.getLogger(CacheProvider.class);

    // Marks a disk cache that is open. If it is found when opening the cache, the
    // last process using it was aborted and the stored data is not reliable.
    private static final String DIRTY_MARKER = "iped-cache-open";

    // Used for the caches disabled by the user: nothing is stored
    private static final ICache<?> DISABLED_CACHE = new ICache<Object>() {
        @Override
        public Object get(String key) {
            return null;
        }

        @Override
        public void put(String key, Object value) {
        }
    };

    private static final Map<String, CacheProvider> instances = new HashMap<>();
    private static boolean shutdownHookAdded;

    private CacheManager cacheManager;
    private ResourcePoolsBuilder resourcePoolsBuilder;
    private Map<String, ICache<?>> caches;
    private RedisClient redisClient;
    private CacheMode mode;
    private File cacheDir;

    private CacheConfig config;

    public static synchronized CacheProvider getInstance(CacheConfig cacheConfig) {
        String key = cacheConfig.getInstanceKey();
        CacheProvider instance = instances.get(key);
        if (instance == null) {
            instance = new CacheProvider(cacheConfig);
            instance.initialize();
            instances.put(key, instance);
            if (!shutdownHookAdded) {
                // closes the caches properly if the process is interrupted, otherwise the
                // values stored in disk would be lost
                Runtime.getRuntime().addShutdownHook(new Thread(CacheProvider::closeAll, "cache-shutdown"));
                shutdownHookAdded = true;
            }
        }
        return instance;
    }

    private CacheProvider(CacheConfig config) {
        this.config = config;
    }

    private void initialize() {

        mode = config.getMode();

        if (mode == CacheMode.disk) {
            Manager manager = Manager.getInstance();
            if (manager == null) {
                // the disk store can't be shared by processes, so only the processing uses it
                mode = CacheMode.memoryOnly;
            } else {
                cacheDir = config.resolveCacheDir(manager);
                cacheManager = openDiskCacheManager(cacheDir);
                if (cacheManager == null) {
                    mode = CacheMode.memoryOnly;
                    cacheDir = null;
                }
            }
        }

        if (cacheManager == null) {
            cacheManager = CacheManagerBuilder.newCacheManagerBuilder().build(true);
        }

        if (mode == CacheMode.redis) {
            redisClient = new RedisClient(config.getRedisUrl());
            logger.info("Initializing cache with redis {}", redisClient);
            checkRedisConnection();
        } else if (mode == CacheMode.memoryOnly) {
            logger.info("Initializing cache in memory only");
        }

        // The heap tier is sized by number of entries, because sizing it in bytes
        // needs reflection to walk through the cached objects. The other tiers store
        // serialized values, so their size in bytes is known.
        resourcePoolsBuilder = ResourcePoolsBuilder.newResourcePoolsBuilder() //
                .heap(config.getHeapPoolEntries(), EntryUnit.ENTRIES) //
                .offheap(config.getOffHeapPoolSize(), MemoryUnit.B);

        if (mode == CacheMode.disk) {
            resourcePoolsBuilder = resourcePoolsBuilder.disk(config.getDiskPoolSize(), MemoryUnit.B, true);
        }

        caches = new ConcurrentHashMap<>();
    }

    /**
     * A processing configured to use a Redis server is aborted if the server is
     * not accessible when it starts. Other processes, like the analysis interface,
     * just work without the server.
     */
    private void checkRedisConnection() {
        try {
            redisClient.checkConnection();

        } catch (RuntimeException e) {
            String msg = "Redis cache server " + redisClient + " is not accessible (" + e + ")";
            if (Manager.getInstance() == null) {
                logger.error(msg);
                return;
            }
            redisClient.close();
            redisClient = null;
            cacheManager.close();
            cacheManager = null;
            throw new IPEDException(msg + ". Start the server or change the cache mode in " + CacheConfig.CONFIG_FILE);
        }
    }

    /**
     * Opens the disk cache. Returns null if it is not possible, for example when
     * the folder is being used by another process.
     */
    private static CacheManager openDiskCacheManager(File dir) {
        if ((!dir.isDirectory() && !dir.mkdirs()) || !Files.isWritable(dir.toPath())) {
            // e.g. a report being generated from a case in a read-only folder
            logger.warn("Disk cache folder {} is not writable. Using cache in memory only.", dir.getAbsolutePath());
            return null;
        }

        File dirtyMarker = new File(dir, DIRTY_MARKER);
        try {
            PersistentCacheManager manager = CacheManagerBuilder.newCacheManagerBuilder() //
                    .with(CacheManagerBuilder.persistence(dir)) //
                    .build(false);

            // this fails if the folder is locked by another process
            manager.init();

            if (dirtyMarker.exists()) {
                logger.warn("Disk cache at {} was not closed properly. Discarding it.", dir.getAbsolutePath());
                manager.close();
                manager.destroy();
                manager.init();
            }
            dirtyMarker.createNewFile();

            logger.info("Initializing cache with disk folder {}", dir.getAbsolutePath());
            return manager;

        } catch (RuntimeException | CachePersistenceException | IOException e) {
            logger.warn("Could not open disk cache at {}, maybe it is being used by another process. Using cache in memory only. Cause: {}",
                    dir.getAbsolutePath(), e.toString());
            return null;
        }
    }

    /**
     * Folder of the disk cache or null if it is not being used.
     */
    public File getCacheDir() {
        return cacheDir;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <V extends Serializable> ICache<V> getCache(String name, Class<V> valueType) {
        if (config.getDisabledCaches().contains(name)) {
            return (ICache<V>) DISABLED_CACHE;
        }
        // fast path, this is called for each processed item by some parsers
        ICache<?> cache = caches.get(name);
        if (cache == null) {
            cache = createCache(name, valueType);
        }
        return (ICache<V>) cache;
    }

    private synchronized <V extends Serializable> ICache<?> createCache(String name, Class<V> valueType) {

        ICache<?> cache = caches.get(name);
        if (cache != null) {
            return cache;
        }

        if (cacheManager == null) {
            throw new IllegalStateException("CacheProvider is closed");
        }

        CacheConfigurationBuilder<String, V> configurationBuilder = CacheConfigurationBuilder.newCacheConfigurationBuilder( //
                String.class, //
                valueType, //
                resourcePoolsBuilder);

        if (mode == CacheMode.redis) {
            configurationBuilder = configurationBuilder.withLoaderWriter(new RedisCacheLoaderWriter<V>(redisClient, name + ":", valueType));
        }

        Cache<String, V> ehcache;
        try {
            ehcache = cacheManager.createCache(name, configurationBuilder);

        } catch (IllegalStateException e) {
            if (!(cacheManager instanceof PersistentCacheManager)) {
                throw e;
            }
            // the cache stored in disk is not compatible with the current configuration
            logger.warn("Invalid cache. Destroying and creating a new one: " + name);
            try {
                ((PersistentCacheManager) cacheManager).destroyCache(name);
            } catch (CachePersistenceException cpe) {
                logger.error("Error destroying cache: " + name, cpe);
            }
            ehcache = cacheManager.createCache(name, configurationBuilder);
        }

        cache = new EhcacheAdapter<V>(name, ehcache);
        caches.put(name, cache);
        return cache;
    }

    /**
     * Hides Ehcache from the users of the cache and ensures that a failure in the
     * cache does not break the processing.
     */
    private static class EhcacheAdapter<V> implements ICache<V> {

        private final String name;
        private final Cache<String, V> cache;

        private EhcacheAdapter(String name, Cache<String, V> cache) {
            this.name = name;
            this.cache = cache;
        }

        @Override
        public V get(String key) {
            try {
                return cache.get(key);
            } catch (RuntimeException e) {
                logger.warn("Error reading from cache {}: {}", name, e.toString());
                return null;
            }
        }

        @Override
        public void put(String key, V value) {
            try {
                cache.put(key, value);
            } catch (RuntimeException e) {
                logger.warn("Error writing to cache {}: {}", name, e.toString());
            }
        }
    }

    @Override
    public synchronized void close() {
        if (cacheManager != null) {
            caches.clear();
            cacheManager.close();
            cacheManager = null;
            if (cacheDir != null) {
                // the cache was closed properly, so the stored data can be reused
                new File(cacheDir, DIRTY_MARKER).delete();
                if (config.isTempCacheDir()) {
                    FileUtils.deleteQuietly(cacheDir);
                }
            }
        }
        if (redisClient != null) {
            redisClient.close();
            redisClient = null;
        }
    }

    public static synchronized void closeAll() {
        for (CacheProvider instance : new ArrayList<>(instances.values())) {
            try {
                instance.close();
            } catch (RuntimeException e) {
                logger.warn("Error closing cache", e);
            }
        }
        instances.clear();
    }
}
