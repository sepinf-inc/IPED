package iped.engine.cache;

import org.ehcache.spi.loaderwriter.CacheLoaderWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.ToNumberPolicy;

/**
 * Loads the cache misses from a Redis server and stores the new values in it.
 */
public class RedisCacheLoaderWriter<V> implements CacheLoaderWriter<String, V> {

    private static final Logger LOGGER = LoggerFactory.getLogger(RedisCacheLoaderWriter.class);

    private final RedisClient redisClient;
    private final Class<V> valueType;
    private final String keyPrefix;

    private final Gson gson = new GsonBuilder() //
            .setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE) //
            .create();

    public RedisCacheLoaderWriter(RedisClient redisClient, String keyPrefix, Class<V> valueType) {
        this.redisClient = redisClient;
        this.valueType = valueType;
        this.keyPrefix = keyPrefix;
    }

    @Override
    public void write(String key, V value) {
        LOGGER.debug("Write-through for key '{}'", key);
        redisClient.append(keyPrefix + key, gson.toJsonTree(value));
    }

    @Override
    public V load(String key) {
        JsonElement value = redisClient.getLatest(keyPrefix + key);
        LOGGER.debug("Redis {} for key '{}'", value != null ? "HIT" : "MISS", key);
        if (value == null) {
            return null;
        }
        try {
            return gson.fromJson(value, valueType);
        } catch (RuntimeException e) {
            LOGGER.warn("Invalid value in Redis for key '{}': {}", keyPrefix + key, e.toString());
            return null;
        }
    }

    @Override
    public void delete(String key) {
        // Nothing is deleted from the server, it keeps all stored values for auditing
        LOGGER.debug("Ignoring delete of key '{}'", key);
    }
}
