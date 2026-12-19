package iped.engine.cache;

import java.io.Closeable;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

/**
 * Access to the Redis server used as shared cache storage.
 * <p>
 * Nothing is overwritten or deleted in the server, so it also works as an audit
 * trail. Each key holds a list and every stored value is appended to it as a
 * JSON record, containing the value and its origin: the IP address, host name
 * and user of the machine that stored it and when it was stored. The last
 * record of the list is the current value of the key.
 * <p>
 * Failures of the server while it is being used do not break the processing: an
 * error is logged and the server is just ignored for some time before a new
 * attempt is done.
 */
public class RedisClient implements Closeable {

    private static final Logger LOGGER = LoggerFactory.getLogger(RedisClient.class);

    public static final String VALUE_FIELD = "value";
    public static final String IP_FIELD = "ip";
    public static final String HOST_FIELD = "host";
    public static final String USER_FIELD = "user";
    public static final String TIME_FIELD = "time";

    private static final long RETRY_INTERVAL_MILLIS = 30_000;
    private static final int LOCAL_ADDRESS_TIMEOUT_MILLIS = 2_000;

    private final URI uri;
    private final JedisPool pool;

    private final String originHost;
    private final String originUser;
    private volatile String originIp;

    // while the current time is before this value, the server is not accessed
    private volatile long retryAfter;

    public RedisClient(String url) {
        this.uri = URI.create(url);

        // each processing thread may use a connection at the same time
        JedisPoolConfig poolConfig = new JedisPoolConfig();
        poolConfig.setMaxTotal(Math.max(8, 2 * Runtime.getRuntime().availableProcessors()));
        this.pool = new JedisPool(poolConfig, uri);

        this.originHost = getLocalHostName();
        this.originUser = System.getProperty("user.name");
    }

    /**
     * Checks if the server is accessible, throwing an exception if it is not.
     */
    public void checkConnection() {
        try (Jedis jedis = pool.getResource()) {
            jedis.ping();
        }
    }

    /**
     * Returns the last value stored in the key, or null if there is none or if
     * the server is not available.
     */
    public JsonElement getLatest(String key) {
        if (isSuspended()) {
            return null;
        }
        try (Jedis jedis = pool.getResource()) {
            String record = jedis.lindex(key, -1);
            onSuccess();
            if (record == null) {
                return null;
            }
            return JsonParser.parseString(record).getAsJsonObject().get(VALUE_FIELD);

        } catch (RuntimeException e) {
            onFailure(e);
            return null;
        }
    }

    /**
     * Appends the value to the key, with the identification of this machine.
     * Previous values of the key are kept.
     */
    public void append(String key, JsonElement value) {
        if (isSuspended()) {
            return;
        }
        try (Jedis jedis = pool.getResource()) {
            JsonObject record = new JsonObject();
            record.add(VALUE_FIELD, value);
            record.addProperty(IP_FIELD, getOriginIp(jedis));
            record.addProperty(HOST_FIELD, originHost);
            record.addProperty(USER_FIELD, originUser);
            record.addProperty(TIME_FIELD, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            jedis.rpush(key, record.toString());
            onSuccess();

        } catch (RuntimeException e) {
            onFailure(e);
        }
    }

    private boolean isSuspended() {
        return retryAfter != 0 && System.currentTimeMillis() < retryAfter;
    }

    private void onSuccess() {
        if (retryAfter != 0) {
            retryAfter = 0;
            LOGGER.info("Redis cache {} is available again.", this);
        }
    }

    private synchronized void onFailure(RuntimeException e) {
        // logs only once per retry interval, there may be a failure for each item.
        // ERROR level is used to be shown in the console.
        if (!isSuspended()) {
            LOGGER.error("Error accessing Redis cache {}. It will be ignored for {}s. Cause: {}", this, RETRY_INTERVAL_MILLIS / 1000, e.toString());
        }
        retryAfter = System.currentTimeMillis() + RETRY_INTERVAL_MILLIS;
    }

    /**
     * IP address of this machine, preferably as it is seen by the server.
     */
    private String getOriginIp(Jedis jedis) {
        String ip = originIp;
        if (ip == null) {
            ip = getAddressSeenByServer(jedis);
            if (ip == null) {
                ip = getLocalAddressUsedToConnect();
            }
            originIp = ip;
        }
        return ip;
    }

    private static String getAddressSeenByServer(Jedis jedis) {
        try {
            // CLIENT INFO needs Redis 6.2 or newer
            for (String field : jedis.clientInfo().split(" ")) {
                if (field.startsWith("addr=")) {
                    String addr = field.substring("addr=".length());
                    int portIdx = addr.lastIndexOf(':');
                    if (portIdx > 0) {
                        return addr.substring(0, portIdx).replace("[", "").replace("]", "");
                    }
                }
            }
        } catch (RuntimeException e) {
            LOGGER.debug("Could not get the client address from Redis: {}", e.toString());
        }
        return null;
    }

    private String getLocalAddressUsedToConnect() {
        try (Socket socket = new Socket()) {
            int port = uri.getPort() > 0 ? uri.getPort() : 6379;
            socket.connect(new InetSocketAddress(uri.getHost(), port), LOCAL_ADDRESS_TIMEOUT_MILLIS);
            return socket.getLocalAddress().getHostAddress();
        } catch (Exception e) {
            try {
                return InetAddress.getLocalHost().getHostAddress();
            } catch (Exception e2) {
                return "unknown";
            }
        }
    }

    private static String getLocalHostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }

    @Override
    public void close() {
        pool.close();
    }

    /**
     * Returns the server address without the credentials, to be used in logs.
     */
    @Override
    public String toString() {
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "") + (uri.getPath() != null ? uri.getPath() : "");
    }
}
