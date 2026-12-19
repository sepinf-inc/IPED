package iped.engine.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.apache.commons.lang3.StringUtils;
import org.junit.After;
import org.junit.Test;

import com.google.gson.JsonElement;

import iped.cache.ICache;
import iped.engine.config.CacheConfig;
import iped.engine.task.transcript.AbstractTranscriptTask.TextAndScore;
import iped.utils.UTF8Properties;

public class CacheProviderTest {

    static CacheConfig createConfig(String mode, String redisUrl) {
        UTF8Properties props = new UTF8Properties();
        props.setProperty("mode", mode);
        props.setProperty("heapPoolEntries", "2");
        props.setProperty("offHeapPoolSizeInMB", "4");
        props.setProperty("cacheDir", "internal");
        props.setProperty("diskPoolSizeInMB", "16");
        props.setProperty("disabledCaches", "DisabledCache, OtherDisabledCache");
        if (redisUrl != null) {
            props.setProperty("redisUrl", redisUrl);
        }
        CacheConfig config = new CacheConfig();
        config.processProperties(props);
        return config;
    }

    @After
    public void closeCaches() {
        CacheProvider.closeAll();
    }

    @Test
    public void testDiskModeFallsBackToMemoryOutsideProcessing() {
        // there is no processing Manager in tests, like in the analysis UI
        CacheProvider provider = CacheProvider.getInstance(createConfig("disk", null));
        assertNull(provider.getCacheDir());

        ICache<String> cache = provider.getCache("test", String.class);
        cache.put("key", "value");
        assertEquals("value", cache.get("key"));
    }

    @Test
    public void testDisabledCacheStoresNothing() {
        CacheProvider provider = CacheProvider.getInstance(createConfig("memoryOnly", null));
        ICache<String> cache = provider.getCache("OtherDisabledCache", String.class);
        cache.put("key", "value");
        assertNull(cache.get("key"));
    }

    @Test
    public void testLargeAndNullTextsAreCached() {
        CacheProvider provider = CacheProvider.getInstance(createConfig("memoryOnly", null));
        ICache<TextAndScore> cache = provider.getCache("transcriptions", TextAndScore.class);

        // larger than the 64KB limit of DataOutput.writeUTF()
        String largeText = StringUtils.repeat("transcrição ", 100_000);
        cache.put("large", new TextAndScore(largeText, 0.5));
        cache.put("null", new TextAndScore(null, 0));

        // more entries than the heap tier holds, so the values above are read from the off-heap tier
        for (int i = 0; i < 10; i++) {
            cache.put("other" + i, new TextAndScore("text" + i, i));
        }

        assertEquals(largeText, getText(cache.get("large")));
        assertNull(getText(cache.get("null")));
    }

    static String getText(TextAndScore result) {
        JsonElement text = RedisCacheTest.GSON.toJsonTree(result).getAsJsonObject().get("text");
        return text == null ? null : text.getAsString();
    }
}
