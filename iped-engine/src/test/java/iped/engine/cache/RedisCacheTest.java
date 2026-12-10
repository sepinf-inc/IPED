package iped.engine.cache;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assume.assumeNoException;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import iped.cache.ICache;
import iped.engine.task.transcript.AbstractTranscriptTask.TextAndScore;
import redis.clients.jedis.Jedis;

/**
 * Tests the Redis cache storage using a local redis-server. The tests are
 * skipped if it is not installed.
 */
public class RedisCacheTest {

    static final Gson GSON = new Gson();

    private static Process server;
    private static int port;
    private static String url;

    @BeforeClass
    public static void startServer() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        url = "redis://localhost:" + port;
        try {
            server = new ProcessBuilder("redis-server", "--port", String.valueOf(port), "--bind", "127.0.0.1", "--save", "", "--appendonly", "no") //
                    .redirectErrorStream(true) //
                    .redirectOutput(new File(System.getProperty("os.name").toLowerCase().contains("win") ? "NUL" : "/dev/null")) //
                    .start();
        } catch (IOException e) {
            assumeNoException("redis-server not found", e);
        }

        boolean started = false;
        for (int i = 0; i < 50 && !started && server.isAlive(); i++) {
            try (Jedis jedis = new Jedis("localhost", port)) {
                started = "PONG".equals(jedis.ping());
            } catch (RuntimeException e) {
                Thread.sleep(100);
            }
        }
        assumeTrue("redis-server did not start", started);
    }

    @AfterClass
    public static void stopServer() throws Exception {
        if (server != null) {
            server.destroy();
            server.waitFor(10, TimeUnit.SECONDS);
        }
    }

    @After
    public void closeCaches() {
        CacheProvider.closeAll();
    }

    @Test
    public void testValuesAreAppendedWithOrigin() {
        String key = "test:append";
        Instant before = Instant.now().minusSeconds(1);

        try (RedisClient client = new RedisClient(url)) {
            assertNull(client.getLatest(key));

            client.append(key, new JsonPrimitive("first"));
            client.append(key, new JsonPrimitive("second"));

            assertEquals("second", client.getLatest(key).getAsString());
        }

        try (Jedis jedis = new Jedis("localhost", port)) {
            // the old value is kept
            List<String> records = jedis.lrange(key, 0, -1);
            assertEquals(2, records.size());

            JsonObject first = JsonParser.parseString(records.get(0)).getAsJsonObject();
            assertEquals("first", first.get(RedisClient.VALUE_FIELD).getAsString());

            // connections to localhost are seen by the server as coming from the loopback address
            String ip = first.get(RedisClient.IP_FIELD).getAsString();
            assertEquals("Unexpected origin ip " + ip, true, ip.equals("127.0.0.1") || ip.equals("::1"));
            assertFalse(first.get(RedisClient.HOST_FIELD).getAsString().isEmpty());
            assertEquals(System.getProperty("user.name"), first.get(RedisClient.USER_FIELD).getAsString());
            assertFalse(Instant.parse(first.get(RedisClient.TIME_FIELD).getAsString()).isBefore(before));
        }
    }

    @Test
    public void testCacheIsSharedAndNothingIsDeleted() {
        String redisKey = "transcriptions:Whisper/medium/pt:ABC";

        ICache<TextAndScore> cache = CacheProvider.getInstance(CacheProviderTest.createConfig("redis", url)) //
                .getCache("transcriptions", TextAndScore.class);
        assertNull(cache.get("Whisper/medium/pt:ABC"));
        cache.put("Whisper/medium/pt:ABC", new TextAndScore("olá mundo", 0.9));
        cache.put("Whisper/medium/pt:ABC", new TextAndScore("olá mundo 2", 0.8));

        try (Jedis jedis = new Jedis("localhost", port)) {
            // the replacement did not delete the previous value
            assertEquals(2, jedis.llen(redisKey));
        }

        // a new provider, like another machine or another processing, loads it from the server
        CacheProvider.closeAll();
        cache = CacheProvider.getInstance(CacheProviderTest.createConfig("redis", url)) //
                .getCache("transcriptions", TextAndScore.class);
        TextAndScore result = cache.get("Whisper/medium/pt:ABC");
        assertNotNull(result);
        assertEquals("olá mundo 2", CacheProviderTest.getText(result));
    }

    @Test
    public void testThumbsAreStoredAsBase64() {
        ThumbCacheEntry entry = new ThumbCacheEntry();
        entry.thumb = new byte[] { -1, -40, 0, 127, -128 };
        entry.preview = new byte[300_000];
        entry.preview[1000] = 7;
        entry.previewExt = "jpg";
        entry.extraAttributes.put("externalThumb", "true");
        entry.metadata.put("codec", new String[] { "h264", "aac" });

        ICache<ThumbCacheEntry> cache = CacheProvider.getInstance(CacheProviderTest.createConfig("redis", url)) //
                .getCache("thumbs", ThumbCacheEntry.class);
        cache.put("256:ABC", entry);

        try (Jedis jedis = new Jedis("localhost", port)) {
            JsonObject value = JsonParser.parseString(jedis.lindex("thumbs:256:ABC", -1)).getAsJsonObject() //
                    .get(RedisClient.VALUE_FIELD).getAsJsonObject();
            assertEquals("/9gAf4A=", value.get("thumb").getAsString());
        }

        // loaded from the server by a new provider
        CacheProvider.closeAll();
        ThumbCacheEntry loaded = CacheProvider.getInstance(CacheProviderTest.createConfig("redis", url)) //
                .getCache("thumbs", ThumbCacheEntry.class).get("256:ABC");
        assertArrayEquals(entry.thumb, loaded.thumb);
        assertArrayEquals(entry.preview, loaded.preview);
        assertEquals("jpg", loaded.previewExt);
        assertEquals("true", loaded.extraAttributes.get("externalThumb"));
        assertArrayEquals(new String[] { "h264", "aac" }, loaded.metadata.get("codec"));
    }

    @Test
    public void testUnavailableServerIsIgnored() throws Exception {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        ICache<String> cache = CacheProvider.getInstance(CacheProviderTest.createConfig("redis", "redis://localhost:" + unusedPort)) //
                .getCache("offline", String.class);

        // the in-memory tiers keep working
        assertNull(cache.get("key"));
        cache.put("key", "value");
        assertEquals("value", cache.get("key"));
    }
}
