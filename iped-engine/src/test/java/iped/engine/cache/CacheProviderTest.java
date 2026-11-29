package iped.engine.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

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
    public void testDeserializedCopiesShareTheSameProvider() throws Exception {
        CacheProvider provider = CacheProvider.getInstance(createConfig("memoryOnly", null));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(provider);
        }

        // this is what happens in ForkServer for each parsing request
        Object copy1, copy2;
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            copy1 = in.readObject();
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            copy2 = in.readObject();
        }

        assertSame(provider, copy1);
        assertSame(provider, copy2);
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
