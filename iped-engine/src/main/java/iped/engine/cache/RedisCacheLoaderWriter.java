package iped.engine.cache;

import java.io.IOException;
import java.util.Base64;

import org.ehcache.spi.loaderwriter.CacheLoaderWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.ToNumberPolicy;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

/**
 * Loads the cache misses from a Redis server and stores the new values in it.
 */
public class RedisCacheLoaderWriter<V> implements CacheLoaderWriter<String, V> {

    private static final Logger LOGGER = LoggerFactory.getLogger(RedisCacheLoaderWriter.class);

    private final RedisClient redisClient;
    private final Class<V> valueType;
    private final String keyPrefix;

    // byte arrays are stored as Base64 strings, instead of JSON arrays of numbers
    private final Gson gson = new GsonBuilder() //
            .setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE) //
            .registerTypeHierarchyAdapter(byte[].class, new TypeAdapter<byte[]>() {
                @Override
                public void write(JsonWriter out, byte[] value) throws IOException {
                    if (value == null) {
                        out.nullValue();
                    } else {
                        out.value(Base64.getEncoder().encodeToString(value));
                    }
                }

                @Override
                public byte[] read(JsonReader in) throws IOException {
                    if (in.peek() == JsonToken.NULL) {
                        in.nextNull();
                        return null;
                    }
                    return Base64.getDecoder().decode(in.nextString());
                }
            }) //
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
